package br.adv.agenda.util;

import javafx.scene.image.Image;
import javafx.stage.Stage;
import javazoom.jl.player.Player;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;

/**
 * Utilitário responsável por:
 * 1. Tocar o som de notificação MP3 (dragon-studio-new-notification-3-398649.mp3) em thread assíncrona.
 * 2. Aplicar o ícone de identidade visual do software (Balança da Justiça) em todas as janelas JavaFX
 *    sem inicializar a fila de eventos Win32 do AWT (evitando conflito de HWND com o Glass do JavaFX).
 */
public final class SoundAndIconHelper {

    private static final String ROOT_MP3_NAME = "dragon-studio-new-notification-3-398649.mp3";
    private static final String CLASSPATH_MP3 = "/sounds/notification.mp3";
    private static final String CLASSPATH_ICON = "/icons/app_icon.png";

    private static Image cachedFxIcon;

    private SoundAndIconHelper() {}

    /**
     * Reproduz o som MP3 de notificação em background.
     */
    public static void playNotificationSound() {
        Thread audioThread = new Thread(() -> {
            File externalMp3 = new File(ROOT_MP3_NAME);
            if (externalMp3.exists() && externalMp3.isFile()) {
                try (InputStream fis = new BufferedInputStream(new FileInputStream(externalMp3))) {
                    Player player = new Player(fis);
                    player.play();
                    return;
                } catch (Exception ignored) {
                }
            }
            try (InputStream ris = SoundAndIconHelper.class.getResourceAsStream(CLASSPATH_MP3)) {
                if (ris != null) {
                    Player player = new Player(new BufferedInputStream(ris));
                    player.play();
                    return;
                }
            } catch (Exception ignored) {
            }
        }, "AgendaAdv-Notification-Audio");
        audioThread.setDaemon(true);
        audioThread.start();
    }

    /**
     * Aplica o ícone oficial do AgendaAdv na janela JavaFX.
     */
    public static void applyAppIcon(Stage stage) {
        if (stage == null) {
            return;
        }
        try {
            if (cachedFxIcon == null) {
                try (InputStream is = SoundAndIconHelper.class.getResourceAsStream(CLASSPATH_ICON)) {
                    if (is != null) {
                        cachedFxIcon = new Image(is);
                    }
                }
            }
            if (cachedFxIcon != null && !stage.getIcons().contains(cachedFxIcon)) {
                stage.getIcons().add(cachedFxIcon);
            }
        } catch (Exception ignored) {
        }
    }
}
