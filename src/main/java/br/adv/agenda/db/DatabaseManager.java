package br.adv.agenda.db;

import br.adv.agenda.Launcher;
import br.adv.agenda.security.AppSecretsConfig;
import br.adv.agenda.util.AppDiagnostics;
import org.sqlite.SQLiteConfig;

import java.io.File;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Gerenciador de Conexão, Criptografia SQLCipher, Descoberta/Preservação Inteligente do Banco Existente
 * e Migração Automática de Schema (PRAGMA user_version) do Banco de Dados Local SQLite.
 */
public class DatabaseManager {

    public static final int CURRENT_SCHEMA_VERSION = 2;
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    private static volatile Path detectedExternalOriginDbPath;
    private static volatile String lastMigrationSummary;

    private final Path dbPath;
    private final String dbMasterPassword;
    private final String jdbcUrl;
    private final Properties connectionProps;

    public record DbInspection(
            Path path,
            boolean validEncryptedDb,
            int totalClientes,
            int blueCount,
            int visitCount,
            int histEdicoesCount,
            int histVisitasCount,
            int avisosCount,
            int extraColsCount,
            int configsCount,
            String latestActivityIso,
            long fileLastModifiedMs
    ) {
        public long activityScore() {
            if (!validEncryptedDb || totalClientes <= 0) {
                return -1L;
            }
            long diffFromSeed = (totalClientes != 537) ? Math.abs(totalClientes - 537) * 1000L : 0L;
            return (blueCount * 1000L)
                    + (histEdicoesCount * 500L)
                    + (avisosCount * 500L)
                    + (extraColsCount * 500L)
                    + (visitCount * 100L)
                    + (histVisitasCount * 50L)
                    + (configsCount * 20L)
                    + diffFromSeed;
        }

        public boolean hasUserEditsOrActivity() {
            return activityScore() > 0;
        }
    }

    public DatabaseManager() {
        this(resolveDefaultDbPath(), AppSecretsConfig.getDbMasterPassword());
    }

    public DatabaseManager(Path dbPath) {
        this(dbPath, AppSecretsConfig.getDbMasterPassword());
    }

