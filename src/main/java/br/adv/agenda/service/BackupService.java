package br.adv.agenda.service;

import br.adv.agenda.db.DatabaseManager;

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
 * e Gerenciamento de Backups Manuais / Pasta Espelho.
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

    public BackupService(DatabaseManager dbManager) {
        this(dbManager, Paths.get("backups"));
    }

    public BackupService(DatabaseManager dbManager, Path backupDir) {
        this.dbManager = dbManager;
        this.backupDir = backupDir.toAbsolutePath();
        try {
            Files.createDirectories(this.backupDir);
        } catch (IOException e) {
            System.err.println("Aviso: Não foi possível criar diretório de backups: " + e.getMessage());
        }
    }

    public Path getBackupDir() {
        return backupDir;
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
        try {
            Files.createDirectories(backupDir);
            String timestamp = LocalDateTime.now().format(FILE_TS_FMT);
            String fileName = "agenda_adv_" + (prefixTag != null && !prefixTag.isBlank() ? prefixTag + "_" : "")
                    + timestamp + ".db";
            Path targetPath = backupDir.resolve(fileName);

            // Garante flush/checkpoint do SQLite antes da cópia
            try (Connection conn = dbManager.getConnection(); Statement stmt = conn.createStatement()) {
                stmt.execute("PRAGMA wal_checkpoint(TRUNCATE);");
            } catch (Exception ignored) {
            }

            Path sourceDb = dbManager.getDbPath();
            if (Files.exists(sourceDb)) {
                Files.copy(sourceDb, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }

            // Se houver pasta espelho configurada (ex: pendrive / OneDrive / Google Drive), copia também
            if (mirrorBackupFolder != null && !mirrorBackupFolder.isBlank()) {
                try {
                    Path mirrorDir = Paths.get(mirrorBackupFolder);
                    if (Files.exists(mirrorDir) && Files.isDirectory(mirrorDir)) {
                        Files.copy(targetPath, mirrorDir.resolve(fileName), StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (Exception e) {
                    System.err.println("Aviso: Falha ao copiar backup para pasta espelho: " + e.getMessage());
                }
            }

            pruneOldBackups();
            return targetPath;
        } catch (Exception e) {
            System.err.println("Erro ao gerar backup criptografado: " + e.getMessage());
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
