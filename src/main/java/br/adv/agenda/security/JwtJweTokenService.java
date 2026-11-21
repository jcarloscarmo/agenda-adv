package br.adv.agenda.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Motor de Emissão e Validação de Token Criptografado (JWE/JWT)
 * inspirado na arquitetura de APIs Spring Web / Spring Security (OncePerRequestFilter + SecurityContextHolder).
 */
public class JwtJweTokenService {

    private static final byte[] TOKEN_SALT = "AgendaAdv-SpringWeb-JWE-Token-2026".getBytes(StandardCharsets.UTF_8);
    private static final int GCM_IV_LEN = 12;
    private static final int GCM_TAG_BITS = 128;

    public static final String SCOPE_READ = "SCOPE_CLIENTES_READ";
    public static final String SCOPE_WRITE = "SCOPE_CLIENTES_WRITE";
    public static final String SCOPE_EXPORT = "SCOPE_EXPORT_EXCEL";
    public static final String SCOPE_PRINT = "SCOPE_PRINT_FICHA";
    public static final String SCOPE_SETTINGS = "SCOPE_SETTINGS_ADMIN";

    private final SecretKey tokenEncKey;
    private final SecretKey tokenSigKey;
    private final byte[] accessPasswordHash;
    private final SecureRandom secureRandom = new SecureRandom();
    private final ObjectMapper objectMapper = new ObjectMapper();

    // SecurityContextHolder (Sessão Ativa em Memória)
    private volatile String activeBearerToken;
    private volatile Map<String, Object> activeClaims;
    private volatile long sessionTtlSeconds = 30 * 60; // 30 minutos padrão (renovável por sliding window)
    private volatile Runnable onSessionExpiredCallback;

    public JwtJweTokenService() {
        this(AppSecretsConfig.getAccessPassword(), AppSecretsConfig.getDbMasterPassword());
    }

    public JwtJweTokenService(String expectedAccessPassword, String dbMasterPassword) {
        try {
            String combinedSecret = dbMasterPassword + "::" + expectedAccessPassword;
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512");

            KeySpec encSpec = new PBEKeySpec(combinedSecret.toCharArray(), TOKEN_SALT, 65536, 256);
            this.tokenEncKey = new SecretKeySpec(factory.generateSecret(encSpec).getEncoded(), "AES");

            KeySpec sigSpec = new PBEKeySpec((combinedSecret + "::SIG").toCharArray(), TOKEN_SALT, 65536, 256);
            this.tokenSigKey = new SecretKeySpec(factory.generateSecret(sigSpec).getEncoded(), "HmacSHA256");

            this.accessPasswordHash = computePasswordHash(expectedAccessPassword);
        } catch (Exception e) {
            throw new IllegalStateException("Falha ao inicializar JwtJweTokenService", e);
        }
    }

