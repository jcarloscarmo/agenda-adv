package br.adv.agenda.service;

import br.adv.agenda.util.AppDiagnostics;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.function.DoubleConsumer;

/**
 * Serviço de Atualização do Sistema (Online via GitHub Releases e Offline via Pacote Local).
 * Prepara o aplicativo para receber novas versões futuramente preservando 100% do banco
 * de dados criptografado, colunas dinâmicas e configurações do cliente.
 */
public class UpdateService {

    public static final String CURRENT_VERSION = "1.0.1";
    public static final String GITHUB_REPO = "jcarloscarmo/agenda-adv";
    public static final String GITHUB_API_LATEST_RELEASE =
            "https://api.github.com/repos/" + GITHUB_REPO + "/releases/latest";

    private final BackupService backupService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public record ReleaseInfo(
            boolean updateAvailable,
            String currentVersion,
            String latestVersion,
            String releaseTitle,
            String releaseNotes,
            String assetDownloadUrl,
            String assetFileName,
            String htmlUrl
    ) {}

    public UpdateService(BackupService backupService) {
        this.backupService = backupService;
    }

    /**
     * Consulta a API de Releases do GitHub para verificar se há uma nova versão publicada.
     */
    public ReleaseInfo checkForUpdatesOnline() throws Exception {
        try {
            HttpURLConnection conn = (HttpURLConnection) URI.create(GITHUB_API_LATEST_RELEASE).toURL().openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "AgendaAdv-Desktop-Updater/" + CURRENT_VERSION);

            int status = conn.getResponseCode();
            if (status == 404) {
                return new ReleaseInfo(false, CURRENT_VERSION, CURRENT_VERSION,
                        "Nenhuma Release publicada ainda no repositório",
                        "Quando uma nova release for publicada no GitHub (" + GITHUB_REPO + "), ela aparecerá automaticamente aqui.",
                        null, null, "https://github.com/" + GITHUB_REPO + "/releases");
            }
            if (status != 200) {
                throw AppDiagnostics.illegalState("ERR-UPD-HTTP-01",
                        "Servidor GitHub (" + GITHUB_API_LATEST_RELEASE + ") retornou HTTP " + status, null);
            }

            try (InputStream is = conn.getInputStream()) {
                String json = new String(is.readAllBytes(), StandardCharsets.UTF_8);
                JsonNode root = objectMapper.readTree(json);

                String tagName = root.path("tag_name").asText(CURRENT_VERSION).replaceFirst("^[vV]", "").trim();
                String name = root.path("name").asText("Versão " + tagName);
                String body = root.path("body").asText("Sem notas de versão detalhadas.");
                String htmlUrl = root.path("html_url").asText("https://github.com/" + GITHUB_REPO + "/releases");

                String downloadUrl = null;
                String fileName = null;
                JsonNode assets = root.path("assets");
                if (assets.isArray()) {
                    for (JsonNode asset : assets) {
                        String aName = asset.path("name").asText("");
                        if (aName.endsWith(".jar") || aName.endsWith(".exe") || aName.endsWith(".zip") || aName.endsWith(".msi")) {
                            downloadUrl = asset.path("browser_download_url").asText(null);
                            fileName = aName;
                            break;
                        }
                    }
                }

                boolean newer = isNewerVersion(CURRENT_VERSION, tagName);
                return new ReleaseInfo(newer, CURRENT_VERSION, tagName, name, body, downloadUrl, fileName, htmlUrl);
            }
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-UPD-CHECK-02",
                    "Falha de conexão ou leitura ao consultar releases no GitHub (" + GITHUB_REPO + ")", e);
        }
    }

    /**
     * Baixa o pacote de atualização da Release do GitHub com callback de progresso (0.0 a 1.0)
     * após realizar um backup criptografado preventivo do banco de dados.
     */
    public Path downloadReleaseAsset(ReleaseInfo info, DoubleConsumer progressCallback) throws Exception {
        if (info.assetDownloadUrl() == null || info.assetDownloadUrl().isBlank()) {
            throw AppDiagnostics.illegalArg("ERR-UPD-NOASSET-03",
                    "A release v" + info.latestVersion() + " não possui um arquivo binário anexado para download", null);
        }

        try {
            // 1. Faz backup criptografado preventivo antes de qualquer atualização
            backupService.createEncryptedBackup("pre_atualizacao_v" + info.latestVersion());

            Path updatesDir = br.adv.agenda.Launcher.resolveWritableAppDataDirectory().resolve("updates").toAbsolutePath();
            Files.createDirectories(updatesDir);
            String targetName = info.assetFileName() != null ? info.assetFileName() : ("AgendaAdv-update-" + info.latestVersion() + ".jar");
            Path targetFile = updatesDir.resolve(targetName);

            HttpURLConnection conn = (HttpURLConnection) URI.create(info.assetDownloadUrl()).toURL().openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "AgendaAdv-Desktop-Updater/" + CURRENT_VERSION);

            long totalBytes = conn.getContentLengthLong();
            try (InputStream is = conn.getInputStream();
                 FileOutputStream fos = new FileOutputStream(targetFile.toFile())) {
                byte[] buffer = new byte[16384];
                long downloaded = 0;
                int read;
                while ((read = is.read(buffer)) != -1) {
                    fos.write(buffer, 0, read);
                    downloaded += read;
                    if (progressCallback != null && totalBytes > 0) {
                        progressCallback.accept(Math.min(1.0, (double) downloaded / totalBytes));
                    }
                }
            }

            if (progressCallback != null) {
                progressCallback.accept(1.0);
            }

            // Se o pacote baixado for um .jar, já prepara o script de substituição ou copia para a pasta de atualização
            applyDownloadedUpdateIfPossible(targetFile);
            return targetFile;
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-UPD-DOWNLOAD-04",
                    "Falha ao baixar pacote de atualização v" + info.latestVersion() + " de '" + info.assetDownloadUrl() + "'", e);
        }
    }

    /**
     * Permite aplicar um arquivo de atualização (.jar) recebido offline (ex: via WhatsApp / Pendrive),
     * gerando backup criptografado antes da aplicação.
     */
    public Path applyLocalOfflineUpdatePackage(File updatePackageFile) throws Exception {
        if (updatePackageFile == null || !updatePackageFile.exists()) {
            throw AppDiagnostics.illegalArg("ERR-UPD-LOCALFILE-05",
                    "Arquivo de atualização local inválido ou não encontrado", null);
        }
        try {
            backupService.createEncryptedBackup("pre_atualizacao_local");

            Path updatesDir = br.adv.agenda.Launcher.resolveWritableAppDataDirectory().resolve("updates").toAbsolutePath();
            Files.createDirectories(updatesDir);
            Path staged = updatesDir.resolve(updatePackageFile.getName());
            Files.copy(updatePackageFile.toPath(), staged, StandardCopyOption.REPLACE_EXISTING);

            applyDownloadedUpdateIfPossible(staged);
            return staged;
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-UPD-LOCALAPPLY-06",
                    "Falha ao aplicar pacote de atualização local '" + updatePackageFile.getName() + "'", e);
        }
    }

    private void applyDownloadedUpdateIfPossible(Path downloadedFile) {
        try {
            br.adv.agenda.Launcher.ensureJpackageWinNoRestartConfig();
            if (downloadedFile.getFileName().toString().endsWith(".jar")) {
                // Gera um script auxiliar aplicar_atualizacao.bat para substituir o jar da imagem com segurança
                // preservando integralmente a pasta data/ (agenda_adv.db) e backups/
                Path appRoot = br.adv.agenda.Launcher.resolveAppRootDirectory();
                Path scriptPath = appRoot.resolve("aplicar_atualizacao.bat").toAbsolutePath();
                String script = "@echo off\r\n"
                        + "chcp 65001 >nul\r\n"
                        + "echo =========================================================\r\n"
                        + "echo   Aplicando atualizacao do AgendaAdv (Banco preservado)\r\n"
                        + "echo =========================================================\r\n"
                        + "timeout /t 2 /nobreak >nul\r\n"
                        + "taskkill /F /IM AgendaAdv.exe >nul 2>&1\r\n"
                        + "timeout /t 1 /nobreak >nul\r\n"
                        + "if exist \"" + appRoot.resolve("app").resolve("agenda-adv-javafx-1.0.0.jar").toAbsolutePath() + "\" (\r\n"
                        + "  copy /Y \"" + downloadedFile.toAbsolutePath() + "\" \"" + appRoot.resolve("app").resolve("agenda-adv-javafx-1.0.0.jar").toAbsolutePath() + "\" >nul\r\n"
                        + ")\r\n"
                        + "if exist \"AgendaAdv\\app\\agenda-adv-javafx-1.0.0.jar\" (\r\n"
                        + "  copy /Y \"" + downloadedFile.toAbsolutePath() + "\" \"AgendaAdv\\app\\agenda-adv-javafx-1.0.0.jar\" >nul\r\n"
                        + ")\r\n"
                        + "if exist \"app\\agenda-adv-javafx-1.0.0.jar\" (\r\n"
                        + "  copy /Y \"" + downloadedFile.toAbsolutePath() + "\" \"app\\agenda-adv-javafx-1.0.0.jar\" >nul\r\n"
                        + ")\r\n"
                        + "echo Atualizacao concluida com sucesso! Reiniciando AgendaAdv...\r\n"
                        + "if exist \"" + appRoot.resolve("AgendaAdv.exe").toAbsolutePath() + "\" (\r\n"
                        + "  start \"\" /D \"" + appRoot.toAbsolutePath() + "\" \"" + appRoot.resolve("AgendaAdv.exe").toAbsolutePath() + "\"\r\n"
                        + ")\r\n";
                Files.writeString(scriptPath, script, StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Dispara o script aplicar_atualizacao.bat em processo separado para substituir o JAR
     * assim que a aplicação encerrar, preservando 100% do banco de dados SQLite.
     */
    public boolean launchPendingUpdateScript() {
        try {
            Path appRoot = br.adv.agenda.Launcher.resolveAppRootDirectory();
            Path scriptPath = appRoot.resolve("aplicar_atualizacao.bat").toAbsolutePath();
            if (!Files.exists(scriptPath)) {
                scriptPath = Paths.get("aplicar_atualizacao.bat").toAbsolutePath();
            }
            if (Files.exists(scriptPath)) {
                new ProcessBuilder("cmd.exe", "/c", "start", "\"\"", "/MIN", scriptPath.toString())
                        .directory(appRoot.toFile())
                        .start();
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public static boolean isNewerVersion(String current, String remote) {
        try {
            String[] cParts = current.replaceFirst("^[vV]", "").split("[.-]");
            String[] rParts = remote.replaceFirst("^[vV]", "").split("[.-]");
            int len = Math.max(cParts.length, rParts.length);
            for (int i = 0; i < len; i++) {
                int cVal = i < cParts.length ? Integer.parseInt(cParts[i].replaceAll("\\D", "0")) : 0;
                int rVal = i < rParts.length ? Integer.parseInt(rParts[i].replaceAll("\\D", "0")) : 0;
                if (rVal > cVal) return true;
                if (rVal < cVal) return false;
            }
        } catch (Exception ignored) {
        }
        return false;
    }
}