    public DatabaseManager(Path dbPath, String dbMasterPassword) {
        try {
            this.dbPath = dbPath.toAbsolutePath();
            this.dbMasterPassword = dbMasterPassword;
            if (this.dbPath.getParent() != null) {
                Files.createDirectories(this.dbPath.getParent());
            }
            this.jdbcUrl = "jdbc:sqlite:" + this.dbPath.toString();
            this.connectionProps = buildSqlCipherProps(dbMasterPassword);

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

    public static Path getDetectedExternalOriginDbPath() {
        return detectedExternalOriginDbPath;
    }

    public static String getLastMigrationSummary() {
        return lastMigrationSummary;
    }

    /**
     * Localiza e preserva automaticamente o banco de dados agenda_adv.db em uso pelo cliente.
     *
     * Quando o instalador MSI é executado no computador do cliente (instalando ex: em %LOCALAPPDATA%\AgendaAdv),
     * ou quando existirem múltiplos arquivos agenda_adv.db (ex: na pasta antiga na Área de Trabalho/Downloads vs subpasta AgendaAdv),
     * este método inspeciona os bancos criptografados candidatos, identifica qual possui os dados reais e mais recentes
     * do cliente (clientes editados em Azul, histórico de edições, alertas agendados, visitas e colunas extras) e
     * preserva/sincroniza automaticamente esse banco para a instalação ativa sem perder nenhum dado.
     */
    public static Path resolveDefaultDbPath() {
        String explicitProp = System.getProperty("agenda.db.path");
        if (explicitProp != null && !explicitProp.isBlank()) {
            return Paths.get(explicitProp.trim()).toAbsolutePath();
        }
        String explicitEnv = System.getenv("AGENDA_ADV_DB_PATH");
        if (explicitEnv != null && !explicitEnv.isBlank()) {
            return Paths.get(explicitEnv.trim()).toAbsolutePath();
        }

        String masterPwd = AppSecretsConfig.getDbMasterPassword();
        Path writableRoot = Launcher.resolveWritableAppDataDirectory();
        Path canonicalDb = writableRoot.resolve("data").resolve("agenda_adv.db").toAbsolutePath();

        try {
            Set<Path> candidates = collectCandidateDatabaseFiles(canonicalDb, writableRoot);

            DbInspection canonicalInspection = Files.exists(canonicalDb)
                    ? inspectDatabase(canonicalDb, masterPwd)
                    : null;

            DbInspection bestCandidate = canonicalInspection;
            for (Path candidate : candidates) {
                if (candidate == null || !Files.exists(candidate)) {
                    continue;
                }
                Path absCandidate = candidate.toAbsolutePath().normalize();
                if (absCandidate.equals(canonicalDb.normalize())) {
                    continue;
                }
                DbInspection info = inspectDatabase(absCandidate, masterPwd);
                if (!info.validEncryptedDb() || info.totalClientes() <= 0) {
                    continue;
                }
                if (isBetterDatabaseCandidate(info, bestCandidate)) {
                    bestCandidate = info;
                }
            }

            if (bestCandidate != null
                    && bestCandidate.validEncryptedDb()
                    && !bestCandidate.path().normalize().equals(canonicalDb.normalize())) {
                // Encontrou um banco de dados existente do cliente mais completo/atualizado que o canonicalDb
                migrateAndPreserveExistingClientDatabase(bestCandidate, canonicalDb, writableRoot, masterPwd);
                return canonicalDb;
            }

            if (canonicalInspection != null && canonicalInspection.validEncryptedDb()) {
                return canonicalDb;
            }
        } catch (Exception e) {
            AppDiagnostics.logWarning("ERR-DB-DISCOVER-02",
                    "Aviso durante a descoberta inteligente de banco de dados existente do cliente", e);
        }

        return canonicalDb;
    }

    private static boolean isBetterDatabaseCandidate(DbInspection candidate, DbInspection currentBest) {
        if (currentBest == null || !currentBest.validEncryptedDb() || currentBest.totalClientes() <= 0) {
            return true;
        }
        long candScore = candidate.activityScore();
        long bestScore = currentBest.activityScore();

        // Se um banco tem edições/atividades do cliente (> 0) e o outro é apenas a carga seed zerada (0),
        // o banco com atividades do cliente SEMPRE vence.
        if (candScore > 0 && bestScore == 0) {
            return true;
        }
        if (candScore == 0 && bestScore > 0) {
            return false;
        }

        // Se ambos têm atividades do cliente, prioriza o que tiver timestamp de atividade mais recente ou maior score
        String candTs = candidate.latestActivityIso() != null ? candidate.latestActivityIso() : "";
        String bestTs = currentBest.latestActivityIso() != null ? currentBest.latestActivityIso() : "";
        if (!candTs.isEmpty() && !bestTs.isEmpty() && !candTs.equals(bestTs)) {
            int cmp = candTs.compareTo(bestTs);
            if (cmp != 0) {
                return cmp > 0;
            }
        }

        if (candScore != bestScore) {
            return candScore > bestScore;
        }

        return candidate.fileLastModifiedMs() > currentBest.fileLastModifiedMs();
    }

    private static void migrateAndPreserveExistingClientDatabase(DbInspection sourceInspection,
                                                                 Path canonicalDb,
                                                                 Path writableRoot,
                                                                 String masterPwd) {
        try {
            Path sourceDb = sourceInspection.path();
            Files.createDirectories(canonicalDb.getParent());
            Path targetBackupsDir = writableRoot.resolve("backups");
            Files.createDirectories(targetBackupsDir);

            // Se já existia algum arquivo em canonicalDb, faz backup preventivo antes de substituir
            if (Files.exists(canonicalDb) && Files.size(canonicalDb) > 0) {
                String ts = LocalDateTime.now().format(TS_FMT);
                Path safetyBkp = targetBackupsDir.resolve("agenda_adv_pre_migracao_msi_" + ts + ".db");
                Files.copy(canonicalDb, safetyBkp, StandardCopyOption.REPLACE_EXISTING);
            }

            // Garante checkpoint WAL no banco de origem antes de copiar
            checkpointDatabaseFile(sourceDb, masterPwd);

            // Copia o banco em uso pelo cliente para o diretório oficial da instalação
            Files.copy(sourceDb, canonicalDb, StandardCopyOption.REPLACE_EXISTING);

            // Também preserva um backup imediato do banco migrado
            String ts = LocalDateTime.now().format(TS_FMT);
            Files.copy(canonicalDb, targetBackupsDir.resolve("agenda_adv_preservado_instalacao_" + ts + ".db"),
                    StandardCopyOption.REPLACE_EXISTING);

            // Copia os backups anteriores da pasta antiga para a pasta de backups da instalação
            if (sourceDb.getParent() != null && sourceDb.getParent().getParent() != null) {
                Path oldBackupsDir = sourceDb.getParent().getParent().resolve("backups");
                if (Files.exists(oldBackupsDir) && Files.isDirectory(oldBackupsDir)) {
                    try (Stream<Path> bkpStream = Files.list(oldBackupsDir)) {
                        bkpStream.filter(Files::isRegularFile)
                                .filter(p -> p.getFileName().toString().endsWith(".db"))
                                .forEach(oldBkp -> {
                                    try {
                                        Path destBkp = targetBackupsDir.resolve(oldBkp.getFileName());
                                        if (!Files.exists(destBkp)) {
                                            Files.copy(oldBkp, destBkp);
                                        }
                                    } catch (Exception ignored) {
                                    }
                                });
                    } catch (Exception ignored) {
                    }
                }
            }

            // Se a origem era um arquivo dentro de data/agenda_adv.db, registra para sincronização contínua
            if ("agenda_adv.db".equalsIgnoreCase(sourceDb.getFileName().toString())) {
                detectedExternalOriginDbPath = sourceDb;
            }
            lastMigrationSummary = "Banco preservado de: " + sourceDb
                    + " (" + sourceInspection.totalClientes() + " clientes, "
                    + sourceInspection.blueCount() + " revisados em Azul)";
            System.out.println(lastMigrationSummary);
        } catch (Exception e) {
            AppDiagnostics.logError("ERR-DB-MIGRATE-03",
                    "Falha ao migrar e preservar banco existente do cliente de '"
                            + sourceInspection.path() + "' para '" + canonicalDb + "'", e);
        }
    }

    private static Set<Path> collectCandidateDatabaseFiles(Path canonicalDb, Path writableRoot) {
        Set<Path> candidates = new LinkedHashSet<>();
        candidates.add(canonicalDb);

        Path cwd = Paths.get("").toAbsolutePath();
        candidates.add(cwd.resolve("data").resolve("agenda_adv.db"));
        candidates.add(cwd.resolve("AgendaAdv").resolve("data").resolve("agenda_adv.db"));
        if (cwd.getParent() != null) {
            candidates.add(cwd.getParent().resolve("data").resolve("agenda_adv.db"));
            candidates.add(cwd.getParent().resolve("AgendaAdv").resolve("data").resolve("agenda_adv.db"));
        }

        Path appRoot = Launcher.resolveAppRootDirectory();
        candidates.add(appRoot.resolve("data").resolve("agenda_adv.db"));
        if (appRoot.getParent() != null) {
            candidates.add(appRoot.getParent().resolve("data").resolve("agenda_adv.db"));
            candidates.add(appRoot.getParent().resolve("AgendaAdv").resolve("data").resolve("agenda_adv.db"));
        }

        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null && !localAppData.isBlank()) {
            candidates.add(Paths.get(localAppData, "AgendaAdv", "data", "agenda_adv.db"));
        }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank()) {
            candidates.add(Paths.get(appData, "AgendaAdv", "data", "agenda_adv.db"));
        }

        // Busca rápida nas pastas comuns onde o cliente pode ter extraído o AgendaAdv.zip anteriormente
        List<Path> searchRoots = new ArrayList<>();
        String userHome = System.getProperty("user.home");
        if (userHome != null && !userHome.isBlank()) {
            Path home = Paths.get(userHome);
            searchRoots.add(home.resolve("Desktop"));
            searchRoots.add(home.resolve("Área de Trabalho"));
            searchRoots.add(home.resolve("Downloads"));
            searchRoots.add(home.resolve("Documents"));
            searchRoots.add(home.resolve("Documentos"));
            searchRoots.add(home.resolve("OneDrive").resolve("Desktop"));
            searchRoots.add(home.resolve("OneDrive").resolve("Área de Trabalho"));
            searchRoots.add(home.resolve("OneDrive").resolve("Documents"));
            searchRoots.add(home.resolve("OneDrive").resolve("Documentos"));
            searchRoots.add(home.resolve("AgendaAdv"));
        }
        String oneDriveEnv = System.getenv("OneDrive");
        if (oneDriveEnv != null && !oneDriveEnv.isBlank()) {
            Path od = Paths.get(oneDriveEnv);
            searchRoots.add(od.resolve("Desktop"));
            searchRoots.add(od.resolve("Área de Trabalho"));
            searchRoots.add(od.resolve("Documents"));
            searchRoots.add(od.resolve("Documentos"));
        }
        searchRoots.add(Paths.get("C:\\AgendaAdv"));
        searchRoots.add(Paths.get("C:\\agenda-adv"));
        searchRoots.add(Paths.get("C:\\dev\\agenda-adv"));
        searchRoots.add(Paths.get("D:\\AgendaAdv"));

        Set<Path> visitedRoots = new LinkedHashSet<>();
        for (Path root : searchRoots) {
            if (root == null || !Files.exists(root) || !Files.isDirectory(root)) {
                continue;
            }
            Path normRoot = root.toAbsolutePath().normalize();
            if (!visitedRoots.add(normRoot)) {
                continue;
            }
            scanDirectoryForAgendaDb(normRoot, 4, candidates);
        }

        return candidates;
    }

