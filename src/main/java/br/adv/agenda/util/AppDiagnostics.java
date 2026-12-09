package br.adv.agenda.util;

import br.adv.agenda.Launcher;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Central de Diagnóstico, Denominação de Códigos de Exceção e Registro Persistente de Erros.
 *
 * Garante que nenhuma exceção retorne mensagem genérica ou seja silenciosamente engolida:
 * - Cada ponto de falha do sistema possui um código único denominado (ex: [ERR-DB-INIT-01], [ERR-CLI-UPDATE-05]).
 * - A mensagem de erro sempre concatena: Código Denominado + Etapa/Operação + Exceção Original + Causa Raiz (Root Cause).
 * - Todo erro ou aviso é gravado automaticamente em 'data/logs/agenda_adv_erros.log' com stacktrace completo.
 */
public final class AppDiagnostics {

    private static final DateTimeFormatter LOG_TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static volatile Path cachedLogFilePath;

    private AppDiagnostics() {}

    /**
     * Retorna o caminho do arquivo de log persistente de erros do sistema.
     */
    public static Path getErrorLogFilePath() {
        if (cachedLogFilePath != null) {
            return cachedLogFilePath;
        }
        try {
            Path root = Launcher.resolveWritableAppDataDirectory();
            Path logsDir = root.resolve("data").resolve("logs").toAbsolutePath();
            Files.createDirectories(logsDir);
            cachedLogFilePath = logsDir.resolve("agenda_adv_erros.log");
            return cachedLogFilePath;
        } catch (Exception e) {
            return Path.of("agenda_adv_erros.log").toAbsolutePath();
        }
    }

    /**
     * Formata uma mensagem de erro denominada incluindo o código da etapa, a descrição da operação e a cadeia de causas.
     */
    public static String formatError(String errorCode, String operationDescription, Throwable cause) {
        String codePrefix = (errorCode != null && !errorCode.isBlank())
                ? (errorCode.startsWith("[") ? errorCode : "[" + errorCode + "]")
                : "[ERR-GERAL-00]";
        String desc = (operationDescription != null && !operationDescription.isBlank())
                ? operationDescription.trim()
                : "Falha na operação do sistema";

        if (cause == null) {
            return codePrefix + " " + desc;
        }

        // Se a própria mensagem da causa já começa com um código [ERR-...], preserva sem duplicar o mesmo código
        String directMsg = cause.getMessage() != null ? cause.getMessage().trim() : "";
        String directClass = cause.getClass().getSimpleName();
        Throwable root = extractRootCause(cause);
        String rootClass = root.getClass().getSimpleName();
        String rootMsg = root.getMessage() != null ? root.getMessage().trim() : "(sem mensagem detalhada na causa raiz)";

        StringBuilder sb = new StringBuilder();
        sb.append(codePrefix).append(" ").append(desc);

        if (!directMsg.isEmpty()) {
            if (directMsg.contains(codePrefix)) {
                sb.append(" -> ").append(directMsg);
            } else {
                sb.append(" | Detalhe (").append(directClass).append("): ").append(directMsg);
            }
        } else {
            sb.append(" | Exceção: ").append(directClass);
        }

        if (root != cause) {
            String rootSummary = rootClass + ": " + rootMsg;
            if (!directMsg.contains(rootMsg)) {
                sb.append(" | Causa Raiz (").append(rootSummary).append(")");
            }
        }
        return sb.toString();
    }

    /**
     * Registra o erro no arquivo 'data/logs/agenda_adv_erros.log' e retorna uma IllegalStateException denominada.
     */
    public static IllegalStateException illegalState(String errorCode, String operationDescription, Throwable cause) {
        String formatted = formatError(errorCode, operationDescription, cause);
        logToFile("ERROR", errorCode, formatted, cause);
        return new IllegalStateException(formatted, cause);
    }

    /**
     * Registra o erro no arquivo 'data/logs/agenda_adv_erros.log' e retorna uma IllegalArgumentException denominada.
     */
    public static IllegalArgumentException illegalArg(String errorCode, String operationDescription, Throwable cause) {
        String formatted = formatError(errorCode, operationDescription, cause);
        logToFile("WARN", errorCode, formatted, cause);
        if (cause != null) {
            return new IllegalArgumentException(formatted, cause);
        }
        return new IllegalArgumentException(formatted);
    }