    private byte[] computePasswordHash(String rawPassword) {
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512");
            KeySpec spec = new PBEKeySpec(rawPassword.toCharArray(), TOKEN_SALT, 32768, 256);
            return factory.generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("Erro ao calcular hash de senha", e);
        }
    }

    /**
     * Valida a senha de acesso configurada em tempo constante e emite o Token Criptografado JWE/JWT.
     */
    public synchronized String authenticateAndIssueToken(String inputPassword) {
        if (inputPassword == null) {
            throw new UnauthorizedSessionException("Senha de acesso não informada.");
        }
        byte[] candidateHash = computePasswordHash(inputPassword.trim());
        if (!MessageDigest.isEqual(this.accessPasswordHash, candidateHash)) {
            throw new UnauthorizedSessionException("Senha de acesso inválida.");
        }

        long now = Instant.now().getEpochSecond();
        long exp = now + sessionTtlSeconds;
        String jti = UUID.randomUUID().toString();

        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", "dir+HS256");
        header.put("enc", "A256GCM");
        header.put("typ", "JWE+JWT");

        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", "agenda-adv-spring-security-provider");
        claims.put("sub", "OPERADOR_ESCRITORIO");
        claims.put("jti", jti);
        claims.put("iat", now);
        claims.put("exp", exp);
        claims.put("authorities", List.of(
                "ROLE_ADMIN",
                SCOPE_READ,
                SCOPE_WRITE,
                SCOPE_EXPORT,
                SCOPE_PRINT,
                SCOPE_SETTINGS
        ));

        String token = buildEncryptedSignedToken(header, claims);
        this.activeBearerToken = "Bearer " + token;
        this.activeClaims = claims;
        return this.activeBearerToken;
    }

    private String buildEncryptedSignedToken(Map<String, Object> header, Map<String, Object> claims) {
        try {
            String headerJson = objectMapper.writeValueAsString(header);
            String claimsJson = objectMapper.writeValueAsString(claims);

            String headerB64 = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(headerJson.getBytes(StandardCharsets.UTF_8));

            byte[] iv = new byte[GCM_IV_LEN];
            secureRandom.nextBytes(iv);
            String ivB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(iv);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            GCMParameterSpec gcmSpec = new GCMParameterSpec(GCM_TAG_BITS, iv);
            cipher.init(Cipher.ENCRYPT_MODE, tokenEncKey, gcmSpec);
            cipher.updateAAD(headerB64.getBytes(StandardCharsets.UTF_8));

            byte[] encryptedPayload = cipher.doFinal(claimsJson.getBytes(StandardCharsets.UTF_8));
            String payloadB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(encryptedPayload);

            String signingInput = headerB64 + "." + ivB64 + "." + payloadB64;
            String signatureB64 = signHmac(signingInput);

            return signingInput + "." + signatureB64;
        } catch (Exception e) {
            throw new IllegalStateException("Erro ao construir Token JWE/JWT criptografado", e);
        }
    }

    private String signHmac(String signingInput) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(tokenSigKey);
        byte[] sig = mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sig);
    }

    /**
     * Interceptor estilo OncePerRequestFilter do Spring Web / Spring Security.
     * Valida a assinatura HMAC-SHA256, descriptografa o payload AES-256-GCM,
     * verifica expiração (exp) e escopo (authority), e renova a janela da sessão.
     */
    public synchronized Map<String, Object> validateRequestToken(String requiredScope) {
        if (this.activeBearerToken == null || !this.activeBearerToken.startsWith("Bearer ")) {
            triggerSessionExpired();
            throw new UnauthorizedSessionException("Sessão bloqueada: Token JWE ausente no SecurityContext.");
        }

        String rawToken = this.activeBearerToken.substring("Bearer ".length()).trim();
        String[] parts = rawToken.split("\\.");
        if (parts.length != 4) {
            revokeSession();
            throw new UnauthorizedSessionException("Formato de Token JWE inválido.");
        }

        try {
            String headerB64 = parts[0];
            String ivB64 = parts[1];
            String payloadB64 = parts[2];
            String providedSigB64 = parts[3];

            String signingInput = headerB64 + "." + ivB64 + "." + payloadB64;
            String expectedSigB64 = signHmac(signingInput);

            if (!MessageDigest.isEqual(
                    providedSigB64.getBytes(StandardCharsets.UTF_8),
                    expectedSigB64.getBytes(StandardCharsets.UTF_8))) {
                revokeSession();
                throw new UnauthorizedSessionException("Assinatura criptográfica do Token JWE inválida.");
            }

            byte[] iv = Base64.getUrlDecoder().decode(ivB64);
            byte[] encryptedPayload = Base64.getUrlDecoder().decode(payloadB64);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            GCMParameterSpec gcmSpec = new GCMParameterSpec(GCM_TAG_BITS, iv);
            cipher.init(Cipher.DECRYPT_MODE, tokenEncKey, gcmSpec);
            cipher.updateAAD(headerB64.getBytes(StandardCharsets.UTF_8));

            byte[] claimsBytes = cipher.doFinal(encryptedPayload);
            Map<String, Object> claims = objectMapper.readValue(
                    claimsBytes, new TypeReference<Map<String, Object>>() {});

            long now = Instant.now().getEpochSecond();
            long exp = ((Number) claims.get("exp")).longValue();
            if (now > exp) {
                revokeSession();
                triggerSessionExpired();
                throw new UnauthorizedSessionException("Token JWE expirado por inatividade.");
            }

            if (requiredScope != null && !requiredScope.isBlank()) {
                @SuppressWarnings("unchecked")
                List<String> authorities = (List<String>) claims.get("authorities");
                if (authorities == null || !authorities.contains(requiredScope)) {
                    throw new UnauthorizedSessionException("Token não possui o escopo exigido: " + requiredScope);
                }
            }

            // Sliding Expiration: renova o exp a cada requisição autenticada com sucesso
            claims.put("exp", now + sessionTtlSeconds);
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("alg", "dir+HS256");
            header.put("enc", "A256GCM");
            header.put("typ", "JWE+JWT");
            this.activeBearerToken = "Bearer " + buildEncryptedSignedToken(header, claims);
            this.activeClaims = claims;

            return claims;
        } catch (UnauthorizedSessionException e) {
            throw e;
        } catch (Exception e) {
            revokeSession();
            triggerSessionExpired();
            throw new UnauthorizedSessionException("Falha na validação criptográfica do Token JWE", e);
        }
    }

    public synchronized String getCurrentJti() {
        if (activeClaims == null) {
            return "NO-SESSION";
        }
        return String.valueOf(activeClaims.getOrDefault("jti", "UNKNOWN"));
    }

    public synchronized String getActiveBearerTokenMasked() {
        if (activeBearerToken == null) {
            return "Nenhum token ativo";
        }
        if (activeBearerToken.length() <= 36) {
            return activeBearerToken;
        }
        return activeBearerToken.substring(0, 24) + "..." + activeBearerToken.substring(activeBearerToken.length() - 16);
    }

    public synchronized String getActiveTokenFull() {
        return activeBearerToken != null ? activeBearerToken : "";
    }

    public synchronized String getFormattedExpiration() {
        if (activeClaims == null || !activeClaims.containsKey("exp")) {
            return "Expirado";
        }
        long exp = ((Number) activeClaims.get("exp")).longValue();
        return Instant.ofEpochSecond(exp)
                .atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss"));
    }

    public synchronized boolean isSessionActive() {
        if (activeBearerToken == null || activeClaims == null) {
            return false;
        }
        long now = Instant.now().getEpochSecond();
        long exp = ((Number) activeClaims.getOrDefault("exp", 0L)).longValue();
        return now <= exp;
    }

    public synchronized void revokeSession() {
        this.activeBearerToken = null;
        this.activeClaims = null;
    }

    public void setSessionTtlMinutes(int minutes) {
        if (minutes <= 0) {
            this.sessionTtlSeconds = 12 * 3600; // 12 horas ("Nunca" durante o expediente)
        } else {
            this.sessionTtlSeconds = minutes * 60L;
        }
    }

    public int getSessionTtlMinutes() {
        return (int) (this.sessionTtlSeconds / 60L);
    }

    public void setOnSessionExpiredCallback(Runnable callback) {
        this.onSessionExpiredCallback = callback;
    }

    private void triggerSessionExpired() {
        if (onSessionExpiredCallback != null) {
            onSessionExpiredCallback.run();
        }
    }
}