    private static void scanDirectoryForAgendaDb(Path rootDir, int maxDepth, Set<Path> results) {
        try {
            // Verifica caminhos diretos rápidos primeiro
            Path direct1 = rootDir.resolve("data").resolve("agenda_adv.db");
            if (Files.exists(direct1)) results.add(direct1);
            Path direct2 = rootDir.resolve("AgendaAdv").resolve("data").resolve("agenda_adv.db");
            if (Files.exists(direct2)) results.add(direct2);
            Path direct3 = rootDir.resolve("AgendaAdv").resolve("AgendaAdv").resolve("data").resolve("agenda_adv.db");
            if (Files.exists(direct3)) results.add(direct3);

            Files.walkFileTree(rootDir, EnumSet.noneOf(FileVisitOption.class), maxDepth, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (dir.getFileName() != null) {
                        String name = dir.getFileName().toString();
                        if (name.startsWith(".")
                                || "runtime".equalsIgnoreCase(name)
                                || "node_modules".equalsIgnoreCase(name)
                                || "target".equalsIgnoreCase(name)
                                || "Windows".equalsIgnoreCase(name)
                                || "Program Files".equalsIgnoreCase(name)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile() && file.getFileName() != null) {
                        String fn = file.getFileName().toString();
                        if ("agenda_adv.db".equalsIgnoreCase(fn)) {
                            results.add(file.toAbsolutePath());
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, java.io.IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (Exception ignored) {
        }
    }

    /**
     * Inspeciona um arquivo SQLite criptografado com SQLCipher e retorna suas métricas de uso e integridade.
     */
    public static DbInspection inspectDatabase(Path candidatePath, String masterPassword) {
        if (candidatePath == null || !Files.exists(candidatePath) || !Files.isRegularFile(candidatePath)) {
            return new DbInspection(candidatePath, false, 0, 0, 0, 0, 0, 0, 0, 0, "", 0L);
        }
        long lastMod = 0L;
        try {
            lastMod = Files.getLastModifiedTime(candidatePath).toMillis();
            if (Files.size(candidatePath) < 4096) {
                return new DbInspection(candidatePath, false, 0, 0, 0, 0, 0, 0, 0, 0, "", lastMod);
            }
        } catch (Exception e) {
            return new DbInspection(candidatePath, false, 0, 0, 0, 0, 0, 0, 0, 0, "", 0L);
        }

        String url = "jdbc:sqlite:" + candidatePath.toAbsolutePath();
        Properties props = buildSqlCipherProps(masterPassword);

        try (Connection conn = DriverManager.getConnection(url, props);
             Statement stmt = conn.createStatement()) {
            int totalClientes = queryInt(stmt, "SELECT COUNT(*) FROM clientes;");
            if (totalClientes < 0) {
                return new DbInspection(candidatePath, false, 0, 0, 0, 0, 0, 0, 0, 0, "", lastMod);
            }
            int blueCount = Math.max(0, queryInt(stmt,
                    "SELECT COUNT(*) FROM clientes WHERE status_carimbo = 'AZUL' OR editado_em IS NOT NULL;"));
            int visitCount = Math.max(0, queryInt(stmt,
                    "SELECT COUNT(*) FROM clientes WHERE ultima_visita IS NOT NULL;"));
            int histEdicoes = Math.max(0, queryInt(stmt, "SELECT COUNT(*) FROM historico_edicoes;"));
            int histVisitas = Math.max(0, queryInt(stmt, "SELECT COUNT(*) FROM historico_visitas;"));
            int avisos = Math.max(0, queryInt(stmt, "SELECT COUNT(*) FROM avisos_clientes;"));
            int extraCols = Math.max(0, queryInt(stmt,
                    "SELECT COUNT(*) FROM colunas_dinamicas WHERE chave_json != 'col_observacoes';"));
            int configs = Math.max(0, queryInt(stmt, "SELECT COUNT(*) FROM configuracoes_sistema;"));

            String latestIso = "";
            String[] tsQueries = {
                    "SELECT MAX(editado_em) FROM clientes;",
                    "SELECT MAX(ultima_visita) FROM clientes;",
                    "SELECT MAX(data_hora) FROM historico_edicoes;",
                    "SELECT MAX(data_hora) FROM historico_visitas;",
                    "SELECT MAX(criado_em) FROM avisos_clientes;",
                    "SELECT MAX(encerrado_em) FROM avisos_clientes;"
            };
            for (String q : tsQueries) {
                String val = queryString(stmt, q);
                if (val != null && val.compareTo(latestIso) > 0) {
                    latestIso = val;
                }
            }

            return new DbInspection(
                    candidatePath.toAbsolutePath(),
                    true,
                    totalClientes,
                    blueCount,
                    visitCount,
                    histEdicoes,
                    histVisitas,
                    avisos,
                    extraCols,
                    configs,
                    latestIso,
                    lastMod
            );
        } catch (Exception e) {
            return new DbInspection(candidatePath, false, 0, 0, 0, 0, 0, 0, 0, 0, "", lastMod);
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

    private static String queryString(Statement stmt, String sql) {
        try (ResultSet rs = stmt.executeQuery(sql)) {
            if (rs.next()) {
                String v = rs.getString(1);
                return v != null ? v.trim() : "";
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    public static void checkpointDatabaseFile(Path dbFile, String masterPassword) {
        if (dbFile == null || !Files.exists(dbFile)) {
            return;
        }
        String url = "jdbc:sqlite:" + dbFile.toAbsolutePath();
        Properties props = buildSqlCipherProps(masterPassword);
        try (Connection conn = DriverManager.getConnection(url, props);
             Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA wal_checkpoint(TRUNCATE);");
        } catch (Exception e) {
            AppDiagnostics.logWarning("ERR-DB-CHECKPOINT-04",
                    "Aviso ao executar PRAGMA wal_checkpoint no arquivo '" + dbFile + "'", e);
        }
    }

    /**
     * Permite ao usuário importar/restaurar manualmente qualquer arquivo de banco (.db) pela tela de Ajustes,
     * validando a criptografia SQLCipher e realizando backup preventivo do banco atual antes da substituição.
     */
    public synchronized DbInspection importExternalDatabase(Path sourceDbFile, Path backupDir) {
        if (sourceDbFile == null || !Files.exists(sourceDbFile)) {
            throw AppDiagnostics.illegalArg("ERR-DB-IMPORT-NOTFOUND-05",
                    "Arquivo de banco de dados selecionado não foi encontrado em '" + sourceDbFile + "'", null);
        }
        DbInspection inspection = inspectDatabase(sourceDbFile, this.dbMasterPassword);
        if (!inspection.validEncryptedDb()) {
            throw AppDiagnostics.illegalArg("ERR-DB-IMPORT-INVALID-06",
                    "O arquivo selecionado ('" + sourceDbFile.getFileName()
                            + "') não é um banco criptografado SQLCipher válido do AgendaAdv ou está corrompido", null);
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
                    "Falha ao copiar/restaurar banco de dados de '" + sourceDbFile + "' para '" + this.dbPath + "'", e);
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
        } catch (SQLException e) {
            String msg = AppDiagnostics.formatError("ERR-DB-SCHEMA-08",
                    "Falha ao criar/validar estrutura de tabelas SQLite (DDL) em '" + this.dbPath + "'", e);
            AppDiagnostics.logError("ERR-DB-SCHEMA-08", msg, e);
            throw new SQLException(msg, e.getSQLState(), e.getErrorCode(), e);
        }
    }
}