    /**
     * Registra o erro de segurança/criptografia no log e retorna uma SecurityException denominada.
     */
    public static SecurityException securityError(String errorCode, String operationDescription, Throwable cause) {
        String formatted = formatError(errorCode, operationDescription, cause);
        logToFile("SECURITY_ERROR", errorCode, formatted, cause);
        return new SecurityException(formatted, cause);
    }

    /**
     * Registra um aviso ou falha não-fatal com código denominado no arquivo de log e no stderr.
     */
    public static void logWarning(String errorCode, String operationDescription, Throwable cause) {
        String formatted = formatError(errorCode, operationDescription, cause);
        System.err.println(formatted);
        logToFile("WARN", errorCode, formatted, cause);
    }

    /**
     * Registra um erro diretamente no arquivo de log com código denominado.
     */
    public static void logError(String errorCode, String operationDescription, Throwable cause) {
        String formatted = formatError(errorCode, operationDescription, cause);
        System.err.println(formatted);
        logToFile("ERROR", errorCode, formatted, cause);
    }

    /**
     * Extrai a causa raiz (o último Throwable da pilha getCause()).
     */
    public static Throwable extractRootCause(Throwable t) {
        if (t == null) {
            return null;
        }
        Throwable curr = t;
        int depth = 0;
        while (curr.getCause() != null && curr.getCause() != curr && depth < 25) {
            curr = curr.getCause();
            depth++;
        }
        return curr;
    }

    /**
     * Monta um relatório técnico completo para exibição no diálogo de erro e cópia para a área de transferência.
     */
    public static String buildFullTechnicalReport(String errorCode, String contextTitle, Throwable ex) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== DIAGNÓSTICO DE ERRO AGENDAADV ===\n");
        sb.append("Data/Hora: ").append(LocalDateTime.now().format(LOG_TS_FMT)).append("\n");
        sb.append("Código de Origem: ").append(errorCode != null ? errorCode : "ERR-NAO-ESPECIFICADO").append("\n");
        sb.append("Operação: ").append(contextTitle != null ? contextTitle : "Operação na Interface").append("\n");
        sb.append("Sistema Operacional: ").append(System.getProperty("os.name")).append(" (")
                .append(System.getProperty("os.arch")).append(")\n");
        sb.append("Java Runtime: ").append(System.getProperty("java.version")).append("\n");
        sb.append("Arquivo de Log: ").append(getErrorLogFilePath()).append("\n\n");

        if (ex != null) {
            sb.append("--- MENSAGEM DENOMINADA ---\n");
            sb.append(ex.getMessage() != null ? ex.getMessage() : ex.getClass().getName()).append("\n\n");

            Throwable root = extractRootCause(ex);
            if (root != null) {
                sb.append("--- CAUSA RAIZ (ROOT CAUSE) ---\n");
                sb.append(root.getClass().getName()).append(": ")
                        .append(root.getMessage() != null ? root.getMessage() : "(sem mensagem)").append("\n\n");
            }

            sb.append("--- PILHA DE EXECUÇÃO (STACK TRACE) ---\n");
            StringWriter sw = new StringWriter();
            ex.printStackTrace(new PrintWriter(sw));
            sb.append(sw);
        }
        return sb.toString();
    }

    private static synchronized void logToFile(String level, String errorCode, String formattedMessage, Throwable cause) {
        try {
            Path logFile = getErrorLogFilePath();
            StringBuilder entry = new StringBuilder();
            entry.append("================================================================================\n");
            entry.append("[").append(LocalDateTime.now().format(LOG_TS_FMT)).append("] [").append(level).append("] ")
                    .append(formattedMessage).append("\n");
            if (cause != null) {
                StringWriter sw = new StringWriter();
                cause.printStackTrace(new PrintWriter(sw));
                entry.append(sw).append("\n");
            }
            Files.writeString(
                    logFile,
                    entry.toString(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND
            );
        } catch (Exception ignored) {
        }
    }
}
