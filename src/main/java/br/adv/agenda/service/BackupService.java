package br.adv.agenda.service;

import br.adv.agenda.Launcher;
import br.adv.agenda.db.DatabaseManager;
import br.adv.agenda.util.AppDiagnostics;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Serviço de Backup Automático Criptografado ao Fechar o Sistema (RF07)
 * e Gerenciamento de Backups Manuais / Pasta Espelho / Sincronização de Banco Preservado.
 *
 * O arquivo copiado preserva a criptografia SQLCipher do banco local
 * e todos os campos internos criptografados com AES-256-GCM.
 */
public class BackupService {

    private static final DateTimeFormatter FILE_TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private static final int MAX_BACKUPS_RETENTION = 30;

    private final DatabaseManager dbManager;
    private final Path backupDir;
    private volatile String mirrorBackupFolder = "";
    private volatile String lastBackupErrorMessage = "";

    public BackupService(DatabaseManager dbManager) {
        this(dbManager, resolveDefaultBackupDir(dbManager));
    }

    private static Path resolveDefaultBackupDir(DatabaseManager dbManager) {
        if (dbManager != null && dbManager.getDbPath() != null) {
            Path dataDir = dbManager.getDbPath().toAbsolutePath().getParent();
            if (dataDir != null && dataDir.getParent() != null) {
                return dataDir.getParent().resolve("backups");
            }
        }
        return Launcher.resolveWritableAppDataDirectory().resolve("backups");
    }

    public BackupService(DatabaseManager dbManager, Path backupDir) {
        this.dbManager = dbManager;
        this.backupDir = backupDir.toAbsolutePath();
        try {
            Files.createDirectories(this.backupDir);
        } catch (IOException e) {
            AppDiagnostics.logWarning("ERR-BKP-DIR-01",
                    "Não foi possível criar diretório de backups em '" + this.backupDir + "'", e);
        }
    }

    public Path getBackupDir() {
        return backupDir;
    }

    public String getLastBackupErrorMessage() {
        return lastBackupErrorMessage;
    }

    public String getMirrorBackupFolder() {
        return mirrorBackupFolder != null ? mirrorBackupFolder : "";
    }

    public void setMirrorBackupFolder(String mirrorBackupFolder) {
        this.mirrorBackupFolder = mirrorBackupFolder != null ? mirrorBackupFolder.trim() : "";
    }

    /**
     * Executa um backup criptografado completo (chamado automaticamente sempre que o sistema é fechado,
     * ou manualmente pelo usuário na tela de Ajustes).
     */
    public synchronized Path createEncryptedBackup(String prefixTag) {
        this.lastBackupErrorMessage = "";
        try {
            Files.createDirectories(backupDir);
            String timestamp = LocalDateTime.now().format(FILE_TS_FMT);
            String fileName = "agenda_adv_" + (prefixTag != null && !prefixTag.isBlank() ? prefixTag + "_" : "")
                    + timestamp + ".db";
            Path targetPath = backupDir.resolve(fileName);

            // Garante flush/checkpoint do SQLite antes da cópia
            try (Connection conn = dbManager.getConnection(); Statement stmt = conn.createStatement()) {
                stmt.execute("PRAGMA wal_checkpoint(TRUNCATE);");
            } catch (Exception e) {
                AppDiagnostics.logWarning("ERR-BKP-CHECKPOINT-02",
                        "Aviso ao executar PRAGMA wal_checkpoint antes do backup", e);
            }

            Path sourceDb = dbManager.getDbPath();
            if (Files.exists(sourceDb)) {
                Files.copy(sourceDb, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }

            // Preserva também os metadados do cofre (vault.meta.json) junto aos backups para restauração completa
            Path vaultMeta = sourceDb.getParent() != null ? sourceDb.getParent().resolve("vault.meta.json") : null;
            if (vaultMeta != null && Files.exists(vaultMeta)) {
                try {
                    Files.copy(vaultMeta, backupDir.resolve("vault.meta.json"), StandardCopyOption.REPLACE_EXISTING);
                    if (mirrorBackupFolder != null && !mirrorBackupFolder.isBlank()) {
                        Path mirrorDir = Paths.get(mirrorBackupFolder);
                        if (Files.exists(mirrorDir) && Files.isDirectory(mirrorDir)) {
                            Files.copy(vaultMeta, mirrorDir.resolve("vault.meta.json"), StandardCopyOption.REPLACE_EXISTING);
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            // Se um banco externo original foi migrado na instalação MSI, mantém sincronizado também
            Path externalOrigin = DatabaseManager.getDetectedExternalOriginDbPath();
            if (externalOrigin != null
                    && !externalOrigin.toAbsolutePath().normalize().equals(sourceDb.toAbsolutePath().normalize())
                    && Files.exists(externalOrigin.getParent())) {
                try {
                    Files.copy(targetPath, externalOrigin, StandardCopyOption.REPLACE_EXISTING);
                } catch (Exception e) {
                    AppDiagnostics.logWarning("ERR-BKP-SYNCORIGIN-03",
                            "Aviso ao sincronizar backup com o arquivo de origem '" + externalOrigin + "'", e);
                }
            }

            // Se houver pasta espelho configurada (ex: pendrive / OneDrive / Google Drive), copia também
            if (mirrorBackupFolder != null && !mirrorBackupFolder.isBlank()) {
                try {
                    Path mirrorDir = Paths.get(mirrorBackupFolder);
                    if (Files.exists(mirrorDir) && Files.isDirectory(mirrorDir)) {
                        Files.copy(targetPath, mirrorDir.resolve(fileName), StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (Exception e) {
                    AppDiagnostics.logWarning("ERR-BKP-MIRROR-04",
                            "Falha ao copiar backup para pasta espelho '" + mirrorBackupFolder + "'", e);
                }
            }

            pruneOldBackups();
            return targetPath;
        } catch (Exception e) {
            this.lastBackupErrorMessage = AppDiagnostics.formatError("ERR-BKP-CREATE-05",
                    "Erro ao gerar backup criptografado em '" + backupDir + "'", e);
            AppDiagnostics.logError("ERR-BKP-CREATE-05", this.lastBackupErrorMessage, e);
            return null;
        }
    }

    public List<File> listBackups() {
        List<File> list = new ArrayList<>();
        if (!Files.exists(backupDir)) {
            return list;
        }
        try (Stream<Path> stream = Files.list(backupDir)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".db"))
                    .map(Path::toFile)
                    .sorted(Comparator.comparingLong(File::lastModified).reversed())
                    .forEach(list::add);
        } catch (IOException ignored) {
        }
        return list;
    }

    private void pruneOldBackups() {
        List<File> backups = listBackups();
        if (backups.size() > MAX_BACKUPS_RETENTION) {
            for (int i = MAX_BACKUPS_RETENTION; i < backups.size(); i++) {
                try {
                    Files.deleteIfExists(backups.get(i).toPath());
                } catch (IOException ignored) {
                }
            }
        }
    }
}
