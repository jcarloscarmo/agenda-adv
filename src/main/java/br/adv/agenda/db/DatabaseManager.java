package br.adv.agenda.db;

import br.adv.agenda.security.AppSecretsConfig;
import org.sqlite.SQLiteConfig;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

/**
 * Gerenciador de Conexão, Criptografia SQLCipher e Migração Automática de Schema (PRAGMA user_version)
 * do Banco de Dados Local SQLite.
 */
public class DatabaseManager {

    public static final int CURRENT_SCHEMA_VERSION = 2;

    private final Path dbPath;
    private final String jdbcUrl;
    private final Properties connectionProps;

    public DatabaseManager() {
        this(Paths.get("data", "agenda_adv.db"), AppSecretsConfig.getDbMasterPassword());
    }

    public DatabaseManager(Path dbPath) {
        this(dbPath, AppSecretsConfig.getDbMasterPassword());
    }

    public DatabaseManager(Path dbPath, String dbMasterPassword) {
        try {
            this.dbPath = dbPath.toAbsolutePath();
            if (this.dbPath.getParent() != null) {
                Files.createDirectories(this.dbPath.getParent());
            }
            this.jdbcUrl = "jdbc:sqlite:" + this.dbPath.toString();

            SQLiteConfig config = new SQLiteConfig();
            config.setPragma(SQLiteConfig.Pragma.KEY, dbMasterPassword);
            config.enforceForeignKeys(true);
            config.setBusyTimeout(5000);
            this.connectionProps = config.toProperties();

            initializeSchema();
        } catch (Exception e) {
            throw new IllegalStateException("Falha ao inicializar banco de dados SQLite criptografado em: " + dbPath, e);
        }
    }

    public Path getDbPath() {
        return dbPath;
    }

    public File getDbFile() {
        return dbPath.toFile();
    }

    /**
     * Abre uma conexão SQLite autenticada com a chave criptográfica configurada.
     */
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
                    senha_gov_enc TEXT NOT NULL,
                    pagina_agenda TEXT NOT NULL,
                    mes_agenda TEXT NOT NULL,
                    ordem_pagina INTEGER NOT NULL DEFAULT 0,
                    status_carimbo TEXT NOT NULL DEFAULT 'LARANJA',
                    ultima_visita TEXT,
                    nome_original_enc TEXT NOT NULL,
                    cpf_original_enc TEXT NOT NULL,
                    senha_gov_original_enc TEXT NOT NULL,
                    custom_fields_enc TEXT,
                    record_signature_hmac TEXT NOT NULL,
                    criado_em TEXT NOT NULL,
                    editado_em TEXT
                );
            """);

            stmt.execute("CREATE INDEX IF NOT EXISTS idx_clientes_cpf_hmac ON clientes(cpf_hmac_index);");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_clientes_pagina ON clientes(pagina_agenda, ordem_pagina);");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_clientes_carimbo ON clientes(status_carimbo);");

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
        }
    }
}
