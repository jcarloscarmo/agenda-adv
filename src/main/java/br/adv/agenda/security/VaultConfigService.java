package br.adv.agenda.security;

import br.adv.agenda.Launcher;
import br.adv.agenda.util.AppDiagnostics;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Gerenciador de Cofre Criptográfico com Envelope Encryption (DEK + KEK + Recovery Key).
 *
 * Arquitetura:
 * - Uma chave aleatória de dados (DEK - 256 bits) protege o banco SQLCipher e os campos AES-256-GCM.
 * - A DEK é armazenada envelopada (AES-256-GCM) em data/vault.meta.json sob duas KEKs:
 *     1) KEK derivada da Senha Mestra do usuário (PBKDF2WithHmacSHA512, 120.000 iterações, salt aleatório).
 *     2) KEK derivada da Chave de Recuperação (120 bits de entropia) exibida ao criar o cofre.
 * - A senha mestra nunca é gravada em texto puro em nenhum arquivo.
 * - A troca de senha mestra ou recuperação via Recovery Key re-envelopa apenas a DEK instantaneamente,
 *   preservando integralmente todos os dados criptografados no banco SQLite.
 */
public class VaultConfigService {

    private static final int KDF_ITERATIONS = 120_000;
    private static final int KEY_BITS = 256;
    private static final int SALT_BYTES = 16;
    private static final int DEK_BYTES = 32;
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final String RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final Path vaultMetaPath;
    private final SecureRandom secureRandom = new SecureRandom();
    private final ObjectMapper objectMapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    public record VaultInitResult(String dekHex, String recoveryKeyFormatted) {}

    public VaultConfigService() {
        this(resolveDefaultVaultMetaPath());
    }

    public VaultConfigService(Path vaultMetaPath) {
        this.vaultMetaPath = vaultMetaPath.toAbsolutePath();
    }

    public static Path resolveDefaultVaultMetaPath() {
        Path writableRoot = Launcher.resolveWritableAppDataDirectory();
        return writableRoot.resolve("data").resolve("vault.meta.json").toAbsolutePath();
    }

    public Path getVaultMetaPath() {
        return vaultMetaPath;
    }

    public boolean isVaultInitialized() {
        return Files.exists(vaultMetaPath) && Files.isRegularFile(vaultMetaPath);
    }

    public String getOfficeName() {
        if (!isVaultInitialized()) {
            return "Meu Escritório";
        }
        try {
            Map<String, Object> meta = readMeta();
            Object name = meta.get("officeName");
            return (name != null && !name.toString().isBlank()) ? name.toString().trim() : "Meu Escritório";
        } catch (Exception e) {
            return "Meu Escritório";
        }
    }

