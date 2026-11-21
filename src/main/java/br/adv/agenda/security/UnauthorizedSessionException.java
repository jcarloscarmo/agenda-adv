package br.adv.agenda.security;

/**
 * Exceção lançada pelo TokenValidationInterceptor quando o Token JWE/JWT
 * está ausente, expirado, revogado ou com assinatura inválida (padrão 401/403 Spring Security).
 */
public class UnauthorizedSessionException extends RuntimeException {
    public UnauthorizedSessionException(String message) {
        super(message);
    }

    public UnauthorizedSessionException(String message, Throwable cause) {
        super(message, cause);
    }
}
