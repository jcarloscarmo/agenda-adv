package br.adv.agenda;

import br.adv.agenda.db.DatabaseManager;
import br.adv.agenda.model.AvisoCliente;
import br.adv.agenda.model.ClienteRecord;
import br.adv.agenda.model.ColunaDinamica;
import br.adv.agenda.security.AppSecretsConfig;
import br.adv.agenda.security.FieldEncryptionService;
import br.adv.agenda.security.JwtJweTokenService;
import br.adv.agenda.security.UnauthorizedSessionException;
import br.adv.agenda.service.BackupService;
import br.adv.agenda.service.ClienteService;
import br.adv.agenda.service.ExcelService;
import br.adv.agenda.service.UpdateService;
import br.adv.agenda.util.AppDiagnostics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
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
    void testEndToEndEncryptedDatabaseTokenAndFeatures() throws Exception {
        Path dbFile = tempDir.resolve("test_agenda.db");
        Path bkpDir = tempDir.resolve("backups");

        FieldEncryptionService crypto = new FieldEncryptionService();
        JwtJweTokenService tokenService = new JwtJweTokenService();
        DatabaseManager dbManager = new DatabaseManager(dbFile);
        ExcelService excelService = new ExcelService();
        ClienteService clienteService = new ClienteService(dbManager, crypto, tokenService, excelService);
        BackupService backupService = new BackupService(dbManager, bkpDir);

        // 0. Tentar abrir o arquivo SQLite diretamente sem a chave mestra DEVE falhar com SQLITE_NOTADB
        assertThrows(SQLException.class, () -> {
            try (Connection unauthConn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
                 Statement st = unauthConn.createStatement()) {
                st.executeQuery("SELECT count(*) FROM clientes;");
            }
        });

        // 1. Sem token ativo, qualquer chamada deve falhar no Interceptor com código denominado [ERR-AUTH-MISSING-06]
        UnauthorizedSessionException unauthEx = assertThrows(UnauthorizedSessionException.class, clienteService::listarTodos);
        assertTrue(unauthEx.getMessage().contains("[ERR-AUTH-MISSING-06]"),
                "A mensagem de exceção deve conter o código denominado [ERR-AUTH-MISSING-06]");

        // 2. Senha correta configurada emite Token Criptografado JWE/JWT sem expiração por inatividade
        assertEquals(0, tokenService.getSessionTtlMinutes(),
                "O limite de tempo de uso/inatividade deve vir desativado (0) por padrão");
        String bearer = tokenService.authenticateAndIssueToken(AppSecretsConfig.getAccessPassword());
        assertNotNull(bearer);
        assertTrue(tokenService.isSessionActive());
        assertTrue(tokenService.getFormattedExpiration().contains("Sem expiração"));

        // 3. Verifica se a coluna padrão "Observações" (Texto) foi criada automaticamente
        List<ColunaDinamica> cols = clienteService.listarColunasDinamicas();
        assertTrue(cols.stream().anyMatch(c -> "Observações".equalsIgnoreCase(c.getTituloExibicao())
                        && ColunaDinamica.TIPO_TEXTO.equals(c.getTipoDado())),
                "A coluna padrão 'Observações' deve existir automaticamente");

        // 4. Se não houver planilha seed no ambiente de CI, cadastra um cliente de teste
        List<ClienteRecord> todos = clienteService.listarTodos();
        if (todos.isEmpty()) {
            ClienteRecord seedTest = new ClienteRecord();
            seedTest.setNome("CLIENTE TESTE AUTOMATIZADO");
            seedTest.setCpfFormatado("162.801.968-95");
            seedTest.setSenhaGov("Teste@2026");
            seedTest.setPaginaAgenda("");
            clienteService.criarNovoCliente(seedTest);
            todos = clienteService.listarTodos();
        }
        assertFalse(todos.isEmpty());

        // 5. Registrar Última Visita
        ClienteRecord primeiro = todos.get(0);
        clienteService.registrarVisita(primeiro, "CONSULTA_TESTE");
        ClienteRecord primeiroRecarregado = clienteService.listarTodos().get(0);
        assertNotNull(primeiroRecarregado.getUltimaVisita());

        // 6. Testa criação de Aviso Agendado (Sino) e encerramento com observação no histórico do cliente
        LocalDateTime triggerTime = LocalDateTime.now().minusMinutes(1);
        AvisoCliente aviso = clienteService.criarAviso(primeiroRecarregado.getId(), triggerTime, "Verificar protocolo INSS no Gov.br");
        assertTrue(aviso.getId() > 0);
        assertTrue(aviso.isPendente());

        clienteService.encerrarAviso(aviso.getId(), "Protocolo verificado e cliente avisado por telefone");
        List<AvisoCliente> historicoAvisos = clienteService.listarAvisosPorCliente(primeiroRecarregado.getId());
        assertEquals(1, historicoAvisos.size());
        assertTrue(historicoAvisos.get(0).isEncerrado());
        assertEquals("Protocolo verificado e cliente avisado por telefone", historicoAvisos.get(0).getObservacaoEncerramento());

        // 7. Testa edição do cliente e mudança para carimbo AZUL
        primeiroRecarregado.setCustomFieldValue(ClienteService.DEFAULT_OBSERVACOES_KEY, "Cliente prioritário");
        clienteService.atualizarCliente(primeiro, primeiroRecarregado);
        ClienteRecord aposEdicao = clienteService.listarTodos().get(0);
        assertEquals(ClienteRecord.STATUS_AZUL, aposEdicao.getStatusCarimbo());
        assertEquals("Cliente prioritário", aposEdicao.getCustomFieldValue(ClienteService.DEFAULT_OBSERVACOES_KEY));

        // 8. Testa Exportação para Excel (.xlsx), Backup Criptografado e Comparador de Versões do UpdateService
        File exportedExcel = tempDir.resolve("export_test.xlsx").toFile();
        excelService.exportToExcel(clienteService.listarTodos(), clienteService.listarColunasDinamicas(), exportedExcel);
        assertTrue(exportedExcel.exists());

        Path bkpFile = backupService.createEncryptedBackup("fechamento");
        assertNotNull(bkpFile);
        assertTrue(Files.exists(bkpFile));

        assertTrue(UpdateService.isNewerVersion("1.0.0", "1.0.1"));
        assertTrue(UpdateService.isNewerVersion("1.0.0", "v1.1.0"));
        assertFalse(UpdateService.isNewerVersion("1.0.0", "1.0.0"));

        // 9. Testa inspeção inteligente de score de atividade do banco e importação/preservação de banco existente
        DatabaseManager.DbInspection editedInspection = DatabaseManager.inspectDatabase(dbFile, AppSecretsConfig.getDbMasterPassword());
        assertTrue(editedInspection.validEncryptedDb());
        assertTrue(editedInspection.blueCount() >= 1);
        assertTrue(editedInspection.avisosCount() >= 1);
        assertTrue(editedInspection.activityScore() > 0);

        Path freshSeedDb = tempDir.resolve("fresh_seed.db");
        DatabaseManager freshManager = new DatabaseManager(freshSeedDb);
        new ClienteService(freshManager, crypto, tokenService, excelService);
        DatabaseManager.DbInspection freshInspection = DatabaseManager.inspectDatabase(freshSeedDb, AppSecretsConfig.getDbMasterPassword());
        assertTrue(freshInspection.validEncryptedDb());
        assertEquals(0L, freshInspection.activityScore());
        assertTrue(editedInspection.activityScore() > freshInspection.activityScore(),
                "O banco com edições do cliente deve sempre ter score maior que o banco seed recém-criado");

        DatabaseManager.DbInspection imported = freshManager.importExternalDatabase(dbFile, bkpDir);
        assertTrue(imported.validEncryptedDb());
        assertEquals(editedInspection.blueCount(), imported.blueCount());

        // 10. Testa formatação de erro denominado com causa raiz no AppDiagnostics
        Exception rootCause = new SQLException("SQLITE_BUSY: database file is locked");
        IllegalStateException wrapped = AppDiagnostics.illegalState(
                "ERR-CLI-UPDATE-06", "Erro ao atualizar dados do cliente ID #1", rootCause);
        assertTrue(wrapped.getMessage().contains("[ERR-CLI-UPDATE-06]"));
        assertTrue(wrapped.getMessage().contains("SQLITE_BUSY: database file is locked"));
    }

    @Test
    void testSessionStaysLoggedInUntilProgramClosedOrRevoked() {
        JwtJweTokenService tokenService = new JwtJweTokenService();

        assertEquals(0, tokenService.getSessionTtlMinutes());
        assertFalse(tokenService.isSessionActive());

        tokenService.authenticateAndIssueToken(AppSecretsConfig.getAccessPassword());
        assertTrue(tokenService.isSessionActive());
        assertEquals("Sem expiração (até fechar o programa)", tokenService.getFormattedExpiration());

        // Mesmo após múltiplas validações de escopo, a sessão permanece ativa sem expiração
        var claims = tokenService.validateRequestToken(JwtJweTokenService.SCOPE_READ);
        assertEquals(0L, ((Number) claims.get("exp")).longValue());
        assertTrue(tokenService.isSessionActive());

        // Garantir que chamar setSessionTtlMinutes(0) mantém desativado (0)
        tokenService.setSessionTtlMinutes(0);
        assertEquals(0, tokenService.getSessionTtlMinutes());
        assertDoesNotThrow(() -> tokenService.validateRequestToken(JwtJweTokenService.SCOPE_WRITE));

        // Ao fechar o programa (revokeSession), a sessão é encerrada
        tokenService.revokeSession();
        assertFalse(tokenService.isSessionActive());
        UnauthorizedSessionException ex = assertThrows(
                UnauthorizedSessionException.class,
                () -> tokenService.validateRequestToken(JwtJweTokenService.SCOPE_READ)
        );
        assertTrue(ex.getMessage().contains("[ERR-AUTH-MISSING-06]"));
    }
}
