package br.adv.agenda.security;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * Carregador centralizado de credenciais e chaves criptográficas.
 * Evita que senhas reais do cliente fiquem expostas no código-fonte versionado no Git.
 *
 * Ordem de resolução:
 * 1. Propriedades de Sistema JVM (-Dagenda.db.key / -Dagenda.access.key)
 * 2. Variáveis de Ambiente do Sistema Operacional (AGENDA_ADV_DB_KEY / AGENDA_ADV_ACCESS_KEY)
 * 3. Arquivo local não-versionado config/security.properties (ou no diretório da aplicação)
 * 4. Recurso local não-versionado /security.properties (embutido apenas na build local do executável)
 * 5. Chave padrão de desenvolvimento/teste (apenas para execução de testes unitários em CI)
 */
public final class AppSecretsConfig {

    private static final String DEFAULT_DEV_DB_KEY = "DEV_DEFAULT_DB_KEY_CHANGE_IN_PROD";
    private static final String DEFAULT_DEV_ACCESS_KEY = "DEV123";

    private static String cachedDbKey;
    private static String cachedAccessKey;

    private AppSecretsConfig() {}

    public static synchronized String getDbMasterPassword() {
        if (cachedDbKey == null) {
            loadSecrets();
        }
        return cachedDbKey;
    }

    public static synchronized String getAccessPassword() {
        if (cachedAccessKey == null) {
            loadSecrets();
        }
        return cachedAccessKey;
    }

    private static void loadSecrets() {
        Properties props = new Properties();

        // 1. Tenta carregar de recurso embutido na imagem do executável local (não commitado no Git)
        try (InputStream is = AppSecretsConfig.class.getResourceAsStream("/security.properties")) {
            if (is != null) {
                props.load(new java.io.InputStreamReader(is, StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }

        // 2. Tenta carregar de arquivo externo local config/security.properties
        File[] externalCandidates = {
                new File("config", "security.properties"),
                new File("security.properties"),
                new File("app", "security.properties")
        };
        for (File candidate : externalCandidates) {
            if (candidate.exists() && candidate.isFile()) {
                try (InputStream fis = new FileInputStream(candidate)) {
                    props.load(new java.io.InputStreamReader(fis, StandardCharsets.UTF_8));
                    break;
                } catch (Exception ignored) {
                }
            }
        }

        String dbKey = System.getProperty("agenda.db.key");
        if (dbKey == null || dbKey.isBlank()) {
            dbKey = System.getenv("AGENDA_ADV_DB_KEY");
        }
        if (dbKey == null || dbKey.isBlank()) {
            dbKey = props.getProperty("db.master.key");
        }
        if (dbKey == null || dbKey.isBlank()) {
            dbKey = DEFAULT_DEV_DB_KEY;
        }

        String accessKey = System.getProperty("agenda.access.key");
        if (accessKey == null || accessKey.isBlank()) {
            accessKey = System.getenv("AGENDA_ADV_ACCESS_KEY");
        }
        if (accessKey == null || accessKey.isBlank()) {
            accessKey = props.getProperty("app.access.key");
        }
        if (accessKey == null || accessKey.isBlank()) {
            accessKey = DEFAULT_DEV_ACCESS_KEY;
        }

        cachedDbKey = dbKey.trim();
        cachedAccessKey = accessKey.trim();
    }
}
