package br.adv.agenda.service;

import br.adv.agenda.db.DatabaseManager;
import br.adv.agenda.model.AvisoCliente;
import br.adv.agenda.model.ClienteRecord;
import br.adv.agenda.model.ColunaDinamica;
import br.adv.agenda.model.HistoricoEdicao;
import br.adv.agenda.model.HistoricoVisita;
import br.adv.agenda.security.FieldEncryptionService;
import br.adv.agenda.security.JwtJweTokenService;
import br.adv.agenda.util.AppDiagnostics;
import br.adv.agenda.util.CpfValidator;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Serviço Principal de Negócio, Persistência Criptografada (AES-256-GCM + SQLCipher),
 * Gestão de Colunas Dinâmicas (com coluna padrão "Observações") e Motor de Avisos/Alertas Agendados.
 */
public class ClienteService {

    public static final String DEFAULT_OBSERVACOES_KEY = "col_observacoes";

    private final DatabaseManager dbManager;
    private final FieldEncryptionService crypto;
    private final JwtJweTokenService tokenService;
    private final ExcelService excelService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ClienteService(DatabaseManager dbManager,
                          FieldEncryptionService crypto,
                          JwtJweTokenService tokenService,
                          ExcelService excelService) {
        this.dbManager = dbManager;
        this.crypto = crypto;
        this.tokenService = tokenService;
        this.excelService = excelService;
        ensureSeedLoaded();
        ensureDefaultObservacoesColumn();
    }

