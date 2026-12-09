package br.adv.agenda;

import br.adv.agenda.util.AppDiagnostics;
import javafx.application.Application;

import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Classe Launcher para inicialização de Fat JAR / Executável Windows (MSI / App-Image)
 * sem restrição de módulo JavaFX.
 *
 * Aplica:
 * 1. Cache fixo e determinístico da DLL nativa do SQLite/SQLCipher (sqlitejdbc.dll) e JavaFX,
 *    evitando extração de novas DLLs com UUID aleatório a cada abertura e bloqueios de antivírus.
 * 2. Blindagem completa de 'win.norestart=true' em todos os arquivos AgendaAdv.cfg possíveis
 *    (pasta app/, %LOCALAPPDATA%\AgendaAdv e %APPDATA%\AgendaAdv), eliminando o bug Win32
 *    'GetMessage() failed. System error [1400] (O identificador da janela é inválido)' do jpackage.
 */
public class Launcher {

    private static final String SQLITE_WIN64_RES = "/org/sqlite/native/Windows/x86_64/sqlitejdbc.dll";
    private static final String SQLITE_DLL_NAME = "sqlitejdbc.dll";

    public static void main(String[] args) {
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) ->
                AppDiagnostics.logError("ERR-THREAD-UNCAUGHT-99",
                        "Exceção não capturada na thread '" + thread.getName() + "'", throwable));
        try {
            ensureJpackageWinNoRestartConfig();
            configureLocalNativeCacheDirs();
            Application.launch(AgendaAdvApp.class, args);
        } catch (Throwable t) {
            AppDiagnostics.logError("ERR-LAUNCH-BOOT-01",
                    "Falha fatal na inicialização ou execução do motor principal AgendaAdv", t);
            throw t;
        }
    }

    /**
     * Mantém as DLLs nativas do JavaFX e SQLite/SQLCipher dentro de diretório local gravável
     * com nome fixo (sqlitejdbc.dll via org.sqlite.lib.path + org.sqlite.lib.name),
     * impedindo que o SQLiteJDBCLoader extraia uma nova DLL temporária a cada inicialização.
     */
    public static void configureLocalNativeCacheDirs() {
        try {
            Path writableRoot = resolveWritableAppDataDirectory();
            Path nativeCache = writableRoot.resolve("data").resolve(".native-cache").toAbsolutePath();
            Files.createDirectories(nativeCache);

            if (System.getProperty("org.sqlite.tmpdir") == null) {
                System.setProperty("org.sqlite.tmpdir", nativeCache.toString());
            }

            // Pré-extrai sqlitejdbc.dll com nome fixo uma única vez para evitar criação de DLLs UUID a cada boot
            Path fixedSqliteDll = nativeCache.resolve(SQLITE_DLL_NAME);
            String osName = System.getProperty("os.name", "").toLowerCase();
            if (osName.contains("win")) {
                try (InputStream is = Launcher.class.getResourceAsStream(SQLITE_WIN64_RES)) {
                    if (is != null) {
                        byte[] dllBytes = is.readAllBytes();
                        boolean needsWrite = !Files.exists(fixedSqliteDll)
                                || Files.size(fixedSqliteDll) != dllBytes.length;
                        if (needsWrite) {
                            Files.write(fixedSqliteDll, dllBytes);
                        }
                        if (Files.exists(fixedSqliteDll)) {
                            System.setProperty("org.sqlite.lib.path", nativeCache.toString());
                            System.setProperty("org.sqlite.lib.name", SQLITE_DLL_NAME);
                        }
                    }
                } catch (Exception e) {
                    AppDiagnostics.logWarning("ERR-LAUNCH-SQLITEDLL-02",
                            "Não foi possível pré-extrair sqlitejdbc.dll fixa em '" + fixedSqliteDll + "' (usando extração padrão do driver)", e);
                }
            }

            // Remove DLLs antigas com UUID acumuladas em execuções anteriores
            cleanupOldUuidSqliteDlls(nativeCache);

            if (System.getProperty("javafx.cachedir") == null) {
                Path jfxCache = nativeCache.resolve("javafx");
                Files.createDirectories(jfxCache);
                System.setProperty("javafx.cachedir", jfxCache.toString());
            }
        } catch (Exception e) {
            AppDiagnostics.logWarning("ERR-LAUNCH-NATIVECACHE-03",
                    "Falha ao configurar diretórios de cache nativo local (.native-cache)", e);
        }
    }

    private static void cleanupOldUuidSqliteDlls(Path nativeCache) {
        try (Stream<Path> stream = Files.list(nativeCache)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString();
                        return name.startsWith("sqlite-") && (name.endsWith(".dll") || name.endsWith(".lck"));
                    })
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                        }
                    });
        } catch (Exception ignored) {
        }
    }

    /**
     * Garante que todos os arquivos AgendaAdv.cfg candidatos contenham 'win.norestart=true'
     * na seção [Application], impedindo que o WinLauncher.cpp do jpackage crie processo pai
     * com janela oculta STATIC e loop GetMessage() (System error [1400]).
     */
    public static void ensureJpackageWinNoRestartConfig() {
        try {
            Path appRoot = resolveAppRootDirectory();
            Set<Path> candidates = new LinkedHashSet<>();
            candidates.add(appRoot.resolve("app").resolve("AgendaAdv.cfg"));
            candidates.add(appRoot.resolve("AgendaAdv.cfg"));
            candidates.add(Paths.get("app", "AgendaAdv.cfg").toAbsolutePath());
            candidates.add(Paths.get("AgendaAdv", "app", "AgendaAdv.cfg").toAbsolutePath());

            String localAppData = System.getenv("LOCALAPPDATA");
            if (localAppData != null && !localAppData.isBlank()) {
                Path lad = Paths.get(localAppData, "AgendaAdv");
                candidates.add(lad.resolve("AgendaAdv.cfg"));
                candidates.add(lad.resolve("app").resolve("AgendaAdv.cfg"));
            }
            String appData = System.getenv("APPDATA");
            if (appData != null && !appData.isBlank()) {
                Path ad = Paths.get(appData, "AgendaAdv");
                candidates.add(ad.resolve("AgendaAdv.cfg"));
                candidates.add(ad.resolve("app").resolve("AgendaAdv.cfg"));
            }

            for (Path cfg : candidates) {
                if (Files.exists(cfg) && Files.isRegularFile(cfg)) {
                    patchCfgWithWinNoRestart(cfg);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void patchCfgWithWinNoRestart(Path cfgPath) {
        try {
            List<String> lines = Files.readAllLines(cfgPath, StandardCharsets.UTF_8);
            for (String line : lines) {
                if (line.trim().equalsIgnoreCase("win.norestart=true")) {
                    return;
                }
            }
            List<String> updated = new ArrayList<>();
            boolean inserted = false;
            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.startsWith("win.norestart=")) {
                    if (!inserted) {
                        updated.add("win.norestart=true");
                        inserted = true;
                    }
                    continue;
                }
                updated.add(line);
                if (!inserted && trimmed.equalsIgnoreCase("[Application]")) {
                    updated.add("win.norestart=true");
                    inserted = true;
                }
            }
            if (!inserted) {
                updated.add("win.norestart=true");
            }
            Files.write(cfgPath, updated, StandardCharsets.UTF_8);
        } catch (Exception e) {
            AppDiagnostics.logWarning("ERR-LAUNCH-CFG-04",
                    "Não foi possível gravar win.norestart=true no arquivo de configuração '" + cfgPath + "'", e);
        }
    }

    /**
     * Resolve o diretório raiz onde o aplicativo está instalado (ex: pasta que contém AgendaAdv.exe e app/).
     * Funciona tanto quando iniciado via AgendaAdv.exe (jpackage.app-path) quanto via javaw.exe -jar (CodeSource).
     */
    public static Path resolveAppRootDirectory() {
        try {
            String appPathProp = System.getProperty("jpackage.app-path");
            if (appPathProp != null && !appPathProp.isBlank()) {
                Path exePath = Paths.get(appPathProp).toAbsolutePath();
                if (exePath.getParent() != null) {
                    return exePath.getParent();
                }
            }
        } catch (Exception ignored) {
        }

        try {
            if (Launcher.class.getProtectionDomain() != null
                    && Launcher.class.getProtectionDomain().getCodeSource() != null
                    && Launcher.class.getProtectionDomain().getCodeSource().getLocation() != null) {
                URI uri = Launcher.class.getProtectionDomain().getCodeSource().getLocation().toURI();
                Path codePath = Paths.get(uri).toAbsolutePath();
                Path dir = Files.isDirectory(codePath) ? codePath : codePath.getParent();
                if (dir != null) {
                    if (dir.getFileName() != null
                            && "app".equalsIgnoreCase(dir.getFileName().toString())
                            && dir.getParent() != null) {
                        return dir.getParent();
                    }
                    if (dir.getFileName() != null
                            && "target".equalsIgnoreCase(dir.getFileName().toString())
                            && dir.getParent() != null) {
                        return dir.getParent();
                    }
                }
            }
        } catch (Exception ignored) {
        }

        Path cwd = Paths.get("").toAbsolutePath();
        if (Files.exists(cwd.resolve("AgendaAdv").resolve("AgendaAdv.exe"))
                && !Files.exists(cwd.resolve("data").resolve("agenda_adv.db"))) {
            return cwd.resolve("AgendaAdv");
        }
        return cwd;
    }

    /**
     * Retorna o diretório raiz gravável para dados do aplicativo (data/, backups/, updates/).
     * Se o app estiver instalado em pasta com permissão de escrita (ex: %LOCALAPPDATA%\AgendaAdv ou pasta portátil),
     * usa o próprio diretório da aplicação. Caso esteja em pasta restrita do sistema (ex: C:\Program Files\AgendaAdv),
     * utiliza %LOCALAPPDATA%\AgendaAdv automaticamente para evitar erros de permissão do Windows.
     */
    public static Path resolveWritableAppDataDirectory() {
        Path appRoot = resolveAppRootDirectory();
        if (isDirectoryWritable(appRoot)) {
            return appRoot;
        }
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null && !localAppData.isBlank()) {
            Path userAppDir = Paths.get(localAppData, "AgendaAdv").toAbsolutePath();
            try {
                Files.createDirectories(userAppDir);
                return userAppDir;
            } catch (Exception ignored) {
            }
        }
        return appRoot;
    }

    public static boolean isDirectoryWritable(Path dir) {
        if (dir == null) {
            return false;
        }
        try {
            Files.createDirectories(dir);
            Path probeDir = dir.resolve("data");
            Files.createDirectories(probeDir);
            Path probeFile = probeDir.resolve(".write_probe_" + ProcessHandle.current().pid());
            Files.writeString(probeFile, "ok", StandardCharsets.UTF_8);
            Files.deleteIfExists(probeFile);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
