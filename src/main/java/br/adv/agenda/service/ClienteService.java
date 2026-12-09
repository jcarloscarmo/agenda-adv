package br.adv.agenda.service;

import br.adv.agenda.db.DatabaseManager;
import br.adv.agenda.model.AvisoCliente;
import br.adv.agenda.model.ClienteRecord;
import br.adv.agenda.model.ColunaDinamica;
import br.adv.agenda.model.CredencialCliente;
import br.adv.agenda.model.HistoricoEdicao;
import br.adv.agenda.model.HistoricoVisita;
import br.adv.agenda.model.TagCliente;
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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Serviço Principal de Negócio do AgendaAdv Open Source (v2.0):
 * - Persistência Criptografada (AES-256-GCM + SQLCipher)
 * - Cofre de Múltiplas Credenciais por Cliente (1:N)
 * - Etiquetas / Tags Coloridas (N:N)
 * - Colunas Personalizadas Dinâmicas (incluindo "Observações")
 * - Motor de Alertas Agendados e Histórico de Auditoria
 * - Gerador de Dados Fictícios de Demonstração (Modo Demo)
 */
public class ClienteService {

    public static final String DEFAULT_OBSERVACOES_KEY = "col_observacoes";

    private final DatabaseManager dbManager;
    private final FieldEncryptionService crypto;
    private final JwtJweTokenService tokenService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ClienteService(DatabaseManager dbManager,
                          FieldEncryptionService crypto,
                          JwtJweTokenService tokenService) {
        this.dbManager = dbManager;
        this.crypto = crypto;
        this.tokenService = tokenService;
        ensureDefaultObservacoesColumn();
        ensureDefaultTags();
    }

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

    private void ensureDefaultTags() {
        try (Connection conn = dbManager.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM tags;")) {
            if (rs.next() && rs.getInt(1) > 0) {
                return;
            }
            String[][] defaults = {
                    {"Previdenciário", "#2563eb"},
                    {"Trabalhista", "#059669"},
                    {"Cível", "#7c3aed"},
                    {"Prioritário", "#dc2626"},
                    {"Aguardando Docs", "#d97706"}
            };
            String sql = "INSERT OR IGNORE INTO tags (nome, cor_hex) VALUES (?, ?);";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (String[] pair : defaults) {
                    ps.setString(1, pair[0]);
                    ps.setString(2, pair[1]);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        } catch (Exception e) {
            AppDiagnostics.logWarning("ERR-CLI-DEFAULTTAGS-02",
                    "Aviso ao inicializar tags padrão no SQLite", e);
        }
    }

    // ==================== CLIENTES + CREDENCIAIS + TAGS ====================

    public List<ClienteRecord> listarTodos() {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_READ);

        List<ClienteRecord> list = new ArrayList<>();
        Map<Integer, ClienteRecord> byId = new LinkedHashMap<>();

        try (Connection conn = dbManager.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM clientes ORDER BY id ASC;");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ClienteRecord rec = mapRowToRecord(rs);
                    list.add(rec);
                    byId.put(rec.getId(), rec);
                }
            }

