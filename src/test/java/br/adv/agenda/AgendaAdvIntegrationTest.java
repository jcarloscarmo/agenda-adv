package br.adv.agenda;

import br.adv.agenda.db.DatabaseManager;
import br.adv.agenda.model.AvisoCliente;
import br.adv.agenda.model.ClienteRecord;
import br.adv.agenda.model.ColunaDinamica;
import br.adv.agenda.model.CredencialCliente;
import br.adv.agenda.model.TagCliente;
import br.adv.agenda.security.FieldEncryptionService;
import br.adv.agenda.security.JwtJweTokenService;
import br.adv.agenda.security.UnauthorizedSessionException;
import br.adv.agenda.security.VaultConfigService;
import br.adv.agenda.service.BackupService;
import br.adv.agenda.service.ClienteService;
import br.adv.agenda.service.ExcelService;
import br.adv.agenda.service.UpdateService;
import br.adv.agenda.util.AppDiagnostics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class AgendaAdvIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void testVaultEnvelopeEncryptionPasswordChangeAndRecoveryKey() {
        Path vaultMeta = tempDir.resolve("data").resolve("vault.meta.json");
        VaultConfigService vault = new VaultConfigService(vaultMeta);

        assertFalse(vault.isVaultInitialized());

        // 1. Inicializa cofre com Senha Mestra escolhida pelo usuário
        VaultConfigService.VaultInitResult init = vault.initializeNewVault("Escritório Exemplo", "SenhaForte@2026");
        assertTrue(vault.isVaultInitialized());
        assertEquals("Escritório Exemplo", vault.getOfficeName());
        assertNotNull(init.dekHex());
        assertEquals(64, init.dekHex().length());
        assertNotNull(init.recoveryKeyFormatted());

        // 2. Desbloqueia com a senha correta e rejeita senha errada
        assertEquals(init.dekHex(), vault.unlockWithPassword("SenhaForte@2026"));
        assertThrows(UnauthorizedSessionException.class, () -> vault.unlockWithPassword("SenhaErrada"));

        // 3. Troca a senha mestra mantendo exatamente a mesma DEK (instantâneo)
        vault.changeMasterPassword("SenhaForte@2026", "NovaSenha#2026");
        assertThrows(UnauthorizedSessionException.class, () -> vault.unlockWithPassword("SenhaForte@2026"));
        assertEquals(init.dekHex(), vault.unlockWithPassword("NovaSenha#2026"));

        // 4. Redefinição via Chave de Recuperação recupera a mesma DEK
        String recoveredDek = vault.resetPasswordWithRecoveryKey(init.recoveryKeyFormatted(), "Recuperada!2026");
        assertEquals(init.dekHex(), recoveredDek);
        assertEquals(init.dekHex(), vault.unlockWithPassword("Recuperada!2026"));

        // 5. Rotação da Chave de Recuperação invalida a antiga
        String newRecovery = vault.regenerateRecoveryKey("Recuperada!2026");
        assertNotEquals(init.recoveryKeyFormatted(), newRecovery);
        assertThrows(UnauthorizedSessionException.class, () -> vault.unlockWithRecoveryKey(init.recoveryKeyFormatted()));
        assertEquals(init.dekHex(), vault.unlockWithRecoveryKey(newRecovery));
    }

    @Test
    void testEndToEndEncryptedDatabaseTagsCredentialsImportAndExport() throws Exception {
        Path vaultMeta = tempDir.resolve("data").resolve("vault.meta.json");
        Path dbFile = tempDir.resolve("data").resolve("agenda_adv.db");
        Path bkpDir = tempDir.resolve("backups");

        VaultConfigService vault = new VaultConfigService(vaultMeta);
        VaultConfigService.VaultInitResult init = vault.initializeNewVault("Advocacia Teste", "Mestra@2026");
        String dekHex = init.dekHex();

        FieldEncryptionService crypto = new FieldEncryptionService(dekHex);
        JwtJweTokenService tokenService = new JwtJweTokenService(dekHex);
        DatabaseManager dbManager = new DatabaseManager(dbFile, dekHex);
        ExcelService excelService = new ExcelService();
        ClienteService clienteService = new ClienteService(dbManager, crypto, tokenService);
        BackupService backupService = new BackupService(dbManager, bkpDir);

        // 0. Tentar abrir o arquivo SQLite diretamente sem a DEK DEVE falhar
        assertThrows(SQLException.class, () -> {
            try (Connection unauthConn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
                 Statement st = unauthConn.createStatement()) {
                st.executeQuery("SELECT count(*) FROM clientes;");
            }
        });

        // 1. Sem sessão ativa, qualquer chamada falha com [ERR-AUTH-MISSING-06]
        UnauthorizedSessionException unauthEx = assertThrows(UnauthorizedSessionException.class, clienteService::listarTodos);
        assertTrue(unauthEx.getMessage().contains("[ERR-AUTH-MISSING-06]"));

        // 2. Autentica sessão sem tempo limite por padrão (0 min)
        assertEquals(0, tokenService.getSessionTtlMinutes());
        tokenService.issueSessionTokenForAuthenticatedVault();
        assertTrue(tokenService.isSessionActive());
        assertEquals("Sem expiração (até fechar o programa)", tokenService.getFormattedExpiration());

        // 3. Verifica coluna padrão "Observações" e tags iniciais sem carga de Excel legado
        assertTrue(clienteService.listarTodos().isEmpty(), "Base nova deve iniciar vazia até o usuário cadastrar, carregar demo ou importar");
        List<ColunaDinamica> cols = clienteService.listarColunasDinamicas();
        assertTrue(cols.stream().anyMatch(c -> ClienteService.DEFAULT_OBSERVACOES_KEY.equals(c.getChaveJson())));
        List<TagCliente> defaultTags = clienteService.listarTags();
        assertFalse(defaultTags.isEmpty());

        // 4. Carrega Dados Demo (12 clientes fictícios + múltiplas credenciais + alertas)
        int demoCount = clienteService.carregarDadosDemonstracao();
        assertEquals(12, demoCount);
        List<ClienteRecord> todos = clienteService.listarTodos();
        assertEquals(12, todos.size());
        assertTrue(todos.get(0).getCredenciais().size() >= 2, "Primeiro cliente demo deve possuir múltiplas credenciais");
        assertFalse(todos.get(0).getTags().isEmpty());

        // 5. Testa edição de cliente com Status, Tags e nova Credencial + Auditoria
        ClienteRecord cli = todos.get(0);
        ClienteRecord anterior = new ClienteRecord();
        anterior.setNome(cli.getNome());
        anterior.setCpfFormatado(cli.getCpfFormatado());
        anterior.setStatus(cli.getStatus());
        anterior.setTags(cli.getTags());
        anterior.setCredenciais(cli.getCredenciais());

        cli.setStatus(ClienteRecord.STATUS_PENDENTE);
        cli.getCredenciais().add(new CredencialCliente("PJe / Tribunal", "ana.pje", "PjeTest@26", "Token local"));
        clienteService.atualizarCliente(anterior, cli);

        ClienteRecord recarregado = clienteService.listarTodos().get(0);
        assertEquals(ClienteRecord.STATUS_PENDENTE, recarregado.getStatus());
        assertEquals(3, recarregado.getCredenciais().size());
        assertFalse(clienteService.listarHistoricoEdicoes(recarregado.getId()).isEmpty());

        // 6. Testa criação e encerramento de Aviso Agendado
        AvisoCliente aviso = clienteService.criarAviso(recarregado.getId(), LocalDateTime.now().minusMinutes(1), "Conferir protocolo");
        clienteService.encerrarAviso(aviso.getId(), "Protocolo conferido e cliente avisado");
        List<AvisoCliente> histAvisos = clienteService.listarAvisosPorCliente(recarregado.getId());
        assertTrue(histAvisos.stream().anyMatch(a -> a.getId() == aviso.getId() && a.isEncerrado()));

        // 7. Testa Importador Genérico CSV com mapeamento de colunas e criação automática de coluna personalizada
        Path csvFile = tempDir.resolve("clientes_import.csv");
        Files.writeString(csvFile,
                "Nome Completo;CPF;Senha Gov.br;Área;Cidade\n"
                        + "Lucas Pereira Silva;162.801.968-95;Lucas@2026;Tributário, VIP;Curitiba\n"
                        + "Mariana Costa Rocha;529.982.247-25;Mari#2026;Cível;Florianópolis\n",
                StandardCharsets.UTF_8);

        ExcelService.SpreadsheetPreview preview = excelService.inspectSpreadsheet(csvFile.toFile());
        assertEquals(5, preview.headers().size());
        assertEquals(2, preview.totalDataRows());

        List<ExcelService.ColumnTarget> mappings = excelService.autoSuggestMappings(preview.headers());
        assertEquals(ExcelService.ColumnTarget.NOME, mappings.get(0));
        assertEquals(ExcelService.ColumnTarget.CPF, mappings.get(1));
        assertEquals(ExcelService.ColumnTarget.SENHA_GOV, mappings.get(2));
        assertEquals(ExcelService.ColumnTarget.TAGS, mappings.get(3));
        assertEquals(ExcelService.ColumnTarget.NOVA_COLUNA, mappings.get(4));

        ExcelService.ImportResult importRes = excelService.parseMappedSpreadsheet(csvFile.toFile(), mappings, clienteService);
        assertEquals(2, importRes.clientes().size());
        assertEquals(1, importRes.createdCustomColumns().size());
        assertEquals("Cidade", importRes.createdCustomColumns().get(0));

        int importedCount = clienteService.importarClientesEmLote(importRes.clientes());
        assertEquals(2, importedCount);
        assertEquals(14, clienteService.listarTodos().size());

        // 8. Testa Exportação para Excel (.xlsx) e Backup Criptografado (incluindo vault.meta.json)
        File exportedExcel = tempDir.resolve("export_v2.xlsx").toFile();
        excelService.exportToExcel(clienteService.listarTodos(), clienteService.listarColunasDinamicas(), exportedExcel);
        assertTrue(exportedExcel.exists());
        assertTrue(exportedExcel.length() > 0);

        Path bkpFile = backupService.createEncryptedBackup("fechamento");
        assertNotNull(bkpFile);
        assertTrue(Files.exists(bkpFile));
        assertTrue(Files.exists(bkpDir.resolve("vault.meta.json")));

        // 9. Testa comparador de versões e AppDiagnostics
        assertTrue(UpdateService.isNewerVersion("1.0.1", "2.0.0"));
        assertFalse(UpdateService.isNewerVersion("2.0.0", "2.0.0"));

        Exception rootCause = new SQLException("SQLITE_BUSY: database file is locked");
        IllegalStateException wrapped = AppDiagnostics.illegalState("ERR-CLI-UPDATE-06", "Erro ao atualizar cliente", rootCause);
        assertTrue(wrapped.getMessage().contains("[ERR-CLI-UPDATE-06]"));
    }

    @Test
    void testSessionStaysLoggedInUntilProgramClosedOrRevoked() {
        JwtJweTokenService tokenService = new JwtJweTokenService("test-dek-value-256bit");

        assertEquals(0, tokenService.getSessionTtlMinutes());
        assertFalse(tokenService.isSessionActive());

        tokenService.issueSessionTokenForAuthenticatedVault();
        assertTrue(tokenService.isSessionActive());
        assertEquals("Sem expiração (até fechar o programa)", tokenService.getFormattedExpiration());

        var claims = tokenService.validateRequestToken(JwtJweTokenService.SCOPE_READ);
        assertEquals(0L, ((Number) claims.get("exp")).longValue());
        assertTrue(tokenService.isSessionActive());

        tokenService.setSessionTtlMinutes(0);
        assertEquals(0, tokenService.getSessionTtlMinutes());
        assertDoesNotThrow(() -> tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE));

        tokenService.revokeSession();
        assertFalse(tokenService.isSessionActive());
        UnauthorizedSessionException ex = assertThrows(
                UnauthorizedSessionException.class,
                () -> tokenService.validateRequestToken(JwtJweTokenService.SCOPE_READ)
        );
        assertTrue(ex.getMessage().contains("[ERR-AUTH-MISSING-06]"));
    }
}
