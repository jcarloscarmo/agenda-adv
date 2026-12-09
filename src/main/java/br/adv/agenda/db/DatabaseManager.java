package br.adv.agenda.db;

import br.adv.agenda.Launcher;
import br.adv.agenda.util.AppDiagnostics;
import org.sqlite.SQLiteConfig;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Properties;

/**
 * Gerenciador de Conexão, Criptografia SQLCipher (via DEK do VaultConfigService)
 * e Schema v3 do Banco de Dados Local SQLite (AgendaAdv Open Source v2.0).
 */
public class DatabaseManager {

    public static final int CURRENT_SCHEMA_VERSION = 3;
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    private final Path dbPath;
    private final String dbMasterPassword;
    private final String jdbcUrl;
    private final Properties connectionProps;

    public record DbInspection(
            Path path,
            boolean validEncryptedDb,
            int totalClientes,
            int credenciaisCount,
            int tagsCount,
            int avisosCount,
            int histEdicoesCount,
            int extraColsCount,
            long fileLastModifiedMs
    ) {}

    public DatabaseManager(String vaultDekHex) {
        this(resolveDefaultDbPath(), vaultDekHex);
    }

    public DatabaseManager(Path dbPath, String vaultDekHex) {
        try {
            this.dbPath = dbPath.toAbsolutePath();
            this.dbMasterPassword = vaultDekHex;
            if (this.dbPath.getParent() != null) {
                Files.createDirectories(this.dbPath.getParent());
            }
            this.jdbcUrl = "jdbc:sqlite:" + this.dbPath.toString();
            this.connectionProps = buildSqlCipherProps(vaultDekHex);

            initializeSchema();
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-DB-INIT-01",
                    "Falha ao inicializar banco de dados SQLite criptografado em '" + dbPath + "'", e);
        }
    }

    private static Properties buildSqlCipherProps(String masterPassword) {
        SQLiteConfig config = new SQLiteConfig();
        config.setPragma(SQLiteConfig.Pragma.KEY, masterPassword);
        config.enforceForeignKeys(true);
        config.setBusyTimeout(5000);
        return config.toProperties();
    }

    public static Path resolveDefaultDbPath() {
        String explicitProp = System.getProperty("agenda.db.path");
        if (explicitProp != null && !explicitProp.isBlank()) {
            return Paths.get(explicitProp.trim()).toAbsolutePath();
        }
        String explicitEnv = System.getenv("AGENDA_ADV_DB_PATH");
        if (explicitEnv != null && !explicitEnv.isBlank()) {
            return Paths.get(explicitEnv.trim()).toAbsolutePath();
        }
        Path writableRoot = Launcher.resolveWritableAppDataDirectory();
        return writableRoot.resolve("data").resolve("agenda_adv.db").toAbsolutePath();
    }

    public static Path getDetectedExternalOriginDbPath() {
        return null;
    }

    public static DbInspection inspectDatabase(Path candidatePath, String vaultDekHex) {
        if (candidatePath == null || !Files.exists(candidatePath) || !Files.isRegularFile(candidatePath)) {
            return new DbInspection(candidatePath, false, 0, 0, 0, 0, 0, 0, 0L);
        }
        long lastMod;
        try {
            lastMod = Files.getLastModifiedTime(candidatePath).toMillis();
            if (Files.size(candidatePath) < 1024) {
                return new DbInspection(candidatePath, false, 0, 0, 0, 0, 0, 0, lastMod);
            }
        } catch (Exception e) {
            return new DbInspection(candidatePath, false, 0, 0, 0, 0, 0, 0, 0L);
        }

        String url = "jdbc:sqlite:" + candidatePath.toAbsolutePath();
        Properties props = buildSqlCipherProps(vaultDekHex);

        try (Connection conn = DriverManager.getConnection(url, props);
             Statement stmt = conn.createStatement()) {
            int totalClientes = queryInt(stmt, "SELECT COUNT(*) FROM clientes;");
            if (totalClientes < 0) {
                return new DbInspection(candidatePath, false, 0, 0, 0, 0, 0, 0, lastMod);
            }
            int creds = Math.max(0, queryInt(stmt, "SELECT COUNT(*) FROM cliente_credenciais;"));
            int tags = Math.max(0, queryInt(stmt, "SELECT COUNT(*) FROM tags;"));
            int avisos = Math.max(0, queryInt(stmt, "SELECT COUNT(*) FROM avisos_clientes;"));
            int histEd = Math.max(0, queryInt(stmt, "SELECT COUNT(*) FROM historico_edicoes;"));
            int extraCols = Math.max(0, queryInt(stmt,
                    "SELECT COUNT(*) FROM colunas_dinamicas WHERE chave_json != 'col_observacoes';"));

            return new DbInspection(
                    candidatePath.toAbsolutePath(),
                    true,
                    totalClientes,
                    creds,
                    tags,
                    avisos,
                    histEd,
                    extraCols,
                    lastMod
            );
        } catch (Exception e) {
            return new DbInspection(candidatePath, false, 0, 0, 0, 0, 0, 0, lastMod);
        }
    }

    private static int queryInt(Statement stmt, String sql) {
        try (ResultSet rs = stmt.executeQuery(sql)) {
            if (rs.next()) {
                return rs.getInt(1);
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    public static void checkpointDatabaseFile(Path dbFile, String vaultDekHex) {
        if (dbFile == null || !Files.exists(dbFile)) {
            return;
        }
        String url = "jdbc:sqlite:" + dbFile.toAbsolutePath();
        Properties props = buildSqlCipherProps(vaultDekHex);
        try (Connection conn = DriverManager.getConnection(url, props);
             Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA wal_checkpoint(TRUNCATE);");
        } catch (Exception e) {
            AppDiagnostics.logWarning("ERR-DB-CHECKPOINT-04",
                    "Aviso ao executar PRAGMA wal_checkpoint no arquivo '" + dbFile + "'", e);
        }
    }

    public synchronized DbInspection importExternalDatabase(Path sourceDbFile, Path backupDir) {
        if (sourceDbFile == null || !Files.exists(sourceDbFile)) {
            throw AppDiagnostics.illegalArg("ERR-DB-IMPORT-NOTFOUND-05",
                    "Arquivo de banco de dados selecionado não foi encontrado em '" + sourceDbFile + "'", null);
        }
        DbInspection inspection = inspectDatabase(sourceDbFile, this.dbMasterPassword);
        if (!inspection.validEncryptedDb()) {
            throw AppDiagnostics.illegalArg("ERR-DB-IMPORT-INVALID-06",
                    "O arquivo selecionado ('" + sourceDbFile.getFileName()
                            + "') não é um banco criptografado SQLCipher compatível com este cofre.", null);
        }

        try {
            if (backupDir != null) {
                Files.createDirectories(backupDir);
                if (Files.exists(this.dbPath)) {
                    checkpointDatabaseFile(this.dbPath, this.dbMasterPassword);
                    String ts = LocalDateTime.now().format(TS_FMT);
                    Files.copy(this.dbPath, backupDir.resolve("agenda_adv_pre_importacao_" + ts + ".db"),
                            StandardCopyOption.REPLACE_EXISTING);
                }
            }
            checkpointDatabaseFile(sourceDbFile, this.dbMasterPassword);
            if (!sourceDbFile.toAbsolutePath().normalize().equals(this.dbPath.normalize())) {
                Files.copy(sourceDbFile, this.dbPath, StandardCopyOption.REPLACE_EXISTING);
            }
            initializeSchema();
            return inspectDatabase(this.dbPath, this.dbMasterPassword);
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-DB-IMPORT-COPY-07",
                    "Falha ao restaurar banco de dados de '" + sourceDbFile + "' para '" + this.dbPath + "'", e);
        }
    }

    public DbInspection inspectCurrentDatabase() {
        return inspectDatabase(this.dbPath, this.dbMasterPassword);
    }

    public Path getDbPath() {
        return dbPath;
    }

    public File getDbFile() {
        return dbPath.toFile();
    }

    public String getDbMasterPassword() {
        return dbMasterPassword;
    }

    public Connection getConnection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, connectionProps);
    }

    private void initializeSchema() throws SQLException {
        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS clientes (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    nome_enc TEXT NOT NULL,
                    cpf_formatado_enc TEXT NOT NULL,
                    cpf_hmac_index TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'ATIVO',
                    ultima_visita TEXT,
                    custom_fields_enc TEXT,
                    record_signature_hmac TEXT NOT NULL,
                    criado_em TEXT NOT NULL,
                    editado_em TEXT
                );
            """);

            stmt.execute("CREATE INDEX IF NOT EXISTS idx_clientes_cpf_hmac ON clientes(cpf_hmac_index);");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_clientes_status ON clientes(status);");

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS cliente_credenciais (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    cliente_id INTEGER NOT NULL,
                    servico_enc TEXT NOT NULL,
                    usuario_login_enc TEXT,
                    senha_enc TEXT NOT NULL,
                    observacao_enc TEXT,
                    ordem INTEGER NOT NULL DEFAULT 1,
                    criado_em TEXT NOT NULL,
                    atualizado_em TEXT,
                    FOREIGN KEY (cliente_id) REFERENCES clientes(id) ON DELETE CASCADE
                );
            """);
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_credenciais_cliente ON cliente_credenciais(cliente_id, ordem);");

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS tags (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    nome TEXT NOT NULL UNIQUE,
                    cor_hex TEXT NOT NULL DEFAULT '#2563eb'
                );
            """);

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS cliente_tags (
                    cliente_id INTEGER NOT NULL,
                    tag_id INTEGER NOT NULL,
                    PRIMARY KEY (cliente_id, tag_id),
                    FOREIGN KEY (cliente_id) REFERENCES clientes(id) ON DELETE CASCADE,
                    FOREIGN KEY (tag_id) REFERENCES tags(id) ON DELETE CASCADE
                );
            """);
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_cliente_tags_tag ON cliente_tags(tag_id);");

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS colunas_dinamicas (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    chave_json TEXT NOT NULL UNIQUE,
                    titulo_exibicao TEXT NOT NULL,
                    tipo_dado TEXT NOT NULL DEFAULT 'TEXTO',
                    opcoes_lista_json TEXT,
                    ordem_exibicao INTEGER NOT NULL DEFAULT 1,
                    visivel INTEGER NOT NULL DEFAULT 1,
                    filtravel INTEGER NOT NULL DEFAULT 1,
                    imprimivel INTEGER NOT NULL DEFAULT 1
                );
            """);

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS historico_edicoes (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    cliente_id INTEGER NOT NULL,
                    campo_alterado TEXT NOT NULL,
                    valor_anterior_enc TEXT,
                    valor_novo_enc TEXT,
                    token_jti TEXT NOT NULL,
                    data_hora TEXT NOT NULL,
                    FOREIGN KEY (cliente_id) REFERENCES clientes(id) ON DELETE CASCADE
                );
            """);

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS historico_visitas (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    cliente_id INTEGER NOT NULL,
                    tipo_evento TEXT NOT NULL,
                    token_jti TEXT NOT NULL,
                    data_hora TEXT NOT NULL,
                    FOREIGN KEY (cliente_id) REFERENCES clientes(id) ON DELETE CASCADE
                );
            """);

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS configuracoes_sistema (
                    chave TEXT PRIMARY KEY,
                    valor_enc TEXT NOT NULL
                );
            """);

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS avisos_clientes (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    cliente_id INTEGER NOT NULL,
                    data_hora_agendada TEXT NOT NULL,
                    observacao_aviso_enc TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'PENDENTE',
                    observacao_encerramento_enc TEXT,
                    criado_em TEXT NOT NULL,
                    encerrado_em TEXT,
                    FOREIGN KEY (cliente_id) REFERENCES clientes(id) ON DELETE CASCADE
                );
            """);

            stmt.execute("CREATE INDEX IF NOT EXISTS idx_avisos_status_data ON avisos_clientes(status, data_hora_agendada);");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_avisos_cliente ON avisos_clientes(cliente_id);");
            stmt.execute("PRAGMA user_version = " + CURRENT_SCHEMA_VERSION + ";");
        } catch (SQLException e) {
            String msg = AppDiagnostics.formatError("ERR-DB-SCHEMA-08",
                    "Falha ao criar/validar estrutura de tabelas SQLite (DDL) em '" + this.dbPath + "'", e);
            AppDiagnostics.logError("ERR-DB-SCHEMA-08", msg, e);
            throw new SQLException(msg, e.getSQLState(), e.getErrorCode(), e);
        }
    }
}