            if (!byId.isEmpty()) {
                loadAllCredentialsIntoClients(conn, byId);
                loadAllTagsIntoClients(conn, byId);
            }
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CLI-LIST-04",
                    "Erro ao listar e descriptografar registros da tabela 'clientes'", e);
        }
        return list;
    }

    private void loadAllCredentialsIntoClients(Connection conn, Map<Integer, ClienteRecord> byId) throws Exception {
        String sql = "SELECT * FROM cliente_credenciais ORDER BY cliente_id ASC, ordem ASC, id ASC;";
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                int clienteId = rs.getInt("cliente_id");
                ClienteRecord parent = byId.get(clienteId);
                if (parent == null) continue;

                CredencialCliente cred = new CredencialCliente();
                cred.setId(rs.getInt("id"));
                cred.setClienteId(clienteId);
                cred.setServico(crypto.decrypt(rs.getString("servico_enc")));
                String u = rs.getString("usuario_login_enc");
                if (u != null && !u.isBlank()) cred.setUsuarioLogin(crypto.decrypt(u));
                cred.setSenha(crypto.decrypt(rs.getString("senha_enc")));
                String o = rs.getString("observacao_enc");
                if (o != null && !o.isBlank()) cred.setObservacao(crypto.decrypt(o));
                cred.setOrdem(rs.getInt("ordem"));
                String cr = rs.getString("criado_em");
                if (cr != null && !cr.isBlank()) cred.setCriadoEm(LocalDateTime.parse(cr));
                String up = rs.getString("atualizado_em");
                if (up != null && !up.isBlank()) cred.setAtualizadoEm(LocalDateTime.parse(up));

                parent.getCredenciais().add(cred);
            }
        }
    }

    private void loadAllTagsIntoClients(Connection conn, Map<Integer, ClienteRecord> byId) throws Exception {
        String sql = """
            SELECT ct.cliente_id, t.id, t.nome, t.cor_hex
            FROM cliente_tags ct
            INNER JOIN tags t ON t.id = ct.tag_id
            ORDER BY t.nome ASC;
        """;
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                int clienteId = rs.getInt("cliente_id");
                ClienteRecord parent = byId.get(clienteId);
                if (parent == null) continue;
                parent.getTags().add(new TagCliente(rs.getInt("id"), rs.getString("nome"), rs.getString("cor_hex")));
            }
        }
    }

    private ClienteRecord mapRowToRecord(ResultSet rs) throws Exception {
        ClienteRecord rec = new ClienteRecord();
        rec.setId(rs.getInt("id"));
        rec.setNome(crypto.decrypt(rs.getString("nome_enc")));
        rec.setCpfFormatado(crypto.decrypt(rs.getString("cpf_formatado_enc")));
        rec.setCpfHmacIndex(rs.getString("cpf_hmac_index"));
        rec.setStatus(rs.getString("status"));

        String uv = rs.getString("ultima_visita");
        if (uv != null && !uv.isBlank()) {
            rec.setUltimaVisita(LocalDateTime.parse(uv));
        }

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
        if (novo.getStatus() == null || novo.getStatus().isBlank()) {
            novo.setStatus(ClienteRecord.STATUS_ATIVO);
        }
        novo.setCriadoEm(now);
        novo.setEditadoEm(now);
        if (novo.getUltimaVisita() == null) {
            novo.setUltimaVisita(now);
        }

        String cpfNum = novo.getCpfNumeros();
        String hmacIdx = crypto.computeBlindIndex(cpfNum);
        String sig = crypto.computeRecordSignature(
                novo.getNome(), cpfNum, novo.getStatus(), novo.getCredenciaisResumo());

        String sql = """
            INSERT INTO clientes (
                nome_enc, cpf_formatado_enc, cpf_hmac_index, status, ultima_visita,
                custom_fields_enc, record_signature_hmac, criado_em, editado_em
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?);
        """;

        try (Connection conn = dbManager.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String customJson = objectMapper.writeValueAsString(novo.getCustomFields());
                try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, crypto.encrypt(novo.getNome()));
                    ps.setString(2, crypto.encrypt(novo.getCpfFormatado()));
                    ps.setString(3, hmacIdx);
                    ps.setString(4, novo.getStatus());
                    ps.setString(5, novo.getUltimaVisita() != null ? novo.getUltimaVisita().toString() : null);
                    ps.setString(6, crypto.encrypt(customJson));
                    ps.setString(7, sig);
                    ps.setString(8, now.toString());
                    ps.setString(9, now.toString());
                    ps.executeUpdate();

                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        if (keys.next()) {
                            novo.setId(keys.getInt(1));
                        }
                    }
                }
                novo.setCpfHmacIndex(hmacIdx);

                replaceClientCredentials(conn, novo.getId(), novo.getCredenciais(), now);
                replaceClientTags(conn, novo.getId(), novo.getTags());

                conn.commit();
                return novo;
            } catch (Exception e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CLI-CREATE-05",
                    "Erro ao cadastrar novo cliente criptografado ('" + novo.getNome() + "')", e);
        }
    }

    public int importarClientesEmLote(List<ClienteRecord> novos) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE);
        if (novos == null || novos.isEmpty()) {
            return 0;
        }
        int imported = 0;
        for (ClienteRecord rec : novos) {
            if (rec == null || (rec.getNome().isBlank() && rec.getCpfNumeros().isBlank())) {
                continue;
            }
            // Garante que tags referenciadas pelo nome existam no banco
            if (!rec.getTags().isEmpty()) {
                List<TagCliente> resolvedTags = new ArrayList<>();
                for (TagCliente t : rec.getTags()) {
                    if (t.getId() > 0) {
                        resolvedTags.add(t);
                    } else if (!t.getNome().isBlank()) {
                        resolvedTags.add(obterOuCriarTag(t.getNome(), t.getCorHex()));
                    }
                }
                rec.setTags(resolvedTags);
            }
            criarNovoCliente(rec);
            imported++;
        }
        return imported;
    }

    public void atualizarCliente(ClienteRecord anterior, ClienteRecord atualizado) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE);
        String jti = tokenService.getCurrentJti();

        LocalDateTime now = LocalDateTime.now();
        atualizado.setCpfFormatado(CpfValidator.formatCpf(atualizado.getCpfFormatado()));
        atualizado.setEditadoEm(now);
        atualizado.setUltimaVisita(now);

        String cpfNum = atualizado.getCpfNumeros();
        String hmacIdx = crypto.computeBlindIndex(cpfNum);
        String sig = crypto.computeRecordSignature(
                atualizado.getNome(), cpfNum, atualizado.getStatus(), atualizado.getCredenciaisResumo());
        atualizado.setCpfHmacIndex(hmacIdx);

        String sql = """
            UPDATE clientes SET
                nome_enc = ?,
                cpf_formatado_enc = ?,
                cpf_hmac_index = ?,
                status = ?,
                ultima_visita = ?,
                custom_fields_enc = ?,
                record_signature_hmac = ?,
                editado_em = ?
            WHERE id = ?;
        """;

        try (Connection conn = dbManager.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String customJson = objectMapper.writeValueAsString(atualizado.getCustomFields());
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setString(1, crypto.encrypt(atualizado.getNome()));
                    ps.setString(2, crypto.encrypt(atualizado.getCpfFormatado()));
                    ps.setString(3, hmacIdx);
                    ps.setString(4, atualizado.getStatus());
                    ps.setString(5, now.toString());
                    ps.setString(6, crypto.encrypt(customJson));
                    ps.setString(7, sig);
                    ps.setString(8, now.toString());
                    ps.setInt(9, atualizado.getId());
                    ps.executeUpdate();
                }

                replaceClientCredentials(conn, atualizado.getId(), atualizado.getCredenciais(), now);
                replaceClientTags(conn, atualizado.getId(), atualizado.getTags());

                if (anterior != null) {
                    registrarDiffSeAlterado(conn, atualizado.getId(), "Nome", anterior.getNome(), atualizado.getNome(), jti, now);
                    registrarDiffSeAlterado(conn, atualizado.getId(), "CPF", anterior.getCpfFormatado(), atualizado.getCpfFormatado(), jti, now);
                    registrarDiffSeAlterado(conn, atualizado.getId(), "Status", anterior.getStatusLabel(), atualizado.getStatusLabel(), jti, now);
                    registrarDiffSeAlterado(conn, atualizado.getId(), "Tags", anterior.getTagsResumo(), atualizado.getTagsResumo(), jti, now);
                    registrarDiffSeAlterado(conn, atualizado.getId(), "Credenciais",
                            formatCredentialsForAudit(anterior.getCredenciais()),
                            formatCredentialsForAudit(atualizado.getCredenciais()), jti, now);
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

    private String formatCredentialsForAudit(List<CredencialCliente> creds) {
        if (creds == null || creds.isEmpty()) return "(nenhuma)";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < creds.size(); i++) {
            CredencialCliente c = creds.get(i);
            if (i > 0) sb.append(" | ");
            sb.append(c.getServico()).append(": ").append(c.getSenha());
        }
        return sb.toString();
    }

    private void replaceClientCredentials(Connection conn, int clienteId,
                                          List<CredencialCliente> credenciais, LocalDateTime now) throws Exception {
        try (PreparedStatement del = conn.prepareStatement("DELETE FROM cliente_credenciais WHERE cliente_id = ?;")) {
            del.setInt(1, clienteId);
            del.executeUpdate();
        }
        if (credenciais == null || credenciais.isEmpty()) {
            return;
        }
        String insSql = """
            INSERT INTO cliente_credenciais (
                cliente_id, servico_enc, usuario_login_enc, senha_enc, observacao_enc, ordem, criado_em, atualizado_em
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?);
        """;
        int ordem = 1;
        try (PreparedStatement ins = conn.prepareStatement(insSql, Statement.RETURN_GENERATED_KEYS)) {
            for (CredencialCliente cred : credenciais) {
                if (cred == null) continue;
                if (cred.getServico().isBlank() && cred.getSenha().isBlank() && cred.getUsuarioLogin().isBlank()) {
                    continue;
                }
                cred.setClienteId(clienteId);
                cred.setOrdem(ordem);
                if (cred.getCriadoEm() == null) cred.setCriadoEm(now);
                cred.setAtualizadoEm(now);

                ins.setInt(1, clienteId);
                ins.setString(2, crypto.encrypt(cred.getServico()));
                ins.setString(3, cred.getUsuarioLogin().isBlank() ? null : crypto.encrypt(cred.getUsuarioLogin()));
                ins.setString(4, crypto.encrypt(cred.getSenha()));
                ins.setString(5, cred.getObservacao().isBlank() ? null : crypto.encrypt(cred.getObservacao()));
                ins.setInt(6, ordem++);
                ins.setString(7, cred.getCriadoEm().toString());
                ins.setString(8, now.toString());
                ins.executeUpdate();

                try (ResultSet keys = ins.getGeneratedKeys()) {
                    if (keys.next()) {
                        cred.setId(keys.getInt(1));
                    }
                }
            }
        }
    }

    private void replaceClientTags(Connection conn, int clienteId, List<TagCliente> tags) throws Exception {
        try (PreparedStatement del = conn.prepareStatement("DELETE FROM cliente_tags WHERE cliente_id = ?;")) {
            del.setInt(1, clienteId);
            del.executeUpdate();
        }
        if (tags == null || tags.isEmpty()) {
            return;
        }
        String insSql = "INSERT OR IGNORE INTO cliente_tags (cliente_id, tag_id) VALUES (?, ?);";
        try (PreparedStatement ins = conn.prepareStatement(insSql)) {
            for (TagCliente t : tags) {
                if (t != null && t.getId() > 0) {
                    ins.setInt(1, clienteId);
                    ins.setInt(2, t.getId());
                    ins.addBatch();
                }
            }
            ins.executeBatch();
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

    public void atualizarStatusCliente(ClienteRecord rec, String novoStatus) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE);
        LocalDateTime now = LocalDateTime.now();
        rec.setStatus(novoStatus);
        rec.setEditadoEm(now);

        String sig = crypto.computeRecordSignature(
                rec.getNome(), rec.getCpfNumeros(), rec.getStatus(), rec.getCredenciaisResumo());

        String sql = "UPDATE clientes SET status = ?, editado_em = ?, record_signature_hmac = ? WHERE id = ?;";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, rec.getStatus());
            ps.setString(2, now.toString());
            ps.setString(3, sig);
            ps.setInt(4, rec.getId());
            ps.executeUpdate();
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CLI-STATUS-07",
                    "Erro ao alterar status (" + novoStatus + ") para o cliente ID #" + rec.getId(), e);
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

    // ==================== TAGS / ETIQUETAS ====================

    public List<TagCliente> listarTags() {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_READ);
        List<TagCliente> list = new ArrayList<>();
        String sql = "SELECT id, nome, cor_hex FROM tags ORDER BY nome ASC;";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(new TagCliente(rs.getInt("id"), rs.getString("nome"), rs.getString("cor_hex")));
            }
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-TAG-LIST-25", "Erro ao listar tags", e);
        }
        return list;
    }

    public TagCliente obterOuCriarTag(String nome, String corHex) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE);
        String cleanName = nome != null ? nome.trim() : "";
        if (cleanName.isBlank()) {
            throw new IllegalArgumentException("O nome da tag não pode ser vazio.");
        }
        for (TagCliente existing : listarTags()) {
            if (existing.getNome().equalsIgnoreCase(cleanName)) {
                return existing;
            }
        }
        String color = (corHex != null && !corHex.isBlank()) ? corHex.trim() : "#2563eb";
        String sql = "INSERT INTO tags (nome, cor_hex) VALUES (?, ?);";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, cleanName);
            ps.setString(2, color);
            ps.executeUpdate();
            int id = 0;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) id = keys.getInt(1);
            }
            return new TagCliente(id, cleanName, color);
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-TAG-CREATE-26", "Erro ao criar tag '" + cleanName + "'", e);
        }
    }

    public void excluirTag(int tagId) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_SETTINGS);
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM tags WHERE id = ?;")) {
            ps.setInt(1, tagId);
            ps.executeUpdate();
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-TAG-DELETE-27", "Erro ao excluir tag ID #" + tagId, e);
        }
    }

    // ==================== HISTÓRICOS ====================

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

    // ==================== MOTOR DE AVISOS / ALERTAS AGENDADOS ====================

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

    // ==================== COLUNAS DINÂMICAS ====================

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
        List<ColunaDinamica> atuais = listarColunasDinamicas();
        for (ColunaDinamica existing : atuais) {
            if (existing.getTituloExibicao().equalsIgnoreCase(titulo.trim())) {
                return existing;
            }
        }

        String slug = "col_" + titulo.toLowerCase()
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "") + "_" + (System.currentTimeMillis() % 10000);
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

    // ==================== GERADOR DE DADOS DEMO (FICTÍCIOS) ====================

    /**
     * Popula uma base fictícia realista de 12 clientes, múltiplas credenciais, tags e alertas
     * para demonstração e testes de novos usuários do GitHub (sem nenhum dado real).
     */
    public int carregarDadosDemonstracao() {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE);
        ensureDefaultTags();

        Map<String, TagCliente> tagsByName = new HashMap<>();
        for (TagCliente t : listarTags()) {
            tagsByName.put(t.getNome().toLowerCase(), t);
        }

        ColunaDinamica colTelefone = criarColunaDinamica("Telefone / WhatsApp", ColunaDinamica.TIPO_TEXTO,
                Collections.emptyList(), true, true, true);

        record DemoRow(String nome, String cpf, String status, String tel, String obs,
                       String[] tags, String[][] creds) {}

        List<DemoRow> rows = List.of(
                new DemoRow("Ana Carolina Ferreira", "529.982.247-25", ClienteRecord.STATUS_ATIVO, "(11) 98765-4321",
                        "Aposentadoria por idade — protocolo INSS em análise.",
                        new String[]{"Previdenciário", "Prioritário"},
                        new String[][]{{"Gov.br / Meu INSS", "", "AnaFerreira@2026", "Acesso nível Prata"},
                                {"e-CAC (Receita Federal)", "", "Ecac#Ana26", "Declaração IR 2025"}}),
                new DemoRow("Bruno Henrique Almeida", "111.444.777-35", ClienteRecord.STATUS_ATIVO, "(11) 97654-1234",
                        "Reclamação trabalhista — audiência de instrução marcada.",
                        new String[]{"Trabalhista"},
                        new String[][]{{"Gov.br / Meu INSS", "", "Bruno#Trab26", ""},
                                {"FGTS / Caixa", "", "Fgts8821@", "Extrato analítico pendente"}}),
                new DemoRow("Carla Beatriz Nogueira", "390.533.447-05", ClienteRecord.STATUS_PENDENTE, "(21) 99123-4567",
                        "Falta enviar CTPS digitalizada e comprovante de residência.",
                        new String[]{"Previdenciário", "Aguardando Docs"},
                        new String[][]{{"Gov.br / Meu INSS", "", "CarlaN@2026", ""}}),
                new DemoRow("Diego Rafael Monteiro", "734.129.850-40", ClienteRecord.STATUS_ATIVO, "(31) 98888-7766",
                        "Ação de revisão contratual bancária em andamento.",
                        new String[]{"Cível"},
                        new String[][]{{"PJe / Portal do Tribunal", "diego.monteiro", "Pje!Diego26", "Consulta pública"}}),
                new DemoRow("Eduarda Lima Cavalcanti", "285.941.630-19", ClienteRecord.STATUS_ATIVO, "(41) 99456-7890",
                        "Auxílio-doença com perícia agendada para próxima quinzena.",
                        new String[]{"Previdenciário", "Prioritário"},
                        new String[][]{{"Gov.br / Meu INSS", "", "Eduarda#Inss26", "Verificar laudo médico"}}),
                new DemoRow("Fernando Augusto Ribeiro", "618.304.920-02", ClienteRecord.STATUS_ARQUIVADO, "(19) 98111-2233",
                        "Processo encerrado com acordo homologado e quitado.",
                        new String[]{"Trabalhista"},
                        new String[][]{{"Gov.br / Meu INSS", "", "FerRib@2025", "Encerrado"}}),
                new DemoRow("Gabriela Souza Martins", "849.275.160-88", ClienteRecord.STATUS_PENDENTE, "(11) 99333-4455",
                        "Aguardando assinatura da procuração ad judicia.",
                        new String[]{"Cível", "Aguardando Docs"},
                        new String[][]{{"Gov.br / Meu INSS", "", "GabiM@2026", "Assinatura digital Gov.br"}}),
                new DemoRow("Henrique Oliveira Castro", "462.819.350-71", ClienteRecord.STATUS_ATIVO, "(51) 99777-8899",
                        "Planejamento previdenciário completo — simulação CNIS concluída.",
                        new String[]{"Previdenciário"},
                        new String[][]{{"Gov.br / Meu INSS", "", "HenriqueC#26", "CNIS baixado"},
                                {"e-CAC (Receita Federal)", "", "EcacHenr26!", ""}}),
                new DemoRow("Isabela Cristina Duarte", "915.482.730-66", ClienteRecord.STATUS_ATIVO, "(61) 98222-3344",
                        "BPC/LOAS — atualização de CadÚnico confirmada.",
                        new String[]{"Previdenciário"},
                        new String[][]{{"Gov.br / Meu INSS", "", "IsaDuarte@26", ""}}),
                new DemoRow("João Pedro Vasconcelos", "357.690.148-20", ClienteRecord.STATUS_PENDENTE, "(71) 99666-5544",
                        "Verificação de verbas rescisórias e seguro-desemprego.",
                        new String[]{"Trabalhista", "Aguardando Docs"},
                        new String[][]{{"Carteira de Trabalho Digital", "", "JpVasc#2026", ""}}),
                new DemoRow("Larissa Mendes Teixeira", "604.218.970-13", ClienteRecord.STATUS_ATIVO, "(85) 99555-6677",
                        "Inventário extrajudicial — certidões negativas em emissão.",
                        new String[]{"Cível", "Prioritário"},
                        new String[][]{{"Gov.br / Meu INSS", "", "LariMendes@26", ""},
                                {"e-CAC (Receita Federal)", "", "LariEcac#26", "CND Federal"}}),
                new DemoRow("Marcos Vinícius Barbosa", "198.753.460-90", ClienteRecord.STATUS_ARQUIVADO, "(11) 97111-9900",
                        "Benefício concedido e implantado sem pendências.",
                        new String[]{"Previdenciário"},
                        new String[][]{{"Gov.br / Meu INSS", "", "MarcosV@2025", ""}})
        );

        List<ClienteRecord> created = new ArrayList<>();
        for (DemoRow d : rows) {
            ClienteRecord rec = new ClienteRecord();
            rec.setNome(d.nome());
            rec.setCpfFormatado(d.cpf());
            rec.setStatus(d.status());
            rec.setCustomFieldValue(DEFAULT_OBSERVACOES_KEY, d.obs());
            rec.setCustomFieldValue(colTelefone.getChaveJson(), d.tel());

            List<TagCliente> recTags = new ArrayList<>();
            for (String tn : d.tags()) {
                TagCliente found = tagsByName.get(tn.toLowerCase());
                if (found != null) recTags.add(found);
            }
            rec.setTags(recTags);

            List<CredencialCliente> recCreds = new ArrayList<>();
            for (String[] c : d.creds()) {
                recCreds.add(new CredencialCliente(c[0], c[1], c[2], c[3]));
            }
            rec.setCredenciais(recCreds);
            created.add(criarNovoCliente(rec));
        }

        if (created.size() >= 3) {
            criarAviso(created.get(0).getId(), LocalDateTime.now().plusHours(2),
                    "Conferir andamento do requerimento no Meu INSS e retornar ligação para a cliente.");
            criarAviso(created.get(2).getId(), LocalDateTime.now().plusDays(1),
                    "Cobrar envio da CTPS digitalizada e comprovante de residência.");
            criarAviso(created.get(4).getId(), LocalDateTime.now().plusDays(3),
                    "Confirmar data e local da perícia médica com a cliente.");
        }

        return created.size();
    }
}
