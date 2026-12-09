package br.adv.agenda.security;

import br.adv.agenda.util.AppDiagnostics;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Serviço de Criptografia de Dados em Nível de Campo (Field-Level Encryption)
 * utilizando AES-256-GCM (Authenticated Encryption with Associated Data) +
 * Blind Index HMAC-SHA256 derivados da chave mestra carregada via AppSecretsConfig.
 */
public class FieldEncryptionService {

    private static final String PREFIX = "ENC_GCM::";
    private static final int GCM_IV_LENGTH = 12; // 96 bits
    private static final int GCM_TAG_LENGTH = 128; // 128 bits
    private static final int PBKDF2_ITERATIONS = 65536;

    private static final byte[] AES_SALT = "AgendaAdv-AES256GCM-Salt-2026".getBytes(StandardCharsets.UTF_8);
    private static final byte[] HMAC_SALT = "AgendaAdv-HMACSHA256-Salt-2026".getBytes(StandardCharsets.UTF_8);

    private final SecretKey aesKey;
    private final SecretKey hmacKey;
    private final SecureRandom secureRandom = new SecureRandom();

    public FieldEncryptionService() {
        this(AppSecretsConfig.getDbMasterPassword());
    }

    public FieldEncryptionService(String masterPassword) {
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512");

            KeySpec aesSpec = new PBEKeySpec(masterPassword.toCharArray(), AES_SALT, PBKDF2_ITERATIONS, 256);
            byte[] aesBytes = factory.generateSecret(aesSpec).getEncoded();
            this.aesKey = new SecretKeySpec(aesBytes, "AES");

            KeySpec hmacSpec = new PBEKeySpec(masterPassword.toCharArray(), HMAC_SALT, PBKDF2_ITERATIONS, 256);
            byte[] hmacBytes = factory.generateSecret(hmacSpec).getEncoded();
            this.hmacKey = new SecretKeySpec(hmacBytes, "HmacSHA256");
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CRYPTO-INIT-01",
                    "Falha ao inicializar motor criptográfico AES-256-GCM / PBKDF2WithHmacSHA512", e);
        }
    }

    /**
     * Criptografa um valor de texto com AES-256-GCM e IV aleatório de 96 bits.
     */
    public String encrypt(String plainText) {
        if (plainText == null) {
            return null;
        }
        if (plainText.startsWith(PREFIX)) {
            return plainText; // já criptografado
        }
        try {
            byte[] iv = new byte[GCM_IV_LENGTH];
            secureRandom.nextBytes(iv);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH, iv);
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, spec);

            byte[] cipherText = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            ByteBuffer buffer = ByteBuffer.allocate(iv.length + cipherText.length);
            buffer.put(iv);
            buffer.put(cipherText);

            return PREFIX + Base64.getEncoder().encodeToString(buffer.array());
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CRYPTO-ENC-02",
                    "Erro ao criptografar campo sensível com AES-256-GCM", e);
        }
    }

    /**
     * Descriptografa e valida a Tag de Autenticação GCM (128 bits) do campo.
     */
    public String decrypt(String encryptedText) {
        if (encryptedText == null) {
            return null;
        }
        if (!encryptedText.startsWith(PREFIX)) {
            return encryptedText;
        }
        try {
            String b64 = encryptedText.substring(PREFIX.length());
            byte[] decoded = Base64.getDecoder().decode(b64);

            ByteBuffer buffer = ByteBuffer.wrap(decoded);
            byte[] iv = new byte[GCM_IV_LENGTH];
            buffer.get(iv);
            byte[] cipherText = new byte[buffer.remaining()];
            buffer.get(cipherText);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH, iv);
            cipher.init(Cipher.DECRYPT_MODE, aesKey, spec);

            byte[] plainBytes = cipher.doFinal(cipherText);
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw AppDiagnostics.securityError("ERR-CRYPTO-DEC-03",
                    "Falha na verificação de integridade (Tag GCM 128-bit) ou descriptografia AES-256-GCM do campo", e);
        }
    }

    /**
     * Criptografa um array de bytes completo (usado para snapshots de backup criptografados em camada dupla).
     */
    public byte[] encryptBytes(byte[] plainBytes) {
        try {
            byte[] iv = new byte[GCM_IV_LENGTH];
            secureRandom.nextBytes(iv);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH, iv);
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, spec);

            byte[] cipherText = cipher.doFinal(plainBytes);
            ByteBuffer buffer = ByteBuffer.allocate(iv.length + cipherText.length);
            buffer.put(iv);
            buffer.put(cipherText);
            return buffer.array();
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CRYPTO-BYTES-04",
                    "Erro ao criptografar array de bytes de backup com AES-256-GCM", e);
        }
    }

    /**
     * Gera um Blind Index determinístico HMAC-SHA256 (ex: para indexar CPF sem expor o número em texto puro).
     */
    public String computeBlindIndex(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(hmacKey);
            byte[] rawHmac = mac.doFinal(value.trim().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(rawHmac);
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-CRYPTO-HMAC-05",
                    "Erro ao calcular assinatura/Blind Index HMAC-SHA256", e);
        }
    }

    /**
     * Gera assinatura HMAC-SHA256 de integridade da linha do registro.
     */
    public String computeRecordSignature(String nome, String cpfNumeros, String senhaGov, String pagina, String statusCarimbo) {
        String payload = (nome == null ? "" : nome) + "|"
                + (cpfNumeros == null ? "" : cpfNumeros) + "|"
                + (senhaGov == null ? "" : senhaGov) + "|"
                + (pagina == null ? "" : pagina) + "|"
                + (statusCarimbo == null ? "" : statusCarimbo);
        return computeBlindIndex(payload);
    }
}