    public synchronized void updateOfficeName(String officeName) {
        if (!isVaultInitialized()) {
            return;
        }
        try {
            Map<String, Object> meta = readMeta();
            meta.put("officeName", (officeName != null && !officeName.isBlank()) ? officeName.trim() : "Meu Escritório");
            writeMetaAtomic(meta);
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-VAULT-META-01",
                    "Erro ao atualizar nome do escritório nos metadados do cofre", e);
        }
    }

    /**
     * Inicializa um novo cofre local com DEK aleatória, Senha Mestra escolhida pelo usuário
     * e Chave de Recuperação (Recovery Key).
     */
    public synchronized VaultInitResult initializeNewVault(String officeName, String masterPassword) {
        validatePasswordStrength(masterPassword);

        try {
            if (vaultMetaPath.getParent() != null) {
                Files.createDirectories(vaultMetaPath.getParent());
            }

            byte[] dekBytes = new byte[DEK_BYTES];
            secureRandom.nextBytes(dekBytes);

            String recoveryKeyFormatted = generateRecoveryKey();
            String normalizedRecovery = normalizeRecoveryKey(recoveryKeyFormatted);

            byte[] passwordSalt = randomBytes(SALT_BYTES);
            byte[] recoverySalt = randomBytes(SALT_BYTES);

            SecretKey passwordKek = deriveKek(masterPassword.trim(), passwordSalt, KDF_ITERATIONS);
            SecretKey recoveryKek = deriveKek(normalizedRecovery, recoverySalt, KDF_ITERATIONS);

            String wrappedByPassword = wrapDek(dekBytes, passwordKek);
            String wrappedByRecovery = wrapDek(dekBytes, recoveryKek);

            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("version", 2);
            meta.put("officeName", (officeName != null && !officeName.isBlank()) ? officeName.trim() : "Meu Escritório");
            meta.put("createdAt", LocalDateTime.now().toString());
            meta.put("kdf", "PBKDF2WithHmacSHA512");
            meta.put("iterations", KDF_ITERATIONS);
            meta.put("passwordSaltB64", Base64.getEncoder().encodeToString(passwordSalt));
            meta.put("wrappedDekByPasswordB64", wrappedByPassword);
            meta.put("recoverySaltB64", Base64.getEncoder().encodeToString(recoverySalt));
            meta.put("wrappedDekByRecoveryB64", wrappedByRecovery);

            writeMetaAtomic(meta);

            String dekHex = HexFormat.of().formatHex(dekBytes);
            return new VaultInitResult(dekHex, recoveryKeyFormatted);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-VAULT-INIT-02",
                    "Falha ao inicializar novo cofre criptografado em '" + vaultMetaPath + "'", e);
        }
    }

    /**
     * Desbloqueia o cofre usando a Senha Mestra do usuário e retorna a DEK em hexadecimal.
     */
    public synchronized String unlockWithPassword(String masterPassword) {
        if (!isVaultInitialized()) {
            throw new UnauthorizedSessionException("[ERR-VAULT-NOT-INIT-03] Cofre ainda não configurado.");
        }
        if (masterPassword == null || masterPassword.isBlank()) {
            throw new UnauthorizedSessionException("[ERR-VAULT-EMPTY-04] Senha mestra não informada.");
        }
        try {
            Map<String, Object> meta = readMeta();
            int iterations = ((Number) meta.getOrDefault("iterations", KDF_ITERATIONS)).intValue();
            byte[] salt = Base64.getDecoder().decode(String.valueOf(meta.get("passwordSaltB64")));
            String wrappedB64 = String.valueOf(meta.get("wrappedDekByPasswordB64"));

            SecretKey kek = deriveKek(masterPassword.trim(), salt, iterations);
            byte[] dekBytes = unwrapDek(wrappedB64, kek);
            return HexFormat.of().formatHex(dekBytes);
        } catch (UnauthorizedSessionException e) {
            throw e;
        } catch (Exception e) {
            throw new UnauthorizedSessionException("[ERR-VAULT-AUTH-05] Senha mestra incorreta.");
        }
    }

    /**
     * Desbloqueia o cofre usando a Chave de Recuperação (Recovery Key) e retorna a DEK em hexadecimal.
     */
    public synchronized String unlockWithRecoveryKey(String recoveryKey) {
        if (!isVaultInitialized()) {
            throw new UnauthorizedSessionException("[ERR-VAULT-NOT-INIT-03] Cofre ainda não configurado.");
        }
        String normalized = normalizeRecoveryKey(recoveryKey);
        if (normalized.length() < 16) {
            throw new UnauthorizedSessionException("[ERR-VAULT-REC-INVALID-06] Chave de recuperação inválida.");
        }
        try {
            Map<String, Object> meta = readMeta();
            int iterations = ((Number) meta.getOrDefault("iterations", KDF_ITERATIONS)).intValue();
            byte[] salt = Base64.getDecoder().decode(String.valueOf(meta.get("recoverySaltB64")));
            String wrappedB64 = String.valueOf(meta.get("wrappedDekByRecoveryB64"));

            SecretKey kek = deriveKek(normalized, salt, iterations);
            byte[] dekBytes = unwrapDek(wrappedB64, kek);
            return HexFormat.of().formatHex(dekBytes);
        } catch (UnauthorizedSessionException e) {
            throw e;
        } catch (Exception e) {
            throw new UnauthorizedSessionException("[ERR-VAULT-REC-AUTH-07] Chave de recuperação incorreta.");
        }
    }

    /**
     * Altera a Senha Mestra re-envelopando a DEK instantaneamente (sem re-criptografar todo o banco).
     */
    public synchronized void changeMasterPassword(String currentPassword, String newPassword) {
        validatePasswordStrength(newPassword);
        String dekHex = unlockWithPassword(currentPassword);
        rewrapPasswordWithDek(dekHex, newPassword);
    }

    /**
     * Redefine a Senha Mestra usando a Chave de Recuperação e retorna a DEK desbloqueada.
     */
    public synchronized String resetPasswordWithRecoveryKey(String recoveryKey, String newPassword) {
        validatePasswordStrength(newPassword);
        String dekHex = unlockWithRecoveryKey(recoveryKey);
        rewrapPasswordWithDek(dekHex, newPassword);
        return dekHex;
    }

    /**
     * Gera uma nova Chave de Recuperação autenticando com a Senha Mestra atual.
     */
    public synchronized String regenerateRecoveryKey(String currentPassword) {
        String dekHex = unlockWithPassword(currentPassword);
        try {
            byte[] dekBytes = HexFormat.of().parseHex(dekHex);
            String newRecoveryFormatted = generateRecoveryKey();
            String normalizedRecovery = normalizeRecoveryKey(newRecoveryFormatted);

            byte[] newSalt = randomBytes(SALT_BYTES);
            SecretKey recoveryKek = deriveKek(normalizedRecovery, newSalt, KDF_ITERATIONS);
            String wrappedByRecovery = wrapDek(dekBytes, recoveryKek);

            Map<String, Object> meta = readMeta();
            meta.put("recoverySaltB64", Base64.getEncoder().encodeToString(newSalt));
            meta.put("wrappedDekByRecoveryB64", wrappedByRecovery);
            meta.put("recoveryRotatedAt", LocalDateTime.now().toString());
            writeMetaAtomic(meta);

            return newRecoveryFormatted;
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-VAULT-REC-ROTATE-08",
                    "Falha ao gerar nova chave de recuperação", e);
        }
    }

    private void rewrapPasswordWithDek(String dekHex, String newPassword) {
        try {
            byte[] dekBytes = HexFormat.of().parseHex(dekHex);
            byte[] newSalt = randomBytes(SALT_BYTES);
            SecretKey newKek = deriveKek(newPassword.trim(), newSalt, KDF_ITERATIONS);
            String newWrapped = wrapDek(dekBytes, newKek);

            Map<String, Object> meta = readMeta();
            meta.put("iterations", KDF_ITERATIONS);
            meta.put("passwordSaltB64", Base64.getEncoder().encodeToString(newSalt));
            meta.put("wrappedDekByPasswordB64", newWrapped);
            meta.put("passwordChangedAt", LocalDateTime.now().toString());
            writeMetaAtomic(meta);
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-VAULT-REWRAP-09",
                    "Erro ao re-envelopar chave do cofre com a nova senha mestra", e);
        }
    }

    public static void validatePasswordStrength(String password) {
        if (password == null || password.trim().length() < 4) {
            throw new IllegalArgumentException("A senha mestra deve ter pelo menos 4 caracteres (recomendado: 8+ caracteres).");
        }
    }

    /**
     * Avalia a força de uma senha mestra (0 a 4) para feedback visual no Wizard e Ajustes.
     */
    public static int evaluatePasswordScore(String password) {
        if (password == null || password.isEmpty()) return 0;
        int score = 0;
        if (password.length() >= 6) score++;
        if (password.length() >= 10) score++;
        if (password.matches(".*[A-Z].*") && password.matches(".*[a-z].*")) score++;
        if (password.matches(".*\\d.*") && password.matches(".*[^A-Za-z0-9].*")) score++;
        return score;
    }

    private String generateRecoveryKey() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 24; i++) {
            if (i > 0 && i % 4 == 0) {
                sb.append('-');
            }
            sb.append(RECOVERY_ALPHABET.charAt(secureRandom.nextInt(RECOVERY_ALPHABET.length())));
        }
        return sb.toString();
    }

    public static String normalizeRecoveryKey(String raw) {
        if (raw == null) return "";
        return raw.toUpperCase().replaceAll("[^A-Z0-9]", "");
    }

    private byte[] randomBytes(int len) {
        byte[] out = new byte[len];
        secureRandom.nextBytes(out);
        return out;
    }

    private SecretKey deriveKek(String secret, byte[] salt, int iterations) throws Exception {
        SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512");
        KeySpec spec = new PBEKeySpec(secret.toCharArray(), salt, iterations, KEY_BITS);
        return new SecretKeySpec(factory.generateSecret(spec).getEncoded(), "AES");
    }

    private String wrapDek(byte[] dekBytes, SecretKey kek) throws Exception {
        byte[] iv = randomBytes(GCM_IV_BYTES);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, kek, new GCMParameterSpec(GCM_TAG_BITS, iv));
        byte[] enc = cipher.doFinal(dekBytes);
        ByteBuffer buf = ByteBuffer.allocate(iv.length + enc.length);
        buf.put(iv);
        buf.put(enc);
        return Base64.getEncoder().encodeToString(buf.array());
    }

    private byte[] unwrapDek(String wrappedB64, SecretKey kek) throws Exception {
        byte[] raw = Base64.getDecoder().decode(wrappedB64);
        ByteBuffer buf = ByteBuffer.wrap(raw);
        byte[] iv = new byte[GCM_IV_BYTES];
        buf.get(iv);
        byte[] enc = new byte[buf.remaining()];
        buf.get(enc);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, kek, new GCMParameterSpec(GCM_TAG_BITS, iv));
        return cipher.doFinal(enc);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMeta() throws Exception {
        return objectMapper.readValue(vaultMetaPath.toFile(), LinkedHashMap.class);
    }

    private void writeMetaAtomic(Map<String, Object> meta) throws Exception {
        Path tmp = vaultMetaPath.resolveSibling(vaultMetaPath.getFileName() + ".tmp");
        String json = objectMapper.writeValueAsString(meta);
        Files.writeString(tmp, json, StandardCharsets.UTF_8);
        Files.move(tmp, vaultMetaPath, StandardCopyOption.REPLACE_EXISTING);
    }
}