    /**
     * Garante que a coluna padrão "Observações" (Tipo TEXTO) exista sempre por padrão no sistema.
     */
    private void ensureDefaultObservacoesColumn() {
        String checkSql = "SELECT COUNT(*) FROM colunas_dinamicas WHERE chave_json = ? OR LOWER(titulo_exibicao) = 'observações' OR LOWER(titulo_exibicao) = 'observacoes';";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(checkSql)) {
            ps.setString(1, DEFAULT_OBSERVACOES_KEY);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getInt(1) > 0) {
                    return;
                }
            }

            String insertSql = """
                INSERT INTO colunas_dinamicas (
                    chave_json, titulo_exibicao, tipo_dado, opcoes_lista_json,
                    ordem_exibicao, visivel, filtravel, imprimivel
                ) VALUES (?, 'Observações', 'TEXTO', '[]', 1, 1, 1, 1);
            """;
            try (PreparedStatement ins = conn.prepareStatement(insertSql)) {
                ins.setString(1, DEFAULT_OBSERVACOES_KEY);
                ins.executeUpdate();
            }
        } catch (Exception e) {
            AppDiagnostics.logWarning("ERR-CLI-DEFAULTCOL-01",
                    "Aviso ao verificar ou criar coluna padrão 'Observações' no SQLite", e);
        }
    }

    private void ensureSeedLoaded() {
        try (Connection conn = dbManager.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM clientes;")) {
            if (rs.next() && rs.getInt(1) > 0) {
                return;
            }
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CLI-SEEDCHECK-02",
                    "Erro ao verificar contagem inicial da tabela 'clientes' no banco SQLite", e);
        }

        List<ClienteRecord> seedRecords = excelService.loadSeedRecords();
        insertBatchInternal(seedRecords);
    }

    private void insertBatchInternal(List<ClienteRecord> records) {
        String sql = """
            INSERT INTO clientes (
                nome_enc, cpf_formatado_enc, cpf_hmac_index, senha_gov_enc,
                pagina_agenda, mes_agenda, ordem_pagina, status_carimbo, ultima_visita,
                nome_original_enc, cpf_original_enc, senha_gov_original_enc,
                custom_fields_enc, record_signature_hmac, criado_em, editado_em
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?);
        """;

        try (Connection conn = dbManager.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                String nowStr = LocalDateTime.now().toString();
                for (ClienteRecord rec : records) {
                    String cpfFmt = CpfValidator.formatCpf(rec.getCpfFormatado());
                    String cpfNum = CpfValidator.extractDigits(cpfFmt);
                    String hmacIdx = crypto.computeBlindIndex(cpfNum);
                    String sig = crypto.computeRecordSignature(
                            rec.getNome(), cpfNum, rec.getSenhaGov(), rec.getPaginaAgenda(), rec.getStatusCarimbo());
                    String customJson = objectMapper.writeValueAsString(rec.getCustomFields());

                    ps.setString(1, crypto.encrypt(rec.getNome()));
                    ps.setString(2, crypto.encrypt(cpfFmt));
                    ps.setString(3, hmacIdx);
                    ps.setString(4, crypto.encrypt(rec.getSenhaGov()));
                    ps.setString(5, rec.getPaginaAgenda());
                    ps.setString(6, rec.getMesAgenda());
                    ps.setInt(7, rec.getOrdemPagina());
                    ps.setString(8, rec.getStatusCarimbo());
                    ps.setString(9, rec.getUltimaVisita() != null ? rec.getUltimaVisita().toString() : null);
                    ps.setString(10, crypto.encrypt(rec.getNomeOriginal()));
                    ps.setString(11, crypto.encrypt(rec.getCpfOriginal()));
                    ps.setString(12, crypto.encrypt(rec.getSenhaGovOriginal()));
                    ps.setString(13, crypto.encrypt(customJson));
                    ps.setString(14, sig);
                    ps.setString(15, nowStr);
                    ps.setString(16, rec.getEditadoEm() != null ? rec.getEditadoEm().toString() : null);
                    ps.addBatch();
                }
                ps.executeBatch();
                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CLI-SEEDBATCH-03",
                    "Erro ao realizar carga inicial criptografada dos clientes no banco SQLite", e);
        }
    }

    public List<ClienteRecord> listarTodos() {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_READ);

        List<ClienteRecord> list = new ArrayList<>();
        String sql = "SELECT * FROM clientes ORDER BY id ASC;";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(mapRowToRecord(rs));
            }
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CLI-LIST-04",
                    "Erro ao listar e descriptografar registros da tabela 'clientes'", e);
        }
        return list;
    }

    private ClienteRecord mapRowToRecord(ResultSet rs) throws Exception {
        ClienteRecord rec = new ClienteRecord();
        rec.setId(rs.getInt("id"));
        rec.setNome(crypto.decrypt(rs.getString("nome_enc")));
        rec.setCpfFormatado(crypto.decrypt(rs.getString("cpf_formatado_enc")));
        rec.setCpfHmacIndex(rs.getString("cpf_hmac_index"));
        rec.setSenhaGov(crypto.decrypt(rs.getString("senha_gov_enc")));
        rec.setPaginaAgenda(rs.getString("pagina_agenda"));
        rec.setMesAgenda(rs.getString("mes_agenda"));
        rec.setOrdemPagina(rs.getInt("ordem_pagina"));
        rec.setStatusCarimbo(rs.getString("status_carimbo"));

        String uv = rs.getString("ultima_visita");
        if (uv != null && !uv.isBlank()) {
            rec.setUltimaVisita(LocalDateTime.parse(uv));
        }

        rec.setNomeOriginal(crypto.decrypt(rs.getString("nome_original_enc")));
        rec.setCpfOriginal(crypto.decrypt(rs.getString("cpf_original_enc")));
        rec.setSenhaGovOriginal(crypto.decrypt(rs.getString("senha_gov_original_enc")));

        String customEnc = rs.getString("custom_fields_enc");
        if (customEnc != null && !customEnc.isBlank()) {
            String customJson = crypto.decrypt(customEnc);
            Map<String, String> map = objectMapper.readValue(
                    customJson, new TypeReference<LinkedHashMap<String, String>>() {});
            rec.setCustomFields(map);
        }

        String criado = rs.getString("criado_em");
        if (criado != null && !criado.isBlank()) {
            rec.setCriadoEm(LocalDateTime.parse(criado));
        }

        String editado = rs.getString("editado_em");
        if (editado != null && !editado.isBlank()) {
            rec.setEditadoEm(LocalDateTime.parse(editado));
        }
        return rec;
    }

    public ClienteRecord criarNovoCliente(ClienteRecord novo) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE);

        LocalDateTime now = LocalDateTime.now();
        novo.setCpfFormatado(CpfValidator.formatCpf(novo.getCpfFormatado()));
        novo.setStatusCarimbo(ClienteRecord.STATUS_AZUL);
        novo.setCriadoEm(now);
        novo.setEditadoEm(now);
        novo.setUltimaVisita(now);
        novo.setNomeOriginal(novo.getNome());
        novo.setCpfOriginal(novo.getCpfFormatado());
        novo.setSenhaGovOriginal(novo.getSenhaGov());

        String cpfNum = novo.getCpfNumeros();
        String hmacIdx = crypto.computeBlindIndex(cpfNum);
        String sig = crypto.computeRecordSignature(
                novo.getNome(), cpfNum, novo.getSenhaGov(), novo.getPaginaAgenda(), novo.getStatusCarimbo());

        String sql = """
            INSERT INTO clientes (
                nome_enc, cpf_formatado_enc, cpf_hmac_index, senha_gov_enc,
                pagina_agenda, mes_agenda, ordem_pagina, status_carimbo, ultima_visita,
                nome_original_enc, cpf_original_enc, senha_gov_original_enc,
                custom_fields_enc, record_signature_hmac, criado_em, editado_em
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?);
        """;

        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            String customJson = objectMapper.writeValueAsString(novo.getCustomFields());

            ps.setString(1, crypto.encrypt(novo.getNome()));
            ps.setString(2, crypto.encrypt(novo.getCpfFormatado()));
            ps.setString(3, hmacIdx);
            ps.setString(4, crypto.encrypt(novo.getSenhaGov()));
            ps.setString(5, novo.getPaginaAgenda());
            ps.setString(6, novo.getMesAgenda());
            ps.setInt(7, novo.getOrdemPagina());
            ps.setString(8, novo.getStatusCarimbo());
            ps.setString(9, now.toString());
            ps.setString(10, crypto.encrypt(novo.getNomeOriginal()));
            ps.setString(11, crypto.encrypt(novo.getCpfOriginal()));
            ps.setString(12, crypto.encrypt(novo.getSenhaGovOriginal()));
            ps.setString(13, crypto.encrypt(customJson));
            ps.setString(14, sig);
            ps.setString(15, now.toString());
            ps.setString(16, now.toString());
            ps.executeUpdate();

            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    novo.setId(keys.getInt(1));
                }
            }
            novo.setCpfHmacIndex(hmacIdx);
            return novo;
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CLI-CREATE-05",
                    "Erro ao cadastrar novo cliente criptografado ('" + novo.getNome() + "')", e);
        }
    }

    public void atualizarCliente(ClienteRecord anterior, ClienteRecord atualizado) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE);
        String jti = tokenService.getCurrentJti();

        LocalDateTime now = LocalDateTime.now();
        atualizado.setCpfFormatado(CpfValidator.formatCpf(atualizado.getCpfFormatado()));
        atualizado.setStatusCarimbo(ClienteRecord.STATUS_AZUL);
        atualizado.setEditadoEm(now);
        atualizado.setUltimaVisita(now);

        String cpfNum = atualizado.getCpfNumeros();
        String hmacIdx = crypto.computeBlindIndex(cpfNum);
        String sig = crypto.computeRecordSignature(
                atualizado.getNome(), cpfNum, atualizado.getSenhaGov(),
                atualizado.getPaginaAgenda(), atualizado.getStatusCarimbo());
        atualizado.setCpfHmacIndex(hmacIdx);

        String sql = """
            UPDATE clientes SET
                nome_enc = ?,
                cpf_formatado_enc = ?,
                cpf_hmac_index = ?,
                senha_gov_enc = ?,
                pagina_agenda = ?,
                mes_agenda = ?,
                ordem_pagina = ?,
                status_carimbo = 'AZUL',
                ultima_visita = ?,
                custom_fields_enc = ?,
                record_signature_hmac = ?,
                editado_em = ?
            WHERE id = ?;
        """;

        try (Connection conn = dbManager.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                String customJson = objectMapper.writeValueAsString(atualizado.getCustomFields());

                ps.setString(1, crypto.encrypt(atualizado.getNome()));
                ps.setString(2, crypto.encrypt(atualizado.getCpfFormatado()));
                ps.setString(3, hmacIdx);
                ps.setString(4, crypto.encrypt(atualizado.getSenhaGov()));
                ps.setString(5, atualizado.getPaginaAgenda());
                ps.setString(6, atualizado.getMesAgenda());
                ps.setInt(7, atualizado.getOrdemPagina());
                ps.setString(8, now.toString());
                ps.setString(9, crypto.encrypt(customJson));
                ps.setString(10, sig);
                ps.setString(11, now.toString());
                ps.setInt(12, atualizado.getId());
                ps.executeUpdate();

                if (anterior != null) {
                    registrarDiffSeAlterado(conn, atualizado.getId(), "Nome", anterior.getNome(), atualizado.getNome(), jti, now);
                    registrarDiffSeAlterado(conn, atualizado.getId(), "CPF", anterior.getCpfFormatado(), atualizado.getCpfFormatado(), jti, now);
                    registrarDiffSeAlterado(conn, atualizado.getId(), "Senha Gov", anterior.getSenhaGov(), atualizado.getSenhaGov(), jti, now);
                    registrarDiffSeAlterado(conn, atualizado.getId(), "Página da Agenda", anterior.getPaginaAgenda(), atualizado.getPaginaAgenda(), jti, now);
                }

                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CLI-UPDATE-06",
                    "Erro ao atualizar dados/histórico do cliente ID #" + atualizado.getId()
                            + " ('" + atualizado.getNome() + "')", e);
        }
    }

    private void registrarDiffSeAlterado(Connection conn, int clienteId, String campo,
                                         String antes, String depois, String jti, LocalDateTime now) throws Exception {
        if (Objects.equals(antes, depois)) {
            return;
        }
        String sqlHist = """
            INSERT INTO historico_edicoes (cliente_id, campo_alterado, valor_anterior_enc, valor_novo_enc, token_jti, data_hora)
            VALUES (?, ?, ?, ?, ?, ?);
        """;
        try (PreparedStatement ps = conn.prepareStatement(sqlHist)) {
            ps.setInt(1, clienteId);
            ps.setString(2, campo);
            ps.setString(3, crypto.encrypt(antes != null ? antes : ""));
            ps.setString(4, crypto.encrypt(depois != null ? depois : ""));
            ps.setString(5, jti);
            ps.setString(6, now.toString());
            ps.executeUpdate();
        }
    }

    public void atualizarStatusCarimbo(ClienteRecord rec, String novoStatus) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE);
        LocalDateTime now = LocalDateTime.now();
        boolean isAzul = ClienteRecord.STATUS_AZUL.equalsIgnoreCase(novoStatus);

        rec.setStatusCarimbo(isAzul ? ClienteRecord.STATUS_AZUL : ClienteRecord.STATUS_LARANJA);
        rec.setEditadoEm(isAzul ? now : null);

        String sig = crypto.computeRecordSignature(
                rec.getNome(), rec.getCpfNumeros(), rec.getSenhaGov(), rec.getPaginaAgenda(), rec.getStatusCarimbo());

        String sql = "UPDATE clientes SET status_carimbo = ?, editado_em = ?, record_signature_hmac = ? WHERE id = ?;";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, rec.getStatusCarimbo());
            ps.setString(2, isAzul ? now.toString() : null);
            ps.setString(3, sig);
            ps.setInt(4, rec.getId());
            ps.executeUpdate();
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CLI-STAMP-07",
                    "Erro ao alterar status do carimbo (" + novoStatus + ") para o cliente ID #" + rec.getId(), e);
        }
    }

    public void registrarVisita(ClienteRecord rec, String tipoEvento) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_READ);
        String jti = tokenService.getCurrentJti();
        LocalDateTime now = LocalDateTime.now();
        rec.setUltimaVisita(now);

        String sqlUpd = "UPDATE clientes SET ultima_visita = ? WHERE id = ?;";
        String sqlLog = "INSERT INTO historico_visitas (cliente_id, tipo_evento, token_jti, data_hora) VALUES (?, ?, ?, ?);";

        try (Connection conn = dbManager.getConnection()) {
            try (PreparedStatement ps1 = conn.prepareStatement(sqlUpd)) {
                ps1.setString(1, now.toString());
                ps1.setInt(2, rec.getId());
                ps1.executeUpdate();
            }
            try (PreparedStatement ps2 = conn.prepareStatement(sqlLog)) {
                ps2.setInt(1, rec.getId());
                ps2.setString(2, tipoEvento);
                ps2.setString(3, jti);
                ps2.setString(4, now.toString());
                ps2.executeUpdate();
            }
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CLI-VISIT-08",
                    "Erro ao registrar última visita (" + tipoEvento + ") para o cliente ID #" + rec.getId(), e);
        }
    }

    public void excluirCliente(int clienteId) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE);
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM clientes WHERE id = ?;")) {
            ps.setInt(1, clienteId);
            ps.executeUpdate();
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CLI-DELETE-09",
                    "Erro ao excluir registro do cliente ID #" + clienteId, e);
        }
    }

    public List<HistoricoEdicao> listarHistoricoEdicoes(int clienteId) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_READ);
        List<HistoricoEdicao> list = new ArrayList<>();
        String sql = "SELECT * FROM historico_edicoes WHERE cliente_id = ? ORDER BY id DESC;";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, clienteId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    HistoricoEdicao h = new HistoricoEdicao();
                    h.setId(rs.getInt("id"));
                    h.setClienteId(rs.getInt("cliente_id"));
                    h.setCampoAlterado(rs.getString("campo_alterado"));
                    h.setValorAnterior(crypto.decrypt(rs.getString("valor_anterior_enc")));
                    h.setValorNovo(crypto.decrypt(rs.getString("valor_novo_enc")));
                    h.setTokenJti(rs.getString("token_jti"));
                    h.setDataHora(LocalDateTime.parse(rs.getString("data_hora")));
                    list.add(h);
                }
            }
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CLI-HISTEDIT-10",
                    "Erro ao carregar histórico de edições do cliente ID #" + clienteId, e);
        }
        return list;
    }

    public List<HistoricoVisita> listarHistoricoVisitas(int clienteId) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_READ);
        List<HistoricoVisita> list = new ArrayList<>();
        String sql = "SELECT * FROM historico_visitas WHERE cliente_id = ? ORDER BY id DESC LIMIT 30;";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, clienteId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    HistoricoVisita v = new HistoricoVisita();
                    v.setId(rs.getInt("id"));
                    v.setClienteId(rs.getInt("cliente_id"));
                    v.setTipoEvento(rs.getString("tipo_evento"));
                    v.setTokenJti(rs.getString("token_jti"));
                    v.setDataHora(LocalDateTime.parse(rs.getString("data_hora")));
                    list.add(v);
                }
            }
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CLI-HISTVISIT-11",
                    "Erro ao carregar histórico de visitas do cliente ID #" + clienteId, e);
        }
        return list;
    }

    // ==================== MOTOR DE AVISOS / ALERTAS AGENDADOS (SINO) ====================

    public AvisoCliente criarAviso(int clienteId, LocalDateTime dataHoraAgendada, String observacaoAviso) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE);
        LocalDateTime now = LocalDateTime.now();

        String sql = """
            INSERT INTO avisos_clientes (
                cliente_id, data_hora_agendada, observacao_aviso_enc, status, criado_em
            ) VALUES (?, ?, ?, 'PENDENTE', ?);
        """;

        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, clienteId);
            ps.setString(2, dataHoraAgendada.toString());
            ps.setString(3, crypto.encrypt(observacaoAviso != null ? observacaoAviso.trim() : ""));
            ps.setString(4, now.toString());
            ps.executeUpdate();

            AvisoCliente aviso = new AvisoCliente();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    aviso.setId(keys.getInt(1));
                }
            }
            aviso.setClienteId(clienteId);
            aviso.setDataHoraAgendada(dataHoraAgendada);
            aviso.setObservacaoAviso(observacaoAviso);
            aviso.setStatus(AvisoCliente.STATUS_PENDENTE);
            aviso.setCriadoEm(now);
            return aviso;
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-ALERT-CREATE-12",
                    "Erro ao criar aviso agendado para o cliente ID #" + clienteId, e);
        }
    }

    /**
     * Encerra um alerta (com ou sem observação de encerramento) e mantém gravado no histórico de alertas do cliente.
     */
    public void encerrarAviso(int avisoId, String observacaoEncerramento) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE);
        LocalDateTime now = LocalDateTime.now();

        String sql = """
            UPDATE avisos_clientes SET
                status = 'ENCERRADO',
                observacao_encerramento_enc = ?,
                encerrado_em = ?
            WHERE id = ?;
        """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            String obsEnc = (observacaoEncerramento != null && !observacaoEncerramento.isBlank())
                    ? crypto.encrypt(observacaoEncerramento.trim())
                    : null;
            ps.setString(1, obsEnc);
            ps.setString(2, now.toString());
            ps.setInt(3, avisoId);
            ps.executeUpdate();
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-ALERT-CLOSE-13",
                    "Erro ao encerrar aviso ID #" + avisoId + " do cliente", e);
        }
    }

    public void adiarAviso(int avisoId, LocalDateTime novaDataHora) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE);
        String sql = "UPDATE avisos_clientes SET data_hora_agendada = ?, status = 'PENDENTE' WHERE id = ?;";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, novaDataHora.toString());
            ps.setInt(2, avisoId);
            ps.executeUpdate();
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-ALERT-SNOOZE-14",
                    "Erro ao adiar aviso agendado ID #" + avisoId, e);
        }
    }

    public void excluirAviso(int avisoId) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE);
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM avisos_clientes WHERE id = ?;")) {
            ps.setInt(1, avisoId);
            ps.executeUpdate();
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-ALERT-DELETE-15",
                    "Erro ao excluir aviso ID #" + avisoId + " do histórico", e);
        }
    }

    public List<AvisoCliente> listarTodosAvisos(Map<Integer, ClienteRecord> clientesMap) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_READ);
        List<AvisoCliente> list = new ArrayList<>();
        String sql = "SELECT * FROM avisos_clientes ORDER BY CASE WHEN status = 'PENDENTE' THEN 0 ELSE 1 END ASC, data_hora_agendada ASC;";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                AvisoCliente av = mapRowToAviso(rs);
                if (clientesMap != null) {
                    av.setCliente(clientesMap.get(av.getClienteId()));
                }
                list.add(av);
            }
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-ALERT-LISTALL-16",
                    "Erro ao listar avisos agendados da tabela 'avisos_clientes'", e);
        }
        return list;
    }

    public List<AvisoCliente> listarAvisosPorCliente(int clienteId) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_READ);
        List<AvisoCliente> list = new ArrayList<>();
        String sql = "SELECT * FROM avisos_clientes WHERE cliente_id = ? ORDER BY id DESC;";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, clienteId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapRowToAviso(rs));
                }
            }
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-ALERT-LISTCLI-17",
                    "Erro ao listar histórico de alertas do cliente ID #" + clienteId, e);
        }
        return list;
    }

    private AvisoCliente mapRowToAviso(ResultSet rs) {
        try {
            AvisoCliente av = new AvisoCliente();
            av.setId(rs.getInt("id"));
            av.setClienteId(rs.getInt("cliente_id"));
            av.setDataHoraAgendada(LocalDateTime.parse(rs.getString("data_hora_agendada")));
            av.setObservacaoAviso(crypto.decrypt(rs.getString("observacao_aviso_enc")));
            av.setStatus(rs.getString("status"));

            String obsEnc = rs.getString("observacao_encerramento_enc");
            if (obsEnc != null && !obsEnc.isBlank()) {
                av.setObservacaoEncerramento(crypto.decrypt(obsEnc));
            }
            String cr = rs.getString("criado_em");
            if (cr != null && !cr.isBlank()) {
                av.setCriadoEm(LocalDateTime.parse(cr));
            }
            String enc = rs.getString("encerrado_em");
            if (enc != null && !enc.isBlank()) {
                av.setEncerradoEm(LocalDateTime.parse(enc));
            }
            return av;
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-ALERT-DECRYPT-18",
                    "Erro ao ler/descriptografar registro de aviso da tabela 'avisos_clientes'", e);
        }
    }

    // ==================== COLUNAS DINÂMICAS (AJUSTES) ====================

    public List<ColunaDinamica> listarColunasDinamicas() {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_READ);
        List<ColunaDinamica> cols = new ArrayList<>();
        String sql = "SELECT * FROM colunas_dinamicas ORDER BY ordem_exibicao ASC, id ASC;";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                ColunaDinamica c = new ColunaDinamica();
                c.setId(rs.getInt("id"));
                c.setChaveJson(rs.getString("chave_json"));
                c.setTituloExibicao(rs.getString("titulo_exibicao"));
                c.setTipoDado(rs.getString("tipo_dado"));
                String opcoesStr = rs.getString("opcoes_lista_json");
                if (opcoesStr != null && !opcoesStr.isBlank()) {
                    List<String> opcoes = objectMapper.readValue(opcoesStr, new TypeReference<List<String>>() {});
                    c.setOpcoesLista(opcoes);
                }
                c.setOrdemExibicao(rs.getInt("ordem_exibicao"));
                c.setVisivel(rs.getInt("visivel") == 1);
                c.setFiltravel(rs.getInt("filtravel") == 1);
                c.setImprimivel(rs.getInt("imprimivel") == 1);
                cols.add(c);
            }
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-COL-LIST-19",
                    "Erro ao listar colunas dinâmicas personalizadas", e);
        }
        return cols;
    }

    public ColunaDinamica criarColunaDinamica(String titulo, String tipoDado, List<String> opcoesLista,
                                              boolean visivel, boolean filtravel, boolean imprimivel) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_SETTINGS);
        String slug = "col_" + titulo.toLowerCase()
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "") + "_" + (System.currentTimeMillis() % 10000);

        List<ColunaDinamica> atuais = listarColunasDinamicas();
        int ordem = atuais.size() + 1;

        String sql = """
            INSERT INTO colunas_dinamicas (
                chave_json, titulo_exibicao, tipo_dado, opcoes_lista_json,
                ordem_exibicao, visivel, filtravel, imprimivel
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?);
        """;

        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            String opcoesJson = objectMapper.writeValueAsString(opcoesLista != null ? opcoesLista : Collections.emptyList());
            ps.setString(1, slug);
            ps.setString(2, titulo.trim());
            ps.setString(3, tipoDado);
            ps.setString(4, opcoesJson);
            ps.setInt(5, ordem);
            ps.setInt(6, visivel ? 1 : 0);
            ps.setInt(7, filtravel ? 1 : 0);
            ps.setInt(8, imprimivel ? 1 : 0);
            ps.executeUpdate();

            ColunaDinamica col = new ColunaDinamica(slug, titulo.trim(), tipoDado, ordem);
            col.setOpcoesLista(opcoesLista);
            col.setVisivel(visivel);
            col.setFiltravel(filtravel);
            col.setImprimivel(imprimivel);
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    col.setId(keys.getInt(1));
                }
            }
            return col;
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-COL-CREATE-20",
                    "Erro ao criar nova coluna dinâmica '" + titulo + "'", e);
        }
    }

    public void atualizarColunaDinamica(ColunaDinamica col) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_SETTINGS);
        String sql = """
            UPDATE colunas_dinamicas SET
                titulo_exibicao = ?, tipo_dado = ?, opcoes_lista_json = ?,
                ordem_exibicao = ?, visivel = ?, filtravel = ?, imprimivel = ?
            WHERE id = ?;
        """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            String opcoesJson = objectMapper.writeValueAsString(col.getOpcoesLista());
            ps.setString(1, col.getTituloExibicao());
            ps.setString(2, col.getTipoDado());
            ps.setString(3, opcoesJson);
            ps.setInt(4, col.getOrdemExibicao());
            ps.setInt(5, col.isVisivel() ? 1 : 0);
            ps.setInt(6, col.isFiltravel() ? 1 : 0);
            ps.setInt(7, col.isImprimivel() ? 1 : 0);
            ps.setInt(8, col.getId());
            ps.executeUpdate();
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-COL-UPDATE-21",
                    "Erro ao atualizar coluna dinâmica ID #" + col.getId() + " ('" + col.getTituloExibicao() + "')", e);
        }
    }

    public void excluirColunaDinamica(int colId) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_SETTINGS);
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM colunas_dinamicas WHERE id = ?;")) {
            ps.setInt(1, colId);
            ps.executeUpdate();
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-COL-DELETE-22",
                    "Erro ao excluir coluna dinâmica ID #" + colId, e);
        }
    }

    // ==================== CONFIGURAÇÕES CRIPTOGRAFADAS ====================

    public void salvarConfiguracao(String chave, String valor) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_SETTINGS);
        String sql = """
            INSERT INTO configuracoes_sistema (chave, valor_enc) VALUES (?, ?)
            ON CONFLICT(chave) DO UPDATE SET valor_enc = excluded.valor_enc;
        """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, chave);
            ps.setString(2, crypto.encrypt(valor != null ? valor : ""));
            ps.executeUpdate();
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CFG-SAVE-23",
                    "Erro ao salvar configuração criptografada '" + chave + "'", e);
        }
    }

    public String obterConfiguracao(String chave, String padrao) {
        String sql = "SELECT valor_enc FROM configuracoes_sistema WHERE chave = ?;";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, chave);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return crypto.decrypt(rs.getString("valor_enc"));
                }
            }
        } catch (Exception e) {
            AppDiagnostics.logWarning("ERR-CFG-READ-24",
                    "Aviso ao ler configuração '" + chave + "' (retornando valor padrão)", e);
        }
        return padrao;
    }
}
