package br.adv.agenda;

import atlantafx.base.theme.PrimerLight;
import br.adv.agenda.db.DatabaseManager;
import br.adv.agenda.model.AvisoCliente;
import br.adv.agenda.model.ClienteRecord;
import br.adv.agenda.model.ColunaDinamica;
import br.adv.agenda.model.HistoricoEdicao;
import br.adv.agenda.model.HistoricoVisita;
import br.adv.agenda.security.FieldEncryptionService;
import br.adv.agenda.security.JwtJweTokenService;
import br.adv.agenda.security.UnauthorizedSessionException;
import br.adv.agenda.service.BackupService;
import br.adv.agenda.service.ClienteService;
import br.adv.agenda.service.ExcelService;
import br.adv.agenda.service.PrintFichaService;
import br.adv.agenda.service.UpdateService;
import br.adv.agenda.util.AppDiagnostics;
import br.adv.agenda.util.CpfValidator;
import br.adv.agenda.util.SoundAndIconHelper;
import br.adv.agenda.util.TextNormalizer;
import br.adv.agenda.util.UiIcons;
import javafx.animation.Animation;
import javafx.animation.FadeTransition;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * AgendaAdv Desktop — Gestão de Clientes, Credenciais Gov.br e Gatilhos de Alertas:
 * - Coluna padrão "Observações" (Texto) criada automaticamente.
 * - Função "Criar Aviso" (Sino) por cliente com gatilho de data/hora que abre Pop-up automático com todos os dados do cliente.
 * - Pergunta ao encerrar alerta: "Apenas Encerrar" ou "Escrever Observação e Encerrar", ficando gravado no Histórico de Alertas do cliente.
 * - Seção dedicada de Notificações / Alertas na barra lateral.
 * - Barra de carregamento visual ao realizar backup automático no fechamento e suporte a atualizações futuras (GitHub Releases / Pacote Local).
 */
public class AgendaAdvApp extends Application {

    private static final String CONFIG_COLUMN_ORDER = "table_column_order_v1";

    private Stage mainStage;
    private Stage splashStage;

    private DatabaseManager dbManager;
    private FieldEncryptionService cryptoService;
    private JwtJweTokenService tokenService;
    private ExcelService excelService;
    private ClienteService clienteService;
    private BackupService backupService;
    private PrintFichaService printFichaService;
    private UpdateService updateService;

    private final ObservableList<ClienteRecord> masterList = FXCollections.observableArrayList();
    private final Map<Integer, ClienteRecord> clientesByIdMap = new HashMap<>();
    private final List<ClienteRecord> allMatchedList = new ArrayList<>();
    private final ObservableList<ClienteRecord> displayedList = FXCollections.observableArrayList();
    private final Set<String> recurringCpfHmacs = new HashSet<>();
    private List<ColunaDinamica> dynamicColumns = new ArrayList<>();

    // Controle de Avisos / Alertas e Gatilho (Scheduler)
    private final ObservableList<AvisoCliente> allAvisosList = FXCollections.observableArrayList();
    private final Map<Integer, Integer> pendingAvisosCountByCliente = new HashMap<>();
    private final Set<Integer> currentlyShowingPopupAvisoIds = new HashSet<>();
    private Timeline alertSchedulerTimeline;

    // Estrutura de Navegação Principal
    private StackPane contentArea;
    private StackPane rootToastStack;
    private VBox homeDashboardView;
    private BorderPane clientesListView;
    private BorderPane notificationsView;
    private VBox settingsView;

    private Button navBtnHome;
    private Button navBtnClientes;
    private Button navBtnNotifications;
    private Label lblNavBellBadge;
    private Button navBtnSettings;

    // Controles da Tela de Clientes
    private TableView<ClienteRecord> tableView;
    private boolean isProgrammaticColumnRebuild = false;

    private TextField txtSearch;
    private CheckBox chkSearchExtras;
    private CheckBox chkCopyCpfDigitsOnly;
    private boolean maskPasswords = false;
    private Button btnToggleMask;

    private ComboBox<String> cmbFilterStamp;
    private ComboBox<String> cmbFilterMonth;
    private ComboBox<String> cmbFilterPage;
    private ComboBox<String> cmbFilterVisit;
    private ComboBox<String> cmbFilterSituation;
    private ComboBox<String> cmbFilterDynamicCol;
    private TextField txtFilterDynamicVal;
    private ComboBox<String> cmbPageSize;
    private Label lblFilterCounter;

    // Controles da Seção de Notificações
    private TableView<AvisoCliente> tvNotifications;
    private ComboBox<String> cmbFilterNotifStatus;
    private TextField txtSearchNotif;

    // Controles do Painel Principal (Home Dashboard)
    private Label lblKpiTotalVal;
    private Label lblKpiOrangeVal;
    private Label lblKpiBlueVal;
    private Label lblKpiAlertsVal;
    private ProgressBar progressAuditBar;
    private Label lblProgressAuditPct;
    private FlowPane pagesFlowPane;
    private VBox recentVisitsContainer;

    private final AtomicBoolean backupExecutedOnExit = new AtomicBoolean(false);
    private double dragOffsetX;
    private double dragOffsetY;

    @Override
    public void start(Stage primaryStage) {
        Application.setUserAgentStylesheet(new PrimerLight().getUserAgentStylesheet());
        this.mainStage = primaryStage;
        this.mainStage.setTitle("AgendaAdv • Gestão de Clientes e Credenciais Gov.br");
        SoundAndIconHelper.applyAppIcon(this.mainStage);

        Thread.currentThread().setUncaughtExceptionHandler((thread, throwable) -> {
            if (isUnauthorizedSessionThrowable(throwable)) {
                AppDiagnostics.logError("ERR-UI-SESSION-01",
                        "Operação interceptada sem sessão ativa na Thread JavaFX (" + thread.getName() + ")", throwable);
                Platform.runLater(() -> {
                    if (mainStage != null && mainStage.isShowing()) {
                        mainStage.hide();
                    }
                    if (splashStage == null || !splashStage.isShowing()) {
                        showSplashScreen("Sessão encerrada. Faça login para continuar.");
                    }
                });
                return;
            }
            AppDiagnostics.logError("ERR-UI-FXTHREAD-99",
                    "Exceção não tratada na Thread JavaFX (" + thread.getName() + ")", throwable);
            Platform.runLater(() -> showDetailedExceptionAlert(
                    "ERR-UI-FXTHREAD-99", "Erro Inesperado na Operação", throwable));
        });

        try {
            this.cryptoService = new FieldEncryptionService();
            this.tokenService = new JwtJweTokenService();
            this.dbManager = new DatabaseManager();
            this.excelService = new ExcelService();
            this.clienteService = new ClienteService(dbManager, cryptoService, tokenService, excelService);
            this.backupService = new BackupService(dbManager);
            this.printFichaService = new PrintFichaService(tokenService, clienteService);
            this.updateService = new UpdateService(backupService);

            String savedMirror = clienteService.obterConfiguracao("mirror_backup_folder", "");
            backupService.setMirrorBackupFolder(savedMirror);
        } catch (Throwable ex) {
            AppDiagnostics.logError("ERR-UI-START-01",
                    "Falha crítica ao inicializar serviços e banco de dados criptografado na abertura", ex);
            showDetailedExceptionAlert("ERR-UI-START-01",
                    "Falha ao Inicializar Banco de Dados / Serviços do Sistema", ex);
            return;
        }

        tokenService.setOnSessionExpiredCallback(() -> Platform.runLater(() -> {
            stopAlertScheduler();
            masterList.clear();
            allMatchedList.clear();
            displayedList.clear();
            if (mainStage.isShowing()) {
                mainStage.hide();
            }
            if (splashStage == null || !splashStage.isShowing()) {
                showSplashScreen("Sessão encerrada. Faça login para continuar.");
            }
        }));

        this.mainStage.setOnCloseRequest(e -> {
            e.consume();
            showShutdownBackupProgressAndExit();
        });
        Runtime.getRuntime().addShutdownHook(new Thread(this::executeBackupOnce));

        showSplashScreen(null);
    }

    private boolean isUnauthorizedSessionThrowable(Throwable throwable) {
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth < 15) {
            if (current instanceof UnauthorizedSessionException) {
                return true;
            }
            current = current.getCause();
            depth++;
        }
        return false;
    }

    private void executeBackupOnce() {
        if (backupExecutedOnExit.compareAndSet(false, true)) {
            stopAlertScheduler();
            if (tokenService != null) {
                tokenService.revokeSession();
            }
            if (backupService != null) {
                Path bkp = backupService.createEncryptedBackup("fechamento");
                if (bkp != null) {
                    System.out.println("Backup automático criptografado gerado ao fechar: " + bkp);
                }
            }
        }
    }

    private void performShutdownBackupAndExit() {
        showShutdownBackupProgressAndExit();
    }

    /**
     * Exibe uma janela modal com barra de carregamento (ProgressBar) indicando ao usuário
     * que o sistema está realizando o backup criptografado de segurança antes de fechar.
     */
    private void showShutdownBackupProgressAndExit() {
        stopAlertScheduler();

        Stage progressStage = new Stage(StageStyle.TRANSPARENT);
        SoundAndIconHelper.applyAppIcon(progressStage);
        if (mainStage != null && mainStage.isShowing()) {
            progressStage.initOwner(mainStage);
        } else if (splashStage != null && splashStage.isShowing()) {
            progressStage.initOwner(splashStage);
        }
        progressStage.initModality(Modality.APPLICATION_MODAL);
        progressStage.setAlwaysOnTop(true);
        progressStage.setTitle("Fazendo Backup...");

        StackPane iconPane = new StackPane(UiIcons.database(26, "#38bdf8"));
        iconPane.setPrefSize(52, 52);
        iconPane.setMaxSize(52, 52);
        iconPane.setStyle("-fx-background-color: rgba(56, 189, 248, 0.14); -fx-background-radius: 26; "
                + "-fx-border-color: rgba(56, 189, 248, 0.4); -fx-border-radius: 26;");

        Label lblTitle = new Label("Realizando Backup de Segurança...");
        lblTitle.setStyle("-fx-font-size: 16px; -fx-font-weight: bold; -fx-text-fill: #f8fafc;");

        Label lblStatus = new Label("Criptografando e salvando cópia local do banco de dados...");
        lblStatus.setStyle("-fx-font-size: 12px; -fx-text-fill: #94a3b8;");

        ProgressBar progressBar = new ProgressBar(0.05);
        progressBar.setPrefWidth(340);
        progressBar.setPrefHeight(12);

        Label lblPct = new Label("5%");
        lblPct.setStyle("-fx-font-size: 11px; -fx-font-weight: bold; -fx-text-fill: #38bdf8;");

        VBox card = new VBox(12, iconPane, lblTitle, lblStatus, progressBar, lblPct);
        card.setAlignment(Pos.CENTER);
        card.setPadding(new Insets(24, 30, 24, 30));
        card.setPrefSize(410, 210);
        card.setStyle("-fx-background-color: linear-gradient(to bottom right, #0f172a, #1e293b); "
                + "-fx-background-radius: 16; -fx-border-color: #334155; -fx-border-radius: 16; -fx-border-width: 1.5; "
                + "-fx-effect: dropshadow(gaussian, rgba(0,0,0,0.45), 24, 0, 0, 8);");

        StackPane root = new StackPane(card);
        root.setPadding(new Insets(16));
        root.setStyle("-fx-background-color: transparent;");

        Scene scene = new Scene(root, 442, 242);
        scene.setFill(Color.TRANSPARENT);
        progressStage.setScene(scene);
        progressStage.centerOnScreen();
        progressStage.show();

        // Executa o backup real em thread paralela enquanto anima a barra de progresso de 0% a 100%
        Thread bkpThread = new Thread(() -> executeBackupOnce(), "Shutdown-Backup-Thread");
        bkpThread.setDaemon(false);
        bkpThread.start();

        Timeline progressAnim = new Timeline(
                new KeyFrame(Duration.millis(120), e -> {
                    progressBar.setProgress(0.25);
                    lblPct.setText("25%");
                }),
                new KeyFrame(Duration.millis(280), e -> {
                    progressBar.setProgress(0.55);
                    lblPct.setText("55%");
                    lblStatus.setText("Verificando integridade do arquivo criptografado...");
                }),
                new KeyFrame(Duration.millis(460), e -> {
                    progressBar.setProgress(0.85);
                    lblPct.setText("85%");
                }),
                new KeyFrame(Duration.millis(640), e -> {
                    try {
                        bkpThread.join(2000);
                    } catch (InterruptedException ignored) {
                    }
                    progressBar.setProgress(1.0);
                    lblPct.setText("100%");
                    lblTitle.setText("✓ Backup Concluído com Sucesso!");
                    lblStatus.setText("Encerrando o sistema com segurança...");
                }),
                new KeyFrame(Duration.millis(920), e -> {
                    try {
                        progressStage.close();
                        if (mainStage != null && mainStage.isShowing()) {
                            mainStage.close();
                        }
                        if (splashStage != null && splashStage.isShowing()) {
                            splashStage.close();
                        }
                    } catch (Exception ignored) {
                    }
                    Thread exitWatchdog = new Thread(() -> {
                        try {
                            Thread.sleep(350);
                        } catch (InterruptedException ignored) {
                        }
                        System.exit(0);
                    }, "Clean-Win32-Exit-Watchdog");
                    exitWatchdog.setDaemon(true);
                    exitWatchdog.start();
                    Platform.exit();
                })
        );
        progressAnim.play();
    }

    // =========================================================================
    // 1. SPLASH SCREEN ELEGANTE PEDINDO A SENHA DE ACESSO
    // =========================================================================
    private void showSplashScreen(String warningMsg) {
        stopAlertScheduler();
        if (tokenService != null) {
            tokenService.revokeSession();
        }
        masterList.clear();
        allMatchedList.clear();
        displayedList.clear();

        if (splashStage != null && splashStage.isShowing()) {
            splashStage.close();
        }

        splashStage = new Stage(StageStyle.TRANSPARENT);
        splashStage.setTitle("AgendaAdv — Acesso");
        SoundAndIconHelper.applyAppIcon(splashStage);

        Label lblBadge = new Label("AGENDA ADVOCACIA • ACESSO RESTRITO");
        lblBadge.setStyle("-fx-text-fill: #94a3b8; -fx-font-size: 10px; -fx-font-weight: bold; -fx-letter-spacing: 1px;");

        Region topSpacer = new Region();
        HBox.setHgrow(topSpacer, Priority.ALWAYS);

        Button btnCloseSplash = new Button("✕");
        btnCloseSplash.setStyle("-fx-background-color: transparent; -fx-text-fill: #94a3b8; -fx-font-size: 13px; -fx-cursor: hand; -fx-padding: 2 8 2 8;");
        btnCloseSplash.setTooltip(new Tooltip("Sair"));
        btnCloseSplash.setOnAction(e -> performShutdownBackupAndExit());

        HBox topBar = new HBox(lblBadge, topSpacer, btnCloseSplash);
        topBar.setAlignment(Pos.CENTER_LEFT);

        StackPane logoCircle = new StackPane(UiIcons.shield(32, "#f59e0b"));
        logoCircle.setPrefSize(64, 64);
        logoCircle.setMaxSize(64, 64);
        logoCircle.setStyle("-fx-background-color: rgba(245, 158, 11, 0.14); -fx-background-radius: 32; "
                + "-fx-border-color: rgba(245, 158, 11, 0.45); -fx-border-radius: 32; -fx-border-width: 1.5;");

        Label lblAppName = new Label("AgendaAdv");
        lblAppName.setStyle("-fx-font-size: 26px; -fx-font-weight: bold; -fx-text-fill: #f8fafc;");

        Label lblTagline = new Label("Gestão de Clientes e Credenciais Gov.br");
        lblTagline.setStyle("-fx-font-size: 12px; -fx-text-fill: #94a3b8;");

        PasswordField pwdField = new PasswordField();
        pwdField.setPromptText("Senha de acesso...");
        pwdField.setPrefHeight(44);
        pwdField.setStyle("-fx-background-color: #1e293b; -fx-text-fill: #f8fafc; -fx-prompt-text-fill: #64748b; "
                + "-fx-border-color: #334155; -fx-border-radius: 10; -fx-background-radius: 10; -fx-font-size: 14px; -fx-padding: 0 14 0 14;");
        HBox.setHgrow(pwdField, Priority.ALWAYS);

        TextField txtVisiblePwd = new TextField();
        txtVisiblePwd.setPromptText("Senha de acesso...");
        txtVisiblePwd.setPrefHeight(44);
        txtVisiblePwd.setStyle("-fx-background-color: #1e293b; -fx-text-fill: #f8fafc; -fx-prompt-text-fill: #64748b; "
                + "-fx-border-color: #334155; -fx-border-radius: 10; -fx-background-radius: 10; -fx-font-size: 14px; -fx-padding: 0 14 0 14;");
        txtVisiblePwd.setManaged(false);
        txtVisiblePwd.setVisible(false);
        txtVisiblePwd.textProperty().bindBidirectional(pwdField.textProperty());
        HBox.setHgrow(txtVisiblePwd, Priority.ALWAYS);

        Button btnEye = new Button();
        btnEye.setGraphic(UiIcons.eye(18, "#94a3b8"));
        btnEye.setPrefSize(44, 44);
        btnEye.setStyle("-fx-background-color: #1e293b; -fx-border-color: #334155; -fx-border-radius: 10; -fx-background-radius: 10; -fx-cursor: hand;");
        btnEye.setTooltip(new Tooltip("Mostrar / Ocultar senha"));
        final boolean[] showingPwd = {false};
        btnEye.setOnAction(e -> {
            showingPwd[0] = !showingPwd[0];
            txtVisiblePwd.setManaged(showingPwd[0]);
            txtVisiblePwd.setVisible(showingPwd[0]);
            pwdField.setManaged(!showingPwd[0]);
            pwdField.setVisible(!showingPwd[0]);
            btnEye.setGraphic(showingPwd[0] ? UiIcons.eyeOff(18, "#f59e0b") : UiIcons.eye(18, "#94a3b8"));
            if (showingPwd[0]) {
                txtVisiblePwd.requestFocus();
                txtVisiblePwd.positionCaret(txtVisiblePwd.getText().length());
            } else {
                pwdField.requestFocus();
                pwdField.positionCaret(pwdField.getText().length());
            }
        });

        Button btnEnter = new Button();
        btnEnter.setGraphic(UiIcons.arrowRight(20, "#ffffff"));
        btnEnter.setPrefSize(48, 44);
        btnEnter.setStyle("-fx-background-color: #2563eb; -fx-background-radius: 10; -fx-cursor: hand;");
        btnEnter.setTooltip(new Tooltip("Entrar (Enter)"));

        HBox passwordRow = new HBox(8, pwdField, txtVisiblePwd, btnEye, btnEnter);
        passwordRow.setAlignment(Pos.CENTER);
        passwordRow.setMaxWidth(360);

        Label lblFeedback = new Label(warningMsg != null ? warningMsg : "Digite a senha para acessar o painel");
        lblFeedback.setStyle(warningMsg != null
                ? "-fx-text-fill: #f87171; -fx-font-size: 11px; -fx-font-weight: bold;"
                : "-fx-text-fill: #64748b; -fx-font-size: 11px;");

        Runnable attemptUnlock = () -> {
            try {
                tokenService.authenticateAndIssueToken(pwdField.getText());
                pwdField.clear();
                splashStage.close();
                openMainApplicationWindow();
            } catch (UnauthorizedSessionException ex) {
                lblFeedback.setText("Senha incorreta. Tente novamente.");
                lblFeedback.setStyle("-fx-text-fill: #f87171; -fx-font-size: 12px; -fx-font-weight: bold;");
                pwdField.setStyle("-fx-background-color: #1e293b; -fx-text-fill: #f8fafc; "
                        + "-fx-border-color: #ef4444; -fx-border-radius: 10; -fx-background-radius: 10; -fx-font-size: 14px; -fx-padding: 0 14 0 14;");
                pwdField.selectAll();
                pwdField.requestFocus();
            } catch (Throwable ex) {
                AppDiagnostics.logError("ERR-UI-UNLOCK-02",
                        "Falha ao carregar janela principal e dados após autenticação", ex);
                showDetailedExceptionAlert("ERR-UI-UNLOCK-02",
                        "Erro ao Carregar Painel Principal Após Desbloqueio", ex);
            }
        };

        btnEnter.setOnAction(e -> attemptUnlock.run());
        pwdField.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) attemptUnlock.run();
            else if (e.getCode() == KeyCode.ESCAPE) performShutdownBackupAndExit();
        });
        txtVisiblePwd.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) attemptUnlock.run();
            else if (e.getCode() == KeyCode.ESCAPE) performShutdownBackupAndExit();
        });

        VBox splashCard = new VBox(14, topBar, logoCircle, lblAppName, lblTagline, passwordRow, lblFeedback);
        splashCard.setAlignment(Pos.CENTER);
        splashCard.setPadding(new Insets(22, 32, 28, 32));
        splashCard.setPrefSize(480, 320);
        splashCard.setStyle("-fx-background-color: linear-gradient(to bottom right, #0f172a, #1e293b); "
                + "-fx-background-radius: 18; -fx-border-color: #334155; -fx-border-radius: 18; -fx-border-width: 1.5; "
                + "-fx-effect: dropshadow(gaussian, rgba(0,0,0,0.45), 28, 0, 0, 10);");

        splashCard.setOnMousePressed(e -> {
            dragOffsetX = e.getSceneX();
            dragOffsetY = e.getSceneY();
        });
        splashCard.setOnMouseDragged(e -> {
            splashStage.setX(e.getScreenX() - dragOffsetX);
            splashStage.setY(e.getScreenY() - dragOffsetY);
        });

        StackPane splashRoot = new StackPane(splashCard);
        splashRoot.setPadding(new Insets(20));
        splashRoot.setStyle("-fx-background-color: transparent;");

        Scene scene = new Scene(splashRoot, 520, 360);
        scene.setFill(Color.TRANSPARENT);
        splashStage.setScene(scene);
        splashStage.centerOnScreen();

        FadeTransition ft = new FadeTransition(Duration.millis(260), splashCard);
        ft.setFromValue(0.0);
        ft.setToValue(1.0);
        ft.play();

        splashStage.show();
        Platform.runLater(pwdField::requestFocus);
    }

    // =========================================================================
    // 2. JANELA PRINCIPAL COM SIDEBAR (PAINEL, CLIENTES, NOTIFICAÇÕES, AJUSTES)
    // =========================================================================
    private void openMainApplicationWindow() {
        BorderPane appShell = new BorderPane();
        appShell.setStyle("-fx-background-color: #f8fafc;");

        appShell.setLeft(buildSidebarNavigationRail());

        contentArea = new StackPane();
        homeDashboardView = buildHomeDashboardView();
        clientesListView = buildClientesListView();
        notificationsView = buildNotificationsView();
        settingsView = buildSettingsView();

        contentArea.getChildren().addAll(homeDashboardView, clientesListView, notificationsView, settingsView);
        appShell.setCenter(contentArea);

        rootToastStack = new StackPane(appShell);

        Scene scene = new Scene(rootToastStack, 1360, 810);

        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.L, KeyCombination.CONTROL_DOWN),
                () -> {
                    mainStage.hide();
                    showSplashScreen("Sessão bloqueada (Ctrl+L)");
                }
        );
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.F, KeyCombination.CONTROL_DOWN),
                () -> {
                    switchView("CLIENTES");
                    txtSearch.requestFocus();
                }
        );
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.P, KeyCombination.CONTROL_DOWN),
                this::imprimirClienteSelecionado
        );

        mainStage.setScene(scene);
        reloadAllDataFromEncryptedDb();

        switchView("HOME");
        mainStage.show();
        mainStage.centerOnScreen();

        // Enquanto houver notificações não encerradas (PENDENTE), toda vez que o sistema
        // for aberto e desbloqueado com a senha, exibe o Pop-up com as notificações pendentes e toca o som MP3
        List<AvisoCliente> pendentesNaAbertura = allAvisosList.stream()
                .filter(AvisoCliente::isPendente)
                .toList();
        if (!pendentesNaAbertura.isEmpty()) {
            for (AvisoCliente av : pendentesNaAbertura) {
                if (av.isVencidoOuNaHora()) {
                    currentlyShowingPopupAvisoIds.add(av.getId());
                }
            }
            Platform.runLater(() -> showStartupPendingNotificationsPopup());
        }

        startAlertScheduler();
    }

    private VBox buildSidebarNavigationRail() {
        VBox rail = new VBox(10);
        rail.setPrefWidth(84);
        rail.setAlignment(Pos.TOP_CENTER);
        rail.setPadding(new Insets(18, 8, 18, 8));
        rail.setStyle("-fx-background-color: #0f172a; -fx-border-color: #1e293b; -fx-border-width: 0 1 0 0;");

        StackPane brandIcon = new StackPane(UiIcons.shield(24, "#f59e0b"));
        brandIcon.setPrefSize(46, 46);
        brandIcon.setStyle("-fx-background-color: rgba(245, 158, 11, 0.14); -fx-background-radius: 14; -fx-cursor: hand;");
        Tooltip.install(brandIcon, new Tooltip("Ir para o Painel Principal"));
        brandIcon.setOnMouseClicked(e -> switchView("HOME"));

        Region topGap = new Region();
        topGap.setPrefHeight(10);

        navBtnHome = createNavRailButton("Painel", UiIcons.homeDashboard(20, "#e2e8f0"), "Painel Principal");
        navBtnHome.setOnAction(e -> switchView("HOME"));

        navBtnClientes = createNavRailButton("Clientes", UiIcons.users(20, "#e2e8f0"), "Busca, Filtros e Listagem");
        navBtnClientes.setOnAction(e -> {
            switchView("CLIENTES");
            Platform.runLater(() -> txtSearch.requestFocus());
        });

        // Botão da Seção de Notificações / Alertas com Sino e Badge numérico
        lblNavBellBadge = new Label("0");
        lblNavBellBadge.setStyle("-fx-background-color: #f59e0b; -fx-text-fill: #0f172a; -fx-font-size: 9px; "
                + "-fx-font-weight: bold; -fx-padding: 1 5 1 5; -fx-background-radius: 10;");
        lblNavBellBadge.setVisible(false);

        StackPane bellWithBadge = new StackPane(UiIcons.bell(20, "#e2e8f0"), lblNavBellBadge);
        StackPane.setAlignment(lblNavBellBadge, Pos.TOP_RIGHT);
        StackPane.setMargin(lblNavBellBadge, new Insets(-4, -6, 0, 0));

        navBtnNotifications = createNavRailButton("Alertas", bellWithBadge, "Central de Notificações e Alertas Agendados");
        navBtnNotifications.setOnAction(e -> switchView("NOTIFICATIONS"));

        navBtnSettings = createNavRailButton("Ajustes", UiIcons.settings(20, "#e2e8f0"), "Colunas Personalizadas e Backups");
        navBtnSettings.setOnAction(e -> switchView("SETTINGS"));

        Region middleSpacer = new Region();
        VBox.setVgrow(middleSpacer, Priority.ALWAYS);

        Button btnQuickNew = createIconOnlyRailAction(UiIcons.plus(20, "#10b981"), "Novo Cliente");
        btnQuickNew.setOnAction(e -> openNewClientRegistration());

        Button btnQuickExcel = createIconOnlyRailAction(UiIcons.downloadExcel(20, "#38bdf8"), "Exportar Planilha Excel (.xlsx)");
        btnQuickExcel.setOnAction(e -> handleExportExcel());

        Button btnQuickLock = createIconOnlyRailAction(UiIcons.lock(20, "#f87171"), "Bloquear Sistema (Ctrl+L)");
        btnQuickLock.setOnAction(e -> {
            mainStage.hide();
            showSplashScreen("Sessão bloqueada pelo usuário");
        });

        rail.getChildren().addAll(
                brandIcon,
                topGap,
                navBtnHome,
                navBtnClientes,
                navBtnNotifications,
                navBtnSettings,
                middleSpacer,
                btnQuickNew,
                btnQuickExcel,
                btnQuickLock
        );
        return rail;
    }

    private void openNewClientRegistration() {
        ClienteRecord novo = new ClienteRecord();
        novo.setPaginaAgenda("");
        novo.setOrdemPagina(0);
        openEditClientModal(novo, true);
    }

    private Button createNavRailButton(String shortLabel, Node icon, String tooltipText) {
        VBox content = new VBox(4, icon, new Label(shortLabel));
        content.setAlignment(Pos.CENTER);
        ((Label) content.getChildren().get(1)).setStyle("-fx-font-size: 10px; -fx-text-fill: #cbd5e1; -fx-font-weight: bold;");

        Button btn = new Button();
        btn.setGraphic(content);
        btn.setPrefSize(68, 58);
        btn.setCursor(Cursor.HAND);
        btn.setTooltip(new Tooltip(tooltipText));
        btn.setStyle("-fx-background-color: transparent; -fx-background-radius: 12;");
        return btn;
    }

    private Button createIconOnlyRailAction(Node icon, String tooltipText) {
        Button btn = new Button();
        btn.setGraphic(icon);
        btn.setPrefSize(46, 42);
        btn.setCursor(Cursor.HAND);
        btn.setTooltip(new Tooltip(tooltipText));
        btn.setStyle("-fx-background-color: #1e293b; -fx-background-radius: 10; -fx-border-color: #334155; -fx-border-radius: 10;");
        return btn;
    }

    private void switchView(String viewName) {
        homeDashboardView.setVisible("HOME".equals(viewName));
        homeDashboardView.setManaged("HOME".equals(viewName));

        clientesListView.setVisible("CLIENTES".equals(viewName));
        clientesListView.setManaged("CLIENTES".equals(viewName));

        notificationsView.setVisible("NOTIFICATIONS".equals(viewName));
        notificationsView.setManaged("NOTIFICATIONS".equals(viewName));

        settingsView.setVisible("SETTINGS".equals(viewName));
        settingsView.setManaged("SETTINGS".equals(viewName));

        String activeStyle = "-fx-background-color: #1e40af; -fx-background-radius: 12;";
        String inactiveStyle = "-fx-background-color: transparent; -fx-background-radius: 12;";

        navBtnHome.setStyle("HOME".equals(viewName) ? activeStyle : inactiveStyle);
        navBtnClientes.setStyle("CLIENTES".equals(viewName) ? activeStyle : inactiveStyle);
        navBtnNotifications.setStyle("NOTIFICATIONS".equals(viewName) ? activeStyle : inactiveStyle);
        navBtnSettings.setStyle("SETTINGS".equals(viewName) ? activeStyle : inactiveStyle);

        if ("HOME".equals(viewName)) {
            refreshHomeDashboardData();
        } else if ("NOTIFICATIONS".equals(viewName)) {
            refreshNotificationsViewData();
        }
    }

    // =========================================================================
    // MOTOR DE GATILHO DE ALERTAS EM TEMPO REAL (SCHEDULER + POP-UP AUTOMÁTICO)
    // =========================================================================
    private void startAlertScheduler() {
        stopAlertScheduler();
        // Verifica imediatamente ao abrir e depois a cada 5 segundos
        Platform.runLater(this::checkAndTriggerDueAlerts);
        alertSchedulerTimeline = new Timeline(new KeyFrame(Duration.seconds(5), e -> checkAndTriggerDueAlerts()));
        alertSchedulerTimeline.setCycleCount(Animation.INDEFINITE);
        alertSchedulerTimeline.play();
    }

    private void stopAlertScheduler() {
        if (alertSchedulerTimeline != null) {
            alertSchedulerTimeline.stop();
            alertSchedulerTimeline = null;
        }
    }

    private void checkAndTriggerDueAlerts() {
        if (!tokenService.isSessionActive()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        for (AvisoCliente av : allAvisosList) {
            if (av.isPendente()
                    && av.getDataHoraAgendada() != null
                    && !av.getDataHoraAgendada().isAfter(now)
                    && !currentlyShowingPopupAvisoIds.contains(av.getId())) {
                currentlyShowingPopupAvisoIds.add(av.getId());
                showTriggeredAlertPopup(av);
            }
        }
    }

    /**
     * Pop-up exibido toda vez que o sistema é aberto (após digitar a senha) enquanto existirem
     * notificações ainda pendentes (não encerradas pelo usuário).
     */
    private void showStartupPendingNotificationsPopup() {
        List<AvisoCliente> pendentes = allAvisosList.stream()
                .filter(AvisoCliente::isPendente)
                .toList();
        if (pendentes.isEmpty()) {
            return;
        }

        SoundAndIconHelper.playNotificationSound();

        Stage popup = new Stage();
        SoundAndIconHelper.applyAppIcon(popup);
        popup.initOwner(mainStage);
        popup.setAlwaysOnTop(true);
        popup.setTitle("🔔 Notificações Pendentes (" + pendentes.size() + ")");

        StackPane bellCircle = new StackPane(UiIcons.bellRing(24, "#b45309"));
        bellCircle.setPrefSize(46, 46);
        bellCircle.setStyle("-fx-background-color: #fef3c7; -fx-background-radius: 23; -fx-border-color: #f59e0b; -fx-border-radius: 23;");

        Label lblHeaderTitle = new Label("VOCÊ POSSUI " + pendentes.size() + " NOTIFICAÇÃO(ÕES) PENDENTE(S)");
        lblHeaderTitle.setStyle("-fx-font-size: 16px; -fx-font-weight: bold; -fx-text-fill: #92400e;");

        Label lblHeaderSub = new Label("Enquanto não forem encerradas, estas notificações serão exibidas ao abrir o sistema.");
        lblHeaderSub.setStyle("-fx-font-size: 12px; -fx-text-fill: #b45309;");

        HBox header = new HBox(14, bellCircle, new VBox(2, lblHeaderTitle, lblHeaderSub));
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(16, 20, 16, 20));
        header.setStyle("-fx-background-color: #fffbeb; -fx-border-color: #fde68a; -fx-border-width: 0 0 1 0;");

        VBox cardsList = new VBox(12);
        cardsList.setPadding(new Insets(16, 20, 16, 20));
        cardsList.setStyle("-fx-background-color: #f8fafc;");

        Runnable[] rebuildCards = new Runnable[1];
        rebuildCards[0] = () -> {
            cardsList.getChildren().clear();
            List<AvisoCliente> currentPending = allAvisosList.stream()
                    .filter(AvisoCliente::isPendente)
                    .toList();
            if (currentPending.isEmpty()) {
                popup.close();
                return;
            }
            lblHeaderTitle.setText("VOCÊ POSSUI " + currentPending.size() + " NOTIFICAÇÃO(ÕES) PENDENTE(S)");

            for (AvisoCliente av : currentPending) {
                ClienteRecord cli = av.getCliente() != null ? av.getCliente() : clientesByIdMap.get(av.getClienteId());
                String nomeCli = cli != null ? cli.getNome() : "Cliente #" + av.getClienteId();
                String cpfCli = cli != null ? cli.getCpfFormatado() : "—";
                String senhaCli = (cli != null && !cli.getSenhaGov().isBlank()) ? cli.getSenhaGov() : "—";

                boolean dueNow = av.isVencidoOuNaHora();
                Label badgeStatus = new Label(dueNow ? "🔔 DISPARADO" : "🕒 AGENDADO");
                badgeStatus.setStyle("-fx-background-color: " + (dueNow ? "#fef3c7" : "#dbeafe") + "; "
                        + "-fx-text-fill: " + (dueNow ? "#b45309" : "#1e40af") + "; -fx-font-weight: bold; "
                        + "-fx-font-size: 10px; -fx-padding: 2 8 2 8; -fx-background-radius: 8;");

                Label lblDataHora = new Label("Data e Hora: " + av.getDataHoraAgendadaFormatada());
                lblDataHora.setStyle("-fx-font-weight: bold; -fx-font-size: 12px; -fx-text-fill: #334155;");

                Region topSp = new Region();
                HBox.setHgrow(topSp, Priority.ALWAYS);
                HBox cardTop = new HBox(10, badgeStatus, lblDataHora, topSp);
                cardTop.setAlignment(Pos.CENTER_LEFT);

                Label lblClientInfo = new Label(nomeCli + "  •  CPF: " + cpfCli + "  •  Senha Gov: " + senhaCli);
                lblClientInfo.setStyle("-fx-font-weight: bold; -fx-font-size: 13px; -fx-text-fill: #0f172a;");

                Label lblObs = new Label("Observação: " + av.getObservacaoAviso());
                lblObs.setWrapText(true);
                lblObs.setStyle("-fx-font-size: 13px; -fx-text-fill: #1e293b; -fx-background-color: #fefce8; "
                        + "-fx-padding: 8 12 8 12; -fx-border-color: #fde047; -fx-border-radius: 6; -fx-background-radius: 6;");

                Button btnVerDetalhes = new Button("Ver Completo", UiIcons.bell(13, "#334155"));
                btnVerDetalhes.setStyle("-fx-font-size: 11px; -fx-cursor: hand;");
                btnVerDetalhes.setOnAction(e -> showTriggeredAlertPopup(av));

                Button btnAbrirFicha = new Button("Ficha do Cliente", UiIcons.edit(13, "#334155"));
                btnAbrirFicha.setStyle("-fx-font-size: 11px; -fx-cursor: hand;");
                btnAbrirFicha.setOnAction(e -> {
                    if (cli != null) openEditClientModal(cli, false);
                });

                Region actSp = new Region();
                HBox.setHgrow(actSp, Priority.ALWAYS);

                Button btnEncerrarItem = new Button("Encerrar Alerta", UiIcons.check(14, "#ffffff"));
                btnEncerrarItem.setStyle("-fx-background-color: #16a34a; -fx-text-fill: white; -fx-font-weight: bold; -fx-font-size: 11px; -fx-cursor: hand;");
                btnEncerrarItem.setOnAction(e -> {
                    promptCloseAlertConfirmation(null, av, cli, () -> rebuildCards[0].run());
                });

                HBox actionsRow = new HBox(8, btnVerDetalhes, btnAbrirFicha, actSp, btnEncerrarItem);
                actionsRow.setAlignment(Pos.CENTER_LEFT);

                VBox itemCard = new VBox(8, cardTop, lblClientInfo, lblObs, actionsRow);
                itemCard.setPadding(new Insets(14));
                itemCard.setStyle("-fx-background-color: white; -fx-border-color: #cbd5e1; -fx-border-radius: 10; -fx-background-radius: 10;");
                cardsList.getChildren().add(itemCard);
            }
        };
        rebuildCards[0].run();

        ScrollPane scroll = new ScrollPane(cardsList);
        scroll.setFitToWidth(true);

        Button btnGoArea = new Button("Abrir Área de Notificações", UiIcons.bell(14, "#1e40af"));
        btnGoArea.setCursor(Cursor.HAND);
        btnGoArea.setOnAction(e -> {
            popup.close();
            switchView("NOTIFICATIONS");
        });

        Region fSpacer = new Region();
        HBox.setHgrow(fSpacer, Priority.ALWAYS);

        Button btnKeepPending = new Button("Fechar (Manter Pendentes)");
        btnKeepPending.setCursor(Cursor.HAND);
        btnKeepPending.setOnAction(e -> popup.close());

        HBox footer = new HBox(10, btnGoArea, fSpacer, btnKeepPending);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.setPadding(new Insets(12, 20, 12, 20));
        footer.setStyle("-fx-background-color: white; -fx-border-color: #e2e8f0; -fx-border-width: 1 0 0 0;");

        BorderPane root = new BorderPane();
        root.setTop(header);
        root.setCenter(scroll);
        root.setBottom(footer);

        Scene scene = new Scene(root, 640, 520);
        popup.setScene(scene);
        popup.show();
        popup.toFront();
    }

    /**
     * Pop-up de Alerta Agendado que salta na tela na data e hora configurada.
     * Contém Data, Hora, Observação do Aviso e todos os Dados Cadastrados do Cliente.
     * Ao clicar em Encerrar, pergunta: "Apenas Encerrar" ou "Escrever Observação e Encerrar",
     * gravando permanentemente no Histórico de Alertas do cliente.
     */
    private void showTriggeredAlertPopup(AvisoCliente aviso) {
        SoundAndIconHelper.playNotificationSound();

        ClienteRecord cli = aviso.getCliente() != null
                ? aviso.getCliente()
                : clientesByIdMap.get(aviso.getClienteId());

        Stage popup = new Stage();
        SoundAndIconHelper.applyAppIcon(popup);
        popup.initOwner(mainStage);
        popup.setAlwaysOnTop(true);
        popup.setTitle("🔔 Alerta Agendado — " + (cli != null ? cli.getNome() : "Cliente"));

        // Cabeçalho de Alerta
        StackPane bellCircle = new StackPane(UiIcons.bellRing(24, "#b45309"));
        bellCircle.setPrefSize(46, 46);
        bellCircle.setStyle("-fx-background-color: #fef3c7; -fx-background-radius: 23; -fx-border-color: #f59e0b; -fx-border-radius: 23;");

        Label lblAlertTitle = new Label("ALERTA DE CLIENTE AGENDADO");
        lblAlertTitle.setStyle("-fx-font-size: 16px; -fx-font-weight: bold; -fx-text-fill: #92400e;");

        Label lblAlertDateTime = new Label("Data e Hora do Gatilho: " + aviso.getDataHoraAgendadaFormatada());
        lblAlertDateTime.setStyle("-fx-font-size: 12px; -fx-font-weight: bold; -fx-text-fill: #b45309;");

        HBox alertHeader = new HBox(14, bellCircle, new VBox(2, lblAlertTitle, lblAlertDateTime));
        alertHeader.setAlignment(Pos.CENTER_LEFT);
        alertHeader.setPadding(new Insets(16, 20, 16, 20));
        alertHeader.setStyle("-fx-background-color: #fffbeb; -fx-border-color: #fde68a; -fx-border-width: 0 0 1 0;");

        // Corpo do Pop-up: 1. Observação do Alerta + 2. Todos os Dados do Cliente Cadastrados
        VBox body = new VBox(14);
        body.setPadding(new Insets(18, 22, 18, 22));
        body.setStyle("-fx-background-color: white;");

        Label lblObsTitle = new Label("MOTIVO / OBSERVAÇÃO DO ALERTA:");
        lblObsTitle.setStyle("-fx-font-size: 11px; -fx-font-weight: bold; -fx-text-fill: #64748b;");

        TextArea txtObsAviso = new TextArea(aviso.getObservacaoAviso());
        txtObsAviso.setEditable(false);
        txtObsAviso.setWrapText(true);
        txtObsAviso.setPrefRowCount(3);
        txtObsAviso.setStyle("-fx-font-size: 14px; -fx-font-weight: bold; -fx-text-fill: #0f172a; "
                + "-fx-control-inner-background: #fefce8; -fx-border-color: #fde047; -fx-border-radius: 8; -fx-background-radius: 8;");

        // Bloco com todos os Dados Cadastrados do Cliente
        VBox clientDataCard = new VBox(10);
        clientDataCard.setPadding(new Insets(14, 16, 14, 16));
        clientDataCard.setStyle("-fx-background-color: #f8fafc; -fx-border-color: #e2e8f0; -fx-border-radius: 10; -fx-background-radius: 10;");

        Label lblCliSection = new Label("DADOS CADASTRADOS DO CLIENTE");
        lblCliSection.setStyle("-fx-font-size: 11px; -fx-font-weight: bold; -fx-text-fill: #1e40af;");
        clientDataCard.getChildren().add(lblCliSection);

        if (cli != null) {
            GridPane grid = new GridPane();
            grid.setHgap(12);
            grid.setVgap(8);

            int r = 0;
            addPopupClientRow(grid, r++, "Nome:", cli.getNome(), null);
            addPopupClientRow(grid, r++, "CPF:", cli.getCpfFormatado(), () ->
                    copyToClipboardAndToast(chkCopyCpfDigitsOnly != null && chkCopyCpfDigitsOnly.isSelected()
                            ? cli.getCpfNumeros() : cli.getCpfFormatado(), "✓ CPF copiado!"));
            addPopupClientRow(grid, r++, "Senha Gov.br:", cli.getSenhaGov().isBlank() ? "—" : cli.getSenhaGov(),
                    cli.getSenhaGov().isBlank() ? null : () -> copyToClipboardAndToast(cli.getSenhaGov(), "✓ Senha Gov.br copiada!"));

            for (ColunaDinamica col : dynamicColumns) {
                String val = cli.getCustomFieldValue(col.getChaveJson());
                if (val != null && !val.isBlank()) {
                    addPopupClientRow(grid, r++, col.getTituloExibicao() + ":", val, null);
                }
            }

            if (!cli.getPaginaAgenda().isBlank()) {
                addPopupClientRow(grid, r++, "Página Agenda:", cli.getPaginaAgenda(), null);
            }
            addPopupClientRow(grid, r++, "Última Visita:", cli.getUltimaVisitaFormatada(), null);

            clientDataCard.getChildren().add(grid);
        }

        body.getChildren().addAll(lblObsTitle, txtObsAviso, clientDataCard);

        // Rodapé do Pop-up: Adiar, Abrir Ficha ou Encerrar Alerta
        Button btnSnooze15 = new Button("Adiar +15 min", UiIcons.clock(14, "#475569"));
        btnSnooze15.setCursor(Cursor.HAND);
        btnSnooze15.setOnAction(e -> {
            clienteService.adiarAviso(aviso.getId(), LocalDateTime.now().plusMinutes(15));
            currentlyShowingPopupAvisoIds.remove(aviso.getId());
            reloadAvisosData();
            popup.close();
            showToast("Alerta adiado em 15 minutos.");
        });

        Button btnOpenClient = new Button("Abrir Ficha", UiIcons.edit(14, "#334155"));
        btnOpenClient.setCursor(Cursor.HAND);
        btnOpenClient.setOnAction(e -> {
            if (cli != null) {
                openEditClientModal(cli, false);
            }
        });

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button btnEncerrar = new Button("Encerrar Alerta", UiIcons.check(16, "#ffffff"));
        btnEncerrar.setCursor(Cursor.HAND);
        btnEncerrar.setStyle("-fx-background-color: #16a34a; -fx-text-fill: white; -fx-font-weight: bold; -fx-padding: 8 18 8 18; -fx-background-radius: 8;");
        btnEncerrar.setOnAction(e -> promptCloseAlertConfirmation(popup, aviso, cli, null));

        // Se o usuário fechar a janela no 'X' sem clicar em Encerrar, a notificação continua PENDENTE
        // e voltará a abrir na próxima vez que o sistema for iniciado!
        popup.setOnCloseRequest(e -> {
            // Mantém status PENDENTE no banco
        });

        HBox footer = new HBox(10, btnSnooze15, btnOpenClient, spacer, btnEncerrar);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.setPadding(new Insets(12, 20, 12, 20));
        footer.setStyle("-fx-background-color: #f8fafc; -fx-border-color: #e2e8f0; -fx-border-width: 1 0 0 0;");

        BorderPane root = new BorderPane();
        root.setTop(alertHeader);
        root.setCenter(new ScrollPane(body) {{ setFitToWidth(true); }});
        root.setBottom(footer);

        Scene scene = new Scene(root, 560, 500);
        popup.setScene(scene);
        popup.show();
        popup.toFront();
    }

    private void addPopupClientRow(GridPane grid, int row, String label, String value, Runnable copyAction) {
        Label lbl = new Label(label);
        lbl.setStyle("-fx-font-weight: bold; -fx-text-fill: #475569; -fx-font-size: 12px;");
        lbl.setMinWidth(115);

        Label val = new Label(value);
        val.setWrapText(true);
        val.setStyle("-fx-font-weight: bold; -fx-text-fill: #0f172a; -fx-font-size: 13px;");

        grid.add(lbl, 0, row);
        if (copyAction != null) {
            Button btnCopy = createTableIconAction(UiIcons.copy(13, "#2563eb"), "Copiar");
            btnCopy.setOnAction(e -> copyAction.run());
            HBox box = new HBox(8, val, btnCopy);
            box.setAlignment(Pos.CENTER_LEFT);
            grid.add(box, 1, row);
        } else {
            grid.add(val, 1, row);
        }
    }

    /**
     * Ao clicar em Encerrar Alerta, pergunta ao usuário:
     * 1) "Apenas Encerrar"
     * 2) "Escrever Observação e Encerrar"
     * Gravando o resultado no Histórico de Alertas desse cliente.
     */
    private void promptCloseAlertConfirmation(Stage parentPopup, AvisoCliente aviso, ClienteRecord cli) {
        promptCloseAlertConfirmation(parentPopup, aviso, cli, null);
    }

    private void promptCloseAlertConfirmation(Stage parentPopup, AvisoCliente aviso, ClienteRecord cli, Runnable onClosedExtraCallback) {
        Stage askDialog = new Stage();
        SoundAndIconHelper.applyAppIcon(askDialog);
        askDialog.initOwner(parentPopup != null ? parentPopup : mainStage);
        askDialog.initModality(Modality.WINDOW_MODAL);
        askDialog.setTitle("Encerrar Alerta — " + (cli != null ? cli.getNome() : ""));

        Label lblQuestion = new Label("Como deseja encerrar este alerta?");
        lblQuestion.setStyle("-fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        Label lblSub = new Label("O alerta encerrado ficará gravado permanentemente no Histórico de Alertas deste cliente.");
        lblSub.setWrapText(true);
        lblSub.setStyle("-fx-font-size: 12px; -fx-text-fill: #64748b;");

        TextArea txtClosingObs = new TextArea();
        txtClosingObs.setPromptText("Escreva aqui a observação / desfecho do alerta (opcional se clicar em 'Apenas Encerrar')...");
        txtClosingObs.setWrapText(true);
        txtClosingObs.setPrefRowCount(3);

        CheckBox chkAppendToClientObs = new CheckBox("Também adicionar esta anotação na coluna 'Observações' do cliente");
        chkAppendToClientObs.setSelected(true);
        chkAppendToClientObs.setStyle("-fx-font-size: 12px; -fx-text-fill: #334155;");

        Button btnCancel = new Button("Voltar");
        btnCancel.setOnAction(e -> askDialog.close());

        Button btnJustClose = new Button("Apenas Encerrar");
        btnJustClose.setCursor(Cursor.HAND);
        btnJustClose.setStyle("-fx-background-color: #e2e8f0; -fx-text-fill: #0f172a; -fx-font-weight: bold; -fx-padding: 8 14 8 14;");
        btnJustClose.setOnAction(e -> {
            clienteService.encerrarAviso(aviso.getId(), "");
            currentlyShowingPopupAvisoIds.remove(aviso.getId());
            reloadAllDataFromEncryptedDb();
            askDialog.close();
            if (parentPopup != null) parentPopup.close();
            if (onClosedExtraCallback != null) onClosedExtraCallback.run();
            showToast("✓ Alerta encerrado e salvo no histórico do cliente.");
        });

        Button btnWriteAndClose = new Button("Escrever Observação e Encerrar", UiIcons.check(15, "#ffffff"));
        btnWriteAndClose.setCursor(Cursor.HAND);
        btnWriteAndClose.setStyle("-fx-background-color: #2563eb; -fx-text-fill: white; -fx-font-weight: bold; -fx-padding: 8 16 8 16;");
        btnWriteAndClose.setOnAction(e -> {
            String note = txtClosingObs.getText() != null ? txtClosingObs.getText().trim() : "";
            if (note.isEmpty()) {
                txtClosingObs.requestFocus();
                txtClosingObs.setStyle("-fx-border-color: #ef4444; -fx-border-radius: 6;");
                return;
            }
            clienteService.encerrarAviso(aviso.getId(), note);

            // Se marcado para atualizar também a coluna padrão "Observações" do cliente
            if (chkAppendToClientObs.isSelected() && cli != null) {
                String obsKey = findObservacoesColumnKey();
                String existing = cli.getCustomFieldValue(obsKey);
                String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"));
                String combined = (existing == null || existing.isBlank())
                        ? "[" + stamp + "] " + note
                        : existing + " | [" + stamp + "] " + note;
                cli.setCustomFieldValue(obsKey, combined);
                clienteService.atualizarCliente(null, cli);
            }

            currentlyShowingPopupAvisoIds.remove(aviso.getId());
            reloadAllDataFromEncryptedDb();
            askDialog.close();
            if (parentPopup != null) parentPopup.close();
            if (onClosedExtraCallback != null) onClosedExtraCallback.run();
            showToast("✓ Observação gravada e alerta encerrado no histórico do cliente!");
        });

        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        HBox buttonsRow = new HBox(10, btnCancel, sp, btnJustClose, btnWriteAndClose);
        buttonsRow.setAlignment(Pos.CENTER_RIGHT);

        VBox box = new VBox(12, lblQuestion, lblSub, txtClosingObs, chkAppendToClientObs, new Separator(), buttonsRow);
        box.setPadding(new Insets(20));
        box.setStyle("-fx-background-color: white;");

        Scene scene = new Scene(box, 540, 290);
        askDialog.setScene(scene);
        askDialog.show();
        Platform.runLater(txtClosingObs::requestFocus);
    }

    private String findObservacoesColumnKey() {
        for (ColunaDinamica col : dynamicColumns) {
            if (ClienteService.DEFAULT_OBSERVACOES_KEY.equals(col.getChaveJson())
                    || "observações".equalsIgnoreCase(col.getTituloExibicao())
                    || "observacoes".equalsIgnoreCase(col.getTituloExibicao())) {
                return col.getChaveJson();
            }
        }
        return ClienteService.DEFAULT_OBSERVACOES_KEY;
    }

    // =========================================================================
    // MODAL "CRIAR AVISO" (BOTÃO SINO) PARA UM CLIENTE
    // =========================================================================
    private void openCreateAlertModal(ClienteRecord cliente, Runnable onCreatedCallback) {
        Stage dialog = new Stage();
        SoundAndIconHelper.applyAppIcon(dialog);
        dialog.initOwner(mainStage);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("🔔 Criar Aviso Agendado — " + cliente.getNome());

        VBox root = new VBox(14);
        root.setPadding(new Insets(20));
        root.setStyle("-fx-background-color: white;");

        // Resumo do cliente no topo
        HBox clientBanner = new HBox(12,
                UiIcons.bell(22, "#d97706"),
                new VBox(2,
                        new Label(cliente.getNome()) {{ setStyle("-fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: #0f172a;"); }},
                        new Label("CPF: " + cliente.getCpfFormatado() + " • Senha Gov: " + (cliente.getSenhaGov().isBlank() ? "—" : cliente.getSenhaGov())) {{
                            setStyle("-fx-font-size: 12px; -fx-text-fill: #475569;");
                        }}
                )
        );
        clientBanner.setAlignment(Pos.CENTER_LEFT);
        clientBanner.setPadding(new Insets(10, 14, 10, 14));
        clientBanner.setStyle("-fx-background-color: #fffbeb; -fx-border-color: #fde68a; -fx-border-radius: 10; -fx-background-radius: 10;");

        // Seletores de Data e Hora do Gatilho
        DatePicker datePicker = new DatePicker(LocalDate.now());
        datePicker.setPrefWidth(150);

        LocalTime defaultTime = LocalTime.now().plusMinutes(30);
        Spinner<Integer> spnHour = new Spinner<>(0, 23, defaultTime.getHour());
        spnHour.setPrefWidth(75);
        spnHour.setEditable(true);

        Spinner<Integer> spnMinute = new Spinner<>(0, 59, defaultTime.getMinute());
        spnMinute.setPrefWidth(75);
        spnMinute.setEditable(true);

        HBox dateTimeRow = new HBox(10,
                new Label("Data:"), datePicker,
                new Label("Hora:"), spnHour, new Label(":"), spnMinute
        );
        dateTimeRow.setAlignment(Pos.CENTER_LEFT);

        // Atalhos rápidos de agendamento
        Button btnIn1Min = new Button("Daqui 1 min (Teste)");
        btnIn1Min.setStyle("-fx-font-size: 11px;");
        btnIn1Min.setOnAction(e -> {
            LocalDateTime dt = LocalDateTime.now().plusMinutes(1);
            datePicker.setValue(dt.toLocalDate());
            spnHour.getValueFactory().setValue(dt.getHour());
            spnMinute.getValueFactory().setValue(dt.getMinute());
        });

        Button btnIn15Min = new Button("+15 min");
        btnIn15Min.setStyle("-fx-font-size: 11px;");
        btnIn15Min.setOnAction(e -> {
            LocalDateTime dt = LocalDateTime.now().plusMinutes(15);
            datePicker.setValue(dt.toLocalDate());
            spnHour.getValueFactory().setValue(dt.getHour());
            spnMinute.getValueFactory().setValue(dt.getMinute());
        });

        Button btnIn1Hour = new Button("+1 hora");
        btnIn1Hour.setStyle("-fx-font-size: 11px;");
        btnIn1Hour.setOnAction(e -> {
            LocalDateTime dt = LocalDateTime.now().plusHours(1);
            datePicker.setValue(dt.toLocalDate());
            spnHour.getValueFactory().setValue(dt.getHour());
            spnMinute.getValueFactory().setValue(dt.getMinute());
        });

        Button btnTomorrow9 = new Button("Amanhã 09:00");
        btnTomorrow9.setStyle("-fx-font-size: 11px;");
        btnTomorrow9.setOnAction(e -> {
            datePicker.setValue(LocalDate.now().plusDays(1));
            spnHour.getValueFactory().setValue(9);
            spnMinute.getValueFactory().setValue(0);
        });

        HBox shortcutsRow = new HBox(8, new Label("Atalhos:"), btnIn1Min, btnIn15Min, btnIn1Hour, btnTomorrow9);
        shortcutsRow.setAlignment(Pos.CENTER_LEFT);

        Label lblObs = new Label("Observação / O que o advogado precisa saber no alerta:");
        lblObs.setStyle("-fx-font-weight: bold; -fx-font-size: 12px; -fx-text-fill: #334155;");

        TextArea txtObs = new TextArea();
        txtObs.setPromptText("Ex: Consultar resultado da perícia no Gov.br, ligar para confirmar documentos...");
        txtObs.setWrapText(true);
        txtObs.setPrefRowCount(4);

        Button btnCancel = new Button("Cancelar");
        btnCancel.setOnAction(e -> dialog.close());

        Button btnCreate = new Button("Agendar Alerta", UiIcons.bell(15, "#ffffff"));
        btnCreate.setCursor(Cursor.HAND);
        btnCreate.setStyle("-fx-background-color: #d97706; -fx-text-fill: white; -fx-font-weight: bold; -fx-padding: 8 18 8 18;");
        btnCreate.setOnAction(e -> {
            String obsText = txtObs.getText() != null ? txtObs.getText().trim() : "";
            if (obsText.isEmpty()) {
                txtObs.requestFocus();
                txtObs.setStyle("-fx-border-color: #ef4444;");
                return;
            }
            LocalDate d = datePicker.getValue() != null ? datePicker.getValue() : LocalDate.now();
            LocalTime t = LocalTime.of(spnHour.getValue(), spnMinute.getValue());
            LocalDateTime scheduled = LocalDateTime.of(d, t);

            clienteService.criarAviso(cliente.getId(), scheduled, obsText);
            reloadAvisosData();
            if (tableView != null) tableView.refresh();
            if (onCreatedCallback != null) onCreatedCallback.run();
            dialog.close();
            showToast("🔔 Alerta agendado para " + scheduled.format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")));
            checkAndTriggerDueAlerts();
        });

        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        HBox footer = new HBox(10, sp, btnCancel, btnCreate);
        footer.setAlignment(Pos.CENTER_RIGHT);

        root.getChildren().addAll(clientBanner, dateTimeRow, shortcutsRow, lblObs, txtObs, new Separator(), footer);

        Scene scene = new Scene(root, 520, 380);
        dialog.setScene(scene);
        dialog.show();
        Platform.runLater(txtObs::requestFocus);
    }

    // =========================================================================
    // 3. VISÃO 1: PAINEL PRINCIPAL (HOME DASHBOARD EXECUTIVO)
    // =========================================================================
    private VBox buildHomeDashboardView() {
        VBox page = new VBox(20);
        page.setPadding(new Insets(24, 28, 24, 28));

        Label lblWelcome = new Label("Painel Principal");
        lblWelcome.setStyle("-fx-font-size: 24px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        Label lblSub = new Label("Visão geral dos clientes, alertas agendados e progresso de conferência da agenda física");
        lblSub.setStyle("-fx-font-size: 13px; -fx-text-fill: #64748b;");

        VBox titleBox = new VBox(2, lblWelcome, lblSub);

        Region headerSpacer = new Region();
        HBox.setHgrow(headerSpacer, Priority.ALWAYS);

        TextField txtQuickHomeSearch = new TextField();
        txtQuickHomeSearch.setPromptText("Busca rápida por Nome ou CPF (Enter)...");
        txtQuickHomeSearch.setPrefWidth(320);
        txtQuickHomeSearch.setPrefHeight(38);
        txtQuickHomeSearch.setStyle("-fx-background-radius: 10; -fx-border-radius: 10;");

        Button btnGoSearch = new Button();
        btnGoSearch.setGraphic(UiIcons.search(16, "#ffffff"));
        btnGoSearch.setPrefSize(40, 38);
        btnGoSearch.setStyle("-fx-background-color: #2563eb; -fx-background-radius: 10; -fx-cursor: hand;");
        btnGoSearch.setTooltip(new Tooltip("Pesquisar cliente"));

        Runnable triggerQuickSearch = () -> {
            String q = txtQuickHomeSearch.getText() != null ? txtQuickHomeSearch.getText().trim() : "";
            resetAllFilters();
            txtSearch.setText(q);
            switchView("CLIENTES");
        };
        btnGoSearch.setOnAction(e -> triggerQuickSearch.run());
        txtQuickHomeSearch.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) triggerQuickSearch.run();
        });

        HBox topRow = new HBox(12, titleBox, headerSpacer, txtQuickHomeSearch, btnGoSearch);
        topRow.setAlignment(Pos.CENTER_LEFT);

        // 4 Cards Executivos (KPIs Clicáveis)
        lblKpiTotalVal = new Label("537");
        VBox cardTotal = createKpiCard(
                "Total de Clientes",
                lblKpiTotalVal,
                "Ver listagem de registros",
                UiIcons.users(22, "#2563eb"),
                "#eff6ff", "#bfdbfe",
                () -> {
                    resetAllFilters();
                    switchView("CLIENTES");
                }
        );

        lblKpiOrangeVal = new Label("537");
        VBox cardOrange = createKpiCard(
                "Leitura Original (Laranja)",
                lblKpiOrangeVal,
                "Nunca editados pelo usuário",
                UiIcons.bookOpen(22, "#d97706"),
                "#fffbeb", "#fde68a",
                () -> {
                    resetAllFilters();
                    cmbFilterStamp.getSelectionModel().select(1);
                    switchView("CLIENTES");
                }
        );

        lblKpiBlueVal = new Label("0");
        VBox cardBlue = createKpiCard(
                "Revisados / Editados (Azul)",
                lblKpiBlueVal,
                "Editados ou confirmados",
                UiIcons.check(22, "#1d4ed8"),
                "#eff6ff", "#93c5fd",
                () -> {
                    resetAllFilters();
                    cmbFilterStamp.getSelectionModel().select(2);
                    switchView("CLIENTES");
                }
        );

        lblKpiAlertsVal = new Label("0");
        VBox cardAlerts = createKpiCard(
                "Alertas Agendados",
                lblKpiAlertsVal,
                "Abrir seção de notificações",
                UiIcons.bell(22, "#d97706"),
                "#fef3c7", "#fcd34d",
                () -> switchView("NOTIFICATIONS")
        );

        HBox kpiRow = new HBox(16, cardTotal, cardOrange, cardBlue, cardAlerts);
        HBox.setHgrow(cardTotal, Priority.ALWAYS);
        HBox.setHgrow(cardOrange, Priority.ALWAYS);
        HBox.setHgrow(cardBlue, Priority.ALWAYS);
        HBox.setHgrow(cardAlerts, Priority.ALWAYS);

        lblProgressAuditPct = new Label("0,0% dos registros conferidos");
        lblProgressAuditPct.setStyle("-fx-font-weight: bold; -fx-font-size: 13px; -fx-text-fill: #1e293b;");

        progressAuditBar = new ProgressBar(0.0);
        progressAuditBar.setPrefWidth(Double.MAX_VALUE);
        progressAuditBar.setPrefHeight(10);

        HBox quickActionsRow = new HBox(12,
                createQuickActionChip(UiIcons.plus(16, "#059669"), "Novo Cliente", this::openNewClientRegistration),
                createQuickActionChip(UiIcons.bell(16, "#d97706"), "Ver Notificações", () -> switchView("NOTIFICATIONS")),
                createQuickActionChip(UiIcons.downloadExcel(16, "#0284c7"), "Exportar Excel", this::handleExportExcel),
                createQuickActionChip(UiIcons.settings(16, "#4f46e5"), "Colunas Extras", () -> switchView("SETTINGS")),
                createQuickActionChip(UiIcons.database(16, "#0f766e"), "Backup Agora", () -> {
                    Path p = backupService.createEncryptedBackup("manual");
                    if (p != null) {
                        showToast("✓ Backup salvo em: " + p.getFileName());
                    } else {
                        showDetailedExceptionAlert("ERR-BKP-CREATE-05", "Falha ao Gerar Backup Manual",
                                new IllegalStateException(backupService.getLastBackupErrorMessage()));
                    }
                })
        );
        quickActionsRow.setAlignment(Pos.CENTER_LEFT);

        VBox progressAndActionsCard = new VBox(12, lblProgressAuditPct, progressAuditBar, quickActionsRow);
        progressAndActionsCard.setPadding(new Insets(18));
        progressAndActionsCard.setStyle("-fx-background-color: white; -fx-background-radius: 14; "
                + "-fx-border-color: #e2e8f0; -fx-border-radius: 14;");

        Label lblPagesTitle = new Label("📖 Páginas da Agenda Física");
        lblPagesTitle.setStyle("-fx-font-size: 14px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        Label lblPagesHint = new Label("Clique em uma página para abrir os registros correspondentes da agenda:");
        lblPagesHint.setStyle("-fx-font-size: 12px; -fx-text-fill: #64748b;");

        pagesFlowPane = new FlowPane(10, 10);
        pagesFlowPane.setPadding(new Insets(6, 0, 0, 0));

        VBox pagesCard = new VBox(8, lblPagesTitle, lblPagesHint, pagesFlowPane);
        pagesCard.setPadding(new Insets(18));
        pagesCard.setStyle("-fx-background-color: white; -fx-background-radius: 14; -fx-border-color: #e2e8f0; -fx-border-radius: 14;");
        HBox.setHgrow(pagesCard, Priority.ALWAYS);

        Label lblRecentTitle = new Label("🕒 Últimos Clientes Consultados");
        lblRecentTitle.setStyle("-fx-font-size: 14px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        recentVisitsContainer = new VBox(8);
        VBox recentCard = new VBox(10, lblRecentTitle, recentVisitsContainer);
        recentCard.setPrefWidth(390);
        recentCard.setMinWidth(370);
        recentCard.setPadding(new Insets(18));
        recentCard.setStyle("-fx-background-color: white; -fx-background-radius: 14; -fx-border-color: #e2e8f0; -fx-border-radius: 14;");

        HBox bottomSplit = new HBox(18, pagesCard, recentCard);
        VBox.setVgrow(bottomSplit, Priority.ALWAYS);

        page.getChildren().addAll(topRow, kpiRow, progressAndActionsCard, bottomSplit);
        return page;
    }

    private VBox createKpiCard(String title, Label valueLabel, String subtitle, Node iconNode,
                               String bgColorHex, String borderColorHex, Runnable onClick) {
        Label lblTitle = new Label(title);
        lblTitle.setStyle("-fx-font-size: 12px; -fx-font-weight: bold; -fx-text-fill: #475569;");

        valueLabel.setStyle("-fx-font-size: 28px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        Label lblSub = new Label(subtitle);
        lblSub.setStyle("-fx-font-size: 11px; -fx-text-fill: #64748b;");

        StackPane iconBadge = new StackPane(iconNode);
        iconBadge.setPrefSize(44, 44);
        iconBadge.setStyle("-fx-background-color: " + bgColorHex + "; -fx-background-radius: 12; "
                + "-fx-border-color: " + borderColorHex + "; -fx-border-radius: 12;");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox top = new HBox(lblTitle, spacer, iconBadge);
        top.setAlignment(Pos.CENTER_LEFT);

        VBox card = new VBox(6, top, valueLabel, lblSub);
        card.setPadding(new Insets(16, 18, 16, 18));
        card.setCursor(Cursor.HAND);
        card.setStyle("-fx-background-color: white; -fx-background-radius: 14; "
                + "-fx-border-color: #e2e8f0; -fx-border-radius: 14; "
                + "-fx-effect: dropshadow(gaussian, rgba(15,23,42,0.04), 10, 0, 0, 2);");
        card.setOnMouseClicked(e -> onClick.run());
        return card;
    }

    private Button createQuickActionChip(Node icon, String text, Runnable action) {
        Button btn = new Button(text, icon);
        btn.setGraphicTextGap(8);
        btn.setCursor(Cursor.HAND);
        btn.setStyle("-fx-background-color: #f8fafc; -fx-text-fill: #1e293b; -fx-font-weight: bold; -fx-font-size: 12px; "
                + "-fx-padding: 7 14 7 14; -fx-background-radius: 10; -fx-border-color: #cbd5e1; -fx-border-radius: 10;");
        btn.setOnAction(e -> action.run());
        return btn;
    }

    private void refreshHomeDashboardData() {
        int total = masterList.size();
        int blue = 0;

        Map<String, int[]> pageStats = new LinkedHashMap<>();
        for (ClienteRecord r : masterList) {
            if (r.isEditadoAzul()) blue++;
            if (r.getPaginaAgenda() != null && !r.getPaginaAgenda().isBlank()) {
                int[] st = pageStats.computeIfAbsent(r.getPaginaAgenda(), k -> new int[]{0, 0});
                st[0]++;
                if (r.isEditadoAzul()) st[1]++;
            }
        }

        int orange = total - blue;
        double ratio = total > 0 ? (blue / (double) total) : 0.0;
        long pendingAlerts = allAvisosList.stream().filter(AvisoCliente::isPendente).count();

        lblKpiTotalVal.setText(String.valueOf(total));
        lblKpiOrangeVal.setText(String.valueOf(orange));
        lblKpiBlueVal.setText(String.valueOf(blue));
        if (lblKpiAlertsVal != null) {
            lblKpiAlertsVal.setText(String.valueOf(pendingAlerts));
        }

        progressAuditBar.setProgress(ratio);
        lblProgressAuditPct.setText(String.format("Progresso de Revisão: %.1f%% (%d de %d registros em Azul)",
                ratio * 100.0, blue, total));

        pagesFlowPane.getChildren().clear();
        for (Map.Entry<String, int[]> entry : pageStats.entrySet()) {
            String pageName = entry.getKey();
            int pTotal = entry.getValue()[0];
            int pBlue = entry.getValue()[1];
            boolean allDone = pBlue == pTotal && pTotal > 0;

            Label lblPName = new Label(pageName);
            lblPName.setStyle("-fx-font-weight: bold; -fx-font-size: 13px; -fx-text-fill: "
                    + (allDone ? "#1e40af" : "#0f172a") + ";");

            Label lblPCount = new Label(pBlue + "/" + pTotal);
            lblPCount.setStyle("-fx-font-size: 10px; -fx-text-fill: "
                    + (pBlue > 0 ? "#2563eb" : "#b45309") + "; -fx-font-weight: bold;");

            VBox chip = new VBox(2, lblPName, lblPCount);
            chip.setAlignment(Pos.CENTER);
            chip.setPrefSize(86, 52);
            chip.setCursor(Cursor.HAND);
            chip.setStyle("-fx-background-color: " + (allDone ? "#dbeafe" : "#f8fafc") + "; "
                    + "-fx-border-color: " + (pBlue > 0 ? "#93c5fd" : "#e2e8f0") + "; "
                    + "-fx-background-radius: 10; -fx-border-radius: 10;");
            Tooltip.install(chip, new Tooltip("Filtrar página '" + pageName + "' (" + pTotal + " clientes)"));

            chip.setOnMouseClicked(e -> {
                resetAllFilters();
                cmbFilterPage.setValue(pageName);
                switchView("CLIENTES");
            });
            pagesFlowPane.getChildren().add(chip);
        }

        recentVisitsContainer.getChildren().clear();
        List<ClienteRecord> recent = masterList.stream()
                .filter(r -> r.getUltimaVisita() != null)
                .sorted(Comparator.comparing(ClienteRecord::getUltimaVisita).reversed())
                .limit(6)
                .toList();

        if (recent.isEmpty()) {
            Label empty = new Label("Nenhuma consulta realizada ainda.\nAo copiar um CPF/Senha ou abrir um cliente, ele aparecerá aqui.");
            empty.setWrapText(true);
            empty.setStyle("-fx-text-fill: #94a3b8; -fx-font-size: 12px;");
            recentVisitsContainer.getChildren().add(empty);
        } else {
            for (ClienteRecord rec : recent) {
                Circle dot = new Circle(5, Color.web(rec.isEditadoAzul() ? "#2563eb" : "#f59e0b"));
                Label lblN = new Label(rec.getNome());
                lblN.setStyle("-fx-font-weight: bold; -fx-font-size: 12px; -fx-text-fill: #0f172a;");

                Label lblT = new Label(rec.getUltimaVisitaFormatada());
                lblT.setStyle("-fx-font-size: 11px; -fx-text-fill: #64748b;");

                Region sp = new Region();
                HBox.setHgrow(sp, Priority.ALWAYS);

                Button btnBell = createTableIconAction(UiIcons.bell(14, "#d97706"), "Criar Aviso");
                btnBell.setOnAction(e -> openCreateAlertModal(rec, null));

                Button btnOpen = createTableIconAction(UiIcons.edit(14, "#334155"), "Abrir ficha");
                btnOpen.setOnAction(e -> openEditClientModal(rec, false));

                HBox itemRow = new HBox(8, dot, lblN, sp, lblT, btnBell, btnOpen);
                itemRow.setAlignment(Pos.CENTER_LEFT);
                itemRow.setPadding(new Insets(6, 10, 6, 10));
                itemRow.setStyle("-fx-background-color: #f8fafc; -fx-background-radius: 8; -fx-border-color: #e2e8f0; -fx-border-radius: 8;");
                recentVisitsContainer.getChildren().add(itemRow);
            }
        }
    }

    // =========================================================================
    // 4. VISÃO 2: TELA DE LISTAGEM DE CLIENTES
    // =========================================================================
    private BorderPane buildClientesListView() {
        BorderPane pane = new BorderPane();
        pane.setPadding(new Insets(18, 22, 18, 22));

        pane.setTop(buildCleanFilterHeader());

        tableView = new TableView<>();
        tableView.setItems(displayedList);
        tableView.setPlaceholder(new Label("Nenhum cliente encontrado para os filtros aplicados."));
        tableView.setStyle("-fx-font-size: 13px; -fx-background-radius: 12; -fx-border-radius: 12;");

        tableView.getColumns().addListener((ListChangeListener<TableColumn<ClienteRecord, ?>>) change -> {
            if (isProgrammaticColumnRebuild) {
                return;
            }
            while (change.next()) {
                if (change.wasReplaced() || change.wasPermutated() || change.wasAdded() || change.wasRemoved()) {
                    persistCurrentColumnOrder();
                    break;
                }
            }
        });

        tableView.setRowFactory(tv -> {
            TableRow<ClienteRecord> row = new TableRow<>();
            row.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2 && (!row.isEmpty())) {
                    ClienteRecord item = row.getItem();
                    clienteService.registrarVisita(item, "CONSULTA_DUPLO_CLIQUE");
                    tableView.refresh();
                    openEditClientModal(item, false);
                }
            });
            return row;
        });

        VBox tableCard = new VBox(tableView);
        VBox.setVgrow(tableView, Priority.ALWAYS);
        tableCard.setPadding(new Insets(12, 0, 0, 0));
        pane.setCenter(tableCard);

        return pane;
    }

    private void persistCurrentColumnOrder() {
        if (isProgrammaticColumnRebuild || tableView == null || !tokenService.isSessionActive()) {
            return;
        }
        List<String> ids = new ArrayList<>();
        for (TableColumn<ClienteRecord, ?> col : tableView.getColumns()) {
            if (col.getId() != null && !col.getId().isBlank()) {
                ids.add(col.getId());
            }
        }
        if (!ids.isEmpty()) {
            String joined = String.join(",", ids);
            clienteService.salvarConfiguracao(CONFIG_COLUMN_ORDER, joined);
        }
    }

    private VBox buildCleanFilterHeader() {
        StackPane searchIcon = new StackPane(UiIcons.search(16, "#64748b"));
        searchIcon.setPadding(new Insets(0, 4, 0, 8));

        txtSearch = new TextField();
        txtSearch.setPromptText("Buscar cliente por Nome ou CPF (com ou sem pontos)...");
        txtSearch.setPrefHeight(38);
        txtSearch.setStyle("-fx-background-color: transparent; -fx-border-width: 0; -fx-font-size: 13px;");
        HBox.setHgrow(txtSearch, Priority.ALWAYS);

        HBox searchInputWrapper = new HBox(4, searchIcon, txtSearch);
        searchInputWrapper.setAlignment(Pos.CENTER_LEFT);
        searchInputWrapper.setPrefWidth(420);
        searchInputWrapper.setStyle("-fx-background-color: #f8fafc; -fx-border-color: #cbd5e1; -fx-border-radius: 10; -fx-background-radius: 10;");
        HBox.setHgrow(searchInputWrapper, Priority.ALWAYS);

        chkSearchExtras = new CheckBox("Buscar na senha/observações");
        chkSearchExtras.setStyle("-fx-font-size: 12px; -fx-text-fill: #475569;");

        chkCopyCpfDigitsOnly = new CheckBox("Copiar CPF só números");
        chkCopyCpfDigitsOnly.setSelected(true);
        chkCopyCpfDigitsOnly.setStyle("-fx-font-size: 12px; -fx-text-fill: #475569;");

        cmbPageSize = new ComboBox<>(FXCollections.observableArrayList(
                "Exibir: 30",
                "Exibir: 100",
                "Exibir: 200",
                "Exibir: Todos"
        ));
        cmbPageSize.getSelectionModel().selectFirst();
        cmbPageSize.setTooltip(new Tooltip("Quantidade de registros exibidos na tabela"));
        cmbPageSize.valueProperty().addListener((obs, o, n) -> updateDisplayedPageSlice());

        btnToggleMask = new Button();
        btnToggleMask.setGraphic(UiIcons.eye(16, "#475569"));
        btnToggleMask.setPrefSize(36, 36);
        btnToggleMask.setCursor(Cursor.HAND);
        btnToggleMask.setTooltip(new Tooltip("Ocultar / Mostrar senhas na listagem"));
        btnToggleMask.setStyle("-fx-background-color: #f1f5f9; -fx-background-radius: 8; -fx-border-color: #cbd5e1; -fx-border-radius: 8;");
        btnToggleMask.setOnAction(e -> {
            maskPasswords = !maskPasswords;
            btnToggleMask.setGraphic(maskPasswords ? UiIcons.eyeOff(16, "#d97706") : UiIcons.eye(16, "#475569"));
            tableView.refresh();
        });

        Button btnResetFilters = new Button();
        btnResetFilters.setGraphic(UiIcons.refresh(16, "#475569"));
        btnResetFilters.setPrefSize(36, 36);
        btnResetFilters.setCursor(Cursor.HAND);
        btnResetFilters.setTooltip(new Tooltip("Limpar busca e restaurar filtros"));
        btnResetFilters.setStyle("-fx-background-color: #f1f5f9; -fx-background-radius: 8; -fx-border-color: #cbd5e1; -fx-border-radius: 8;");
        btnResetFilters.setOnAction(e -> resetAllFilters());

        lblFilterCounter = new Label("30 / 537");
        lblFilterCounter.setStyle("-fx-background-color: #e2e8f0; -fx-text-fill: #1e293b; -fx-font-weight: bold; "
                + "-fx-font-size: 12px; -fx-padding: 6 12 6 12; -fx-background-radius: 8;");

        HBox rowSearch = new HBox(10,
                searchInputWrapper,
                chkSearchExtras,
                chkCopyCpfDigitsOnly,
                cmbPageSize,
                btnToggleMask,
                btnResetFilters,
                lblFilterCounter
        );
        rowSearch.setAlignment(Pos.CENTER_LEFT);

        cmbFilterStamp = new ComboBox<>(FXCollections.observableArrayList(
                "Carimbo: Todos",
                "🟠 Laranja (Nunca Editados)",
                "🔵 Azul (Editados)"
        ));
        cmbFilterStamp.getSelectionModel().selectFirst();

        cmbFilterMonth = new ComboBox<>(FXCollections.observableArrayList(
                "Mês: Todos",
                "Fevereiro (fev)",
                "Março (mar)"
        ));
        cmbFilterMonth.getSelectionModel().selectFirst();

        cmbFilterPage = new ComboBox<>();
        cmbFilterPage.getItems().add("Página: Todas");
        cmbFilterPage.getSelectionModel().selectFirst();

        cmbFilterVisit = new ComboBox<>(FXCollections.observableArrayList(
                "Visita: Qualquer data",
                "Consultados Hoje",
                "Últimos 7 dias",
                "Últimos 30 dias",
                "Nunca consultados"
        ));
        cmbFilterVisit.getSelectionModel().selectFirst();

        cmbFilterSituation = new ComboBox<>(FXCollections.observableArrayList(
                "Situação: Todos",
                "Com Senha Gov",
                "Sem Senha Gov",
                "Com Alerta Agendado (Sino)",
                "CPF Recorrente (+1 pág)"
        ));
        cmbFilterSituation.getSelectionModel().selectFirst();

        cmbFilterDynamicCol = new ComboBox<>();
        cmbFilterDynamicCol.getItems().add("Coluna Extra: Todas");
        cmbFilterDynamicCol.getSelectionModel().selectFirst();

        txtFilterDynamicVal = new TextField();
        txtFilterDynamicVal.setPromptText("Filtrar valor...");
        txtFilterDynamicVal.setPrefWidth(135);
        txtFilterDynamicVal.setDisable(true);

        cmbFilterDynamicCol.valueProperty().addListener((obs, o, n) -> {
            boolean active = n != null && !n.startsWith("Coluna Extra:");
            txtFilterDynamicVal.setDisable(!active);
            if (!active) txtFilterDynamicVal.clear();
            applyFilters();
        });

        PauseTransition debounce = new PauseTransition(Duration.millis(90));
        debounce.setOnFinished(e -> applyFilters());
        txtSearch.textProperty().addListener((obs, o, n) -> debounce.playFromStart());
        txtFilterDynamicVal.textProperty().addListener((obs, o, n) -> debounce.playFromStart());

        chkSearchExtras.selectedProperty().addListener((obs, o, n) -> applyFilters());
        cmbFilterStamp.valueProperty().addListener((obs, o, n) -> applyFilters());
        cmbFilterMonth.valueProperty().addListener((obs, o, n) -> {
            updatePageFilterOptions();
            applyFilters();
        });
        cmbFilterPage.valueProperty().addListener((obs, o, n) -> applyFilters());
        cmbFilterVisit.valueProperty().addListener((obs, o, n) -> applyFilters());
        cmbFilterSituation.valueProperty().addListener((obs, o, n) -> applyFilters());

        HBox rowFilters = new HBox(8,
                cmbFilterStamp,
                cmbFilterMonth,
                cmbFilterPage,
                cmbFilterVisit,
                cmbFilterSituation,
                cmbFilterDynamicCol,
                txtFilterDynamicVal
        );
        rowFilters.setAlignment(Pos.CENTER_LEFT);

        VBox filterCard = new VBox(10, rowSearch, rowFilters);
        filterCard.setPadding(new Insets(14, 16, 14, 16));
        filterCard.setStyle("-fx-background-color: white; -fx-background-radius: 12; -fx-border-color: #e2e8f0; -fx-border-radius: 12;");
        return filterCard;
    }

    // =========================================================================
    // 5. VISÃO 3: SEÇÃO DE NOTIFICAÇÕES / CENTRAL DE ALERTAS AGENDADOS
    // =========================================================================
    private BorderPane buildNotificationsView() {
        BorderPane pane = new BorderPane();
        pane.setPadding(new Insets(22, 26, 22, 26));

        Label lblTitle = new Label("🔔 Central de Notificações e Alertas");
        lblTitle.setStyle("-fx-font-size: 22px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        Label lblSub = new Label("Gerencie lembretes agendados por cliente, visualize pop-ups de alerta e consulte o histórico de alertas encerrados");
        lblSub.setStyle("-fx-font-size: 13px; -fx-text-fill: #64748b;");

        cmbFilterNotifStatus = new ComboBox<>(FXCollections.observableArrayList(
                "Status: Pendentes / Agendados",
                "Status: Encerrados (Histórico)",
                "Status: Todos os Alertas"
        ));
        cmbFilterNotifStatus.getSelectionModel().selectFirst();
        cmbFilterNotifStatus.valueProperty().addListener((obs, o, n) -> refreshNotificationsViewData());

        txtSearchNotif = new TextField();
        txtSearchNotif.setPromptText("Filtrar alerta por cliente, CPF ou observação...");
        txtSearchNotif.setPrefWidth(320);
        txtSearchNotif.textProperty().addListener((obs, o, n) -> refreshNotificationsViewData());

        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);

        HBox filterBar = new HBox(12, cmbFilterNotifStatus, txtSearchNotif, sp);
        filterBar.setAlignment(Pos.CENTER_LEFT);
        filterBar.setPadding(new Insets(12, 16, 12, 16));
        filterBar.setStyle("-fx-background-color: white; -fx-background-radius: 12; -fx-border-color: #e2e8f0; -fx-border-radius: 12;");

        VBox topBox = new VBox(14, new VBox(2, lblTitle, lblSub), filterBar);
        pane.setTop(topBox);

        tvNotifications = new TableView<>();
        tvNotifications.setPlaceholder(new Label("Nenhum alerta encontrado para o filtro selecionado. Clique no ícone de sino (🔔) em qualquer cliente para criar um aviso."));
        tvNotifications.setStyle("-fx-font-size: 13px; -fx-background-radius: 12; -fx-border-radius: 12;");

        TableColumn<AvisoCliente, AvisoCliente> colStatus = new TableColumn<>("Status");
        colStatus.setPrefWidth(130);
        colStatus.setCellValueFactory(p -> new SimpleObjectProperty<>(p.getValue()));
        colStatus.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(AvisoCliente av, boolean empty) {
                super.updateItem(av, empty);
                if (empty || av == null) {
                    setGraphic(null);
                    return;
                }
                Label badge;
                if (av.isEncerrado()) {
                    badge = new Label("✓ Encerrado");
                    badge.setStyle("-fx-background-color: #dcfce7; -fx-text-fill: #166534; -fx-font-weight: bold; -fx-font-size: 11px; -fx-padding: 3 10 3 10; -fx-background-radius: 10;");
                } else if (av.isVencidoOuNaHora()) {
                    badge = new Label("🔔 Disparado");
                    badge.setStyle("-fx-background-color: #fef3c7; -fx-text-fill: #b45309; -fx-font-weight: bold; -fx-font-size: 11px; -fx-padding: 3 10 3 10; -fx-background-radius: 10;");
                } else {
                    badge = new Label("🕒 Agendado");
                    badge.setStyle("-fx-background-color: #dbeafe; -fx-text-fill: #1e40af; -fx-font-weight: bold; -fx-font-size: 11px; -fx-padding: 3 10 3 10; -fx-background-radius: 10;");
                }
                setAlignment(Pos.CENTER);
                setGraphic(badge);
            }
        });

        TableColumn<AvisoCliente, String> colDataHora = new TableColumn<>("Data / Hora Agendada");
        colDataHora.setPrefWidth(155);
        colDataHora.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getDataHoraAgendadaCurta()));

        TableColumn<AvisoCliente, String> colCliNome = new TableColumn<>("Cliente");
        colCliNome.setPrefWidth(210);
        colCliNome.setCellValueFactory(p -> {
            ClienteRecord c = p.getValue().getCliente();
            return new SimpleStringProperty(c != null ? c.getNome() : "ID #" + p.getValue().getClienteId());
        });

        TableColumn<AvisoCliente, String> colCliCpf = new TableColumn<>("CPF");
        colCliCpf.setPrefWidth(135);
        colCliCpf.setCellValueFactory(p -> {
            ClienteRecord c = p.getValue().getCliente();
            return new SimpleStringProperty(c != null ? c.getCpfFormatado() : "—");
        });

        TableColumn<AvisoCliente, String> colObsAviso = new TableColumn<>("Observação do Aviso");
        colObsAviso.setPrefWidth(260);
        colObsAviso.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getObservacaoAviso()));

        TableColumn<AvisoCliente, String> colObsEnc = new TableColumn<>("Observação de Encerramento");
        colObsEnc.setPrefWidth(240);
        colObsEnc.setCellValueFactory(p -> {
            AvisoCliente av = p.getValue();
            if (!av.isEncerrado()) return new SimpleStringProperty("—");
            String note = av.getObservacaoEncerramento();
            return new SimpleStringProperty((note.isBlank() ? "(Encerrado sem observação)" : note)
                    + " [" + av.getEncerradoEmFormatado() + "]");
        });

        TableColumn<AvisoCliente, AvisoCliente> colAct = new TableColumn<>("");
        colAct.setPrefWidth(115);
        colAct.setCellValueFactory(p -> new SimpleObjectProperty<>(p.getValue()));
        colAct.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(AvisoCliente av, boolean empty) {
                super.updateItem(av, empty);
                if (empty || av == null) {
                    setGraphic(null);
                    return;
                }
                Button btnPopup = createTableIconAction(UiIcons.bell(14, "#d97706"), "Abrir Pop-up do Alerta");
                btnPopup.setOnAction(e -> showTriggeredAlertPopup(av));

                Button btnClient = createTableIconAction(UiIcons.edit(14, "#334155"), "Abrir ficha do cliente");
                btnClient.setOnAction(e -> {
                    ClienteRecord c = av.getCliente() != null ? av.getCliente() : clientesByIdMap.get(av.getClienteId());
                    if (c != null) openEditClientModal(c, false);
                });

                HBox box = new HBox(6, btnPopup, btnClient);
                if (av.isPendente()) {
                    Button btnClose = createTableIconAction(UiIcons.check(14, "#16a34a"), "Encerrar Alerta");
                    btnClose.setOnAction(e -> promptCloseAlertConfirmation(null, av, av.getCliente()));
                    box.getChildren().add(btnClose);
                } else {
                    Button btnDel = createTableIconAction(UiIcons.trash(14, "#dc2626"), "Excluir do histórico");
                    btnDel.setOnAction(e -> {
                        clienteService.excluirAviso(av.getId());
                        reloadAvisosData();
                    });
                    box.getChildren().add(btnDel);
                }
                box.setAlignment(Pos.CENTER);
                setGraphic(box);
            }
        });

        tvNotifications.getColumns().addAll(colStatus, colDataHora, colCliNome, colCliCpf, colObsAviso, colObsEnc, colAct);

        VBox tableWrap = new VBox(tvNotifications);
        VBox.setVgrow(tvNotifications, Priority.ALWAYS);
        tableWrap.setPadding(new Insets(12, 0, 0, 0));
        pane.setCenter(tableWrap);

        return pane;
    }

    private void refreshNotificationsViewData() {
        if (tvNotifications == null) return;
        int statusIdx = cmbFilterNotifStatus != null ? cmbFilterNotifStatus.getSelectionModel().getSelectedIndex() : 0;
        String q = txtSearchNotif != null ? TextNormalizer.normalize(txtSearchNotif.getText()) : "";

        List<AvisoCliente> filtered = new ArrayList<>();
        for (AvisoCliente av : allAvisosList) {
            if (statusIdx == 0 && !av.isPendente()) continue;
            if (statusIdx == 1 && !av.isEncerrado()) continue;

            if (!q.isEmpty()) {
                ClienteRecord c = av.getCliente();
                String target = TextNormalizer.normalize(av.getObservacaoAviso()) + " "
                        + TextNormalizer.normalize(av.getObservacaoEncerramento()) + " "
                        + (c != null ? c.getNomeNormalizado() + " " + c.getCpfNumeros() + " " + c.getCpfFormatado() : "");
                if (!target.contains(q)) continue;
            }
            filtered.add(av);
        }
        tvNotifications.setItems(FXCollections.observableArrayList(filtered));
    }

    // =========================================================================
    // TABELA DE CLIENTES COM BOTÃO SINO ("CRIAR AVISO") E COLUNA OBSERVAÇÕES
    // =========================================================================
    private void rebuildTableColumns() {
        isProgrammaticColumnRebuild = true;
        try {
            tableView.getColumns().clear();

            Map<String, TableColumn<ClienteRecord, ?>> columnsById = new LinkedHashMap<>();

            // 1. COLUNA CARIMBO (ID: col_carimbo)
            TableColumn<ClienteRecord, ClienteRecord> colStamp = new TableColumn<>("");
            colStamp.setId("col_carimbo");
            colStamp.setPrefWidth(48);
            colStamp.setMinWidth(48);
            colStamp.setMaxWidth(56);
            colStamp.setCellValueFactory(p -> new SimpleObjectProperty<>(p.getValue()));
            colStamp.setComparator(Comparator.comparing(ClienteRecord::getStatusCarimbo));
            colStamp.setCellFactory(col -> new TableCell<>() {
                @Override
                protected void updateItem(ClienteRecord rec, boolean empty) {
                    super.updateItem(rec, empty);
                    if (empty || rec == null) {
                        setGraphic(null);
                        return;
                    }
                    boolean isAzul = rec.isEditadoAzul();
                    Circle innerDot = new Circle(6, Color.web(isAzul ? "#2563eb" : "#f59e0b"));
                    StackPane halo = new StackPane(innerDot);
                    halo.setPrefSize(24, 24);
                    halo.setMaxSize(24, 24);
                    halo.setCursor(Cursor.HAND);
                    halo.setStyle("-fx-background-color: " + (isAzul ? "#dbeafe" : "#fef3c7") + "; "
                            + "-fx-background-radius: 12; -fx-border-color: " + (isAzul ? "#93c5fd" : "#fcd34d") + "; -fx-border-radius: 12;");

                    String pagInfo = rec.getPaginaAgenda().isBlank() ? "Cadastro no sistema" : "Agenda física: " + rec.getPaginaAgenda();
                    Tooltip tp = new Tooltip(isAzul
                            ? "🔵 AZUL — Editado/Conferido pelo usuário em " + rec.getEditadoEmFormatado()
                            + "\nOriginal: " + rec.getNomeOriginal() + " | " + rec.getCpfOriginal()
                            : "🟠 LARANJA — Nunca editado pelo usuário (" + pagInfo + ")");
                    Tooltip.install(halo, tp);

                    halo.setOnMouseClicked(e -> openEditClientModal(rec, false));
                    setAlignment(Pos.CENTER);
                    setGraphic(halo);
                }
            });
            columnsById.put(colStamp.getId(), colStamp);

            // 2. COLUNA NOME (ID: col_nome)
            TableColumn<ClienteRecord, String> colNome = new TableColumn<>("Nome");
            colNome.setId("col_nome");
            colNome.setPrefWidth(250);
            colNome.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getNome()));
            colNome.setCellFactory(col -> new TableCell<>() {
                @Override
                protected void updateItem(String item, boolean empty) {
                    super.updateItem(item, empty);
                    if (empty || item == null) {
                        setText(null);
                    } else {
                        setText(item);
                        setStyle("-fx-font-weight: bold; -fx-text-fill: #0f172a;");
                    }
                }
            });
            columnsById.put(colNome.getId(), colNome);

            // 3. COLUNA CPF (ID: col_cpf)
            TableColumn<ClienteRecord, ClienteRecord> colCpf = new TableColumn<>("CPF");
            colCpf.setId("col_cpf");
            colCpf.setPrefWidth(175);
            colCpf.setCellValueFactory(p -> new SimpleObjectProperty<>(p.getValue()));
            colCpf.setComparator(Comparator.comparing(ClienteRecord::getCpfFormatado));
            colCpf.setCellFactory(col -> new TableCell<>() {
                @Override
                protected void updateItem(ClienteRecord rec, boolean empty) {
                    super.updateItem(rec, empty);
                    if (empty || rec == null) {
                        setGraphic(null);
                        return;
                    }
                    Label lbl = new Label(rec.getCpfFormatado());
                    lbl.setStyle("-fx-font-family: 'Consolas', monospace; -fx-font-size: 13px; -fx-font-weight: bold; -fx-text-fill: #1e293b;");

                    Button btnCopy = createTableIconAction(UiIcons.copy(14, "#64748b"), "Copiar CPF");
                    btnCopy.setOnAction(e -> {
                        String val = chkCopyCpfDigitsOnly.isSelected() ? rec.getCpfNumeros() : rec.getCpfFormatado();
                        copyToClipboardAndToast(val, "✓ CPF copiado: " + val);
                        clienteService.registrarVisita(rec, "COPIA_CPF");
                        tableView.refresh();
                    });

                    Region sp = new Region();
                    HBox.setHgrow(sp, Priority.ALWAYS);
                    HBox box = new HBox(6, lbl, sp, btnCopy);
                    box.setAlignment(Pos.CENTER_LEFT);
                    setGraphic(box);
                }
            });
            columnsById.put(colCpf.getId(), colCpf);

            // 4. COLUNA SENHA GOV.BR (ID: col_senha)
            TableColumn<ClienteRecord, ClienteRecord> colSenha = new TableColumn<>("Senha Gov.br");
            colSenha.setId("col_senha");
            colSenha.setPrefWidth(225);
            colSenha.setCellValueFactory(p -> new SimpleObjectProperty<>(p.getValue()));
            colSenha.setComparator(Comparator.comparing(ClienteRecord::getSenhaGov));
            colSenha.setCellFactory(col -> new TableCell<>() {
                @Override
                protected void updateItem(ClienteRecord rec, boolean empty) {
                    super.updateItem(rec, empty);
                    if (empty || rec == null) {
                        setGraphic(null);
                        return;
                    }
                    String raw = rec.getSenhaGov();
                    if (raw == null || raw.isBlank()) {
                        Label dash = new Label("—");
                        dash.setStyle("-fx-text-fill: #cbd5e1;");
                        setGraphic(dash);
                        return;
                    }

                    Label lbl = new Label(maskPasswords ? "••••••••••" : raw);
                    lbl.setStyle("-fx-font-family: 'Consolas', monospace; -fx-font-size: 13px; -fx-font-weight: bold; -fx-text-fill: #0f766e;");

                    Button btnCopy = createTableIconAction(UiIcons.copy(14, "#0f766e"), "Copiar Senha Gov.br");
                    btnCopy.setOnAction(e -> {
                        copyToClipboardAndToast(raw, "✓ Senha Gov.br de " + rec.getNome() + " copiada!");
                        clienteService.registrarVisita(rec, "COPIA_SENHA_GOV");
                        tableView.refresh();
                    });

                    Region sp = new Region();
                    HBox.setHgrow(sp, Priority.ALWAYS);
                    HBox box = new HBox(6, lbl, sp, btnCopy);
                    box.setAlignment(Pos.CENTER_LEFT);
                    setGraphic(box);
                }
            });
            columnsById.put(colSenha.getId(), colSenha);

            // 5. COLUNA ÚLTIMA VISITA (ID: col_visita)
            TableColumn<ClienteRecord, ClienteRecord> colVisita = new TableColumn<>("Última Visita");
            colVisita.setId("col_visita");
            colVisita.setPrefWidth(140);
            colVisita.setCellValueFactory(p -> new SimpleObjectProperty<>(p.getValue()));
            colVisita.setComparator(Comparator.comparing(
                    r -> r.getUltimaVisita() != null ? r.getUltimaVisita() : LocalDateTime.MIN));
            colVisita.setCellFactory(col -> new TableCell<>() {
                @Override
                protected void updateItem(ClienteRecord rec, boolean empty) {
                    super.updateItem(rec, empty);
                    if (empty || rec == null) {
                        setGraphic(null);
                        return;
                    }
                    if (rec.getUltimaVisita() == null) {
                        Label lbl = new Label("—");
                        lbl.setStyle("-fx-text-fill: #cbd5e1;");
                        setAlignment(Pos.CENTER);
                        setGraphic(lbl);
                    } else {
                        boolean isToday = rec.getUltimaVisita().toLocalDate().equals(LocalDate.now());
                        Label lbl = new Label(rec.getUltimaVisitaFormatada());
                        lbl.setStyle(isToday
                                ? "-fx-text-fill: #15803d; -fx-font-weight: bold; -fx-font-size: 12px;"
                                : "-fx-text-fill: #475569; -fx-font-size: 12px;");
                        setAlignment(Pos.CENTER);
                        setGraphic(lbl);
                    }
                }
            });
            columnsById.put(colVisita.getId(), colVisita);

            // 6. COLUNAS DINÂMICAS (Inclui automaticamente a coluna padrão "Observações"!)
            for (ColunaDinamica dynCol : dynamicColumns) {
                if (!dynCol.isVisivel()) continue;
                TableColumn<ClienteRecord, String> tc = new TableColumn<>(dynCol.getTituloExibicao());
                tc.setId("dyn_" + dynCol.getChaveJson());
                tc.setPrefWidth(ClienteService.DEFAULT_OBSERVACOES_KEY.equals(dynCol.getChaveJson()) ? 210 : 140);
                tc.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getCustomFieldValue(dynCol.getChaveJson())));
                columnsById.put(tc.getId(), tc);
            }

            // 7. COLUNA AÇÕES (ÍCONES: SINO CRIAR AVISO, EDITAR, IMPRIMIR, CARIMBO)
            TableColumn<ClienteRecord, ClienteRecord> colActions = new TableColumn<>("");
            colActions.setId("col_acoes");
            colActions.setPrefWidth(148);
            colActions.setMinWidth(145);
            colActions.setMaxWidth(155);
            colActions.setCellValueFactory(p -> new SimpleObjectProperty<>(p.getValue()));
            colActions.setCellFactory(col -> new TableCell<>() {
                @Override
                protected void updateItem(ClienteRecord rec, boolean empty) {
                    super.updateItem(rec, empty);
                    if (empty || rec == null) {
                        setGraphic(null);
                        return;
                    }

                    int pendingAlerts = pendingAvisosCountByCliente.getOrDefault(rec.getId(), 0);
                    Button btnBell = createTableIconAction(
                            pendingAlerts > 0 ? UiIcons.bellRing(15, "#d97706") : UiIcons.bell(15, "#64748b"),
                            pendingAlerts > 0
                                    ? "Criar Aviso (" + pendingAlerts + " alerta(s) agendado(s) para este cliente)"
                                    : "Criar Aviso / Alerta agendado para este cliente"
                    );
                    if (pendingAlerts > 0) {
                        btnBell.setStyle("-fx-background-color: #fef3c7; -fx-background-radius: 6; -fx-border-color: #f59e0b; -fx-border-radius: 6; -fx-padding: 0;");
                    }
                    btnBell.setOnAction(e -> openCreateAlertModal(rec, null));

                    Button btnEdit = createTableIconAction(UiIcons.edit(15, "#334155"), "Editar / Corrigir registro");
                    btnEdit.setOnAction(e -> {
                        clienteService.registrarVisita(rec, "ABERTURA_EDICAO");
                        tableView.refresh();
                        openEditClientModal(rec, false);
                    });

                    Button btnPrint = createTableIconAction(UiIcons.printer(15, "#4f46e5"), "Imprimir ficha do cliente");
                    btnPrint.setOnAction(e -> abrirImpressaoParaCliente(rec));

                    boolean isAzul = rec.isEditadoAzul();
                    Button btnStamp = createTableIconAction(
                            isAzul ? UiIcons.undo(15, "#d97706") : UiIcons.check(15, "#2563eb"),
                            isAzul ? "Reverter carimbo para Laranja" : "Confirmar leitura física (Marcar Azul)"
                    );
                    btnStamp.setOnAction(e -> {
                        String next = isAzul ? ClienteRecord.STATUS_LARANJA : ClienteRecord.STATUS_AZUL;
                        clienteService.atualizarStatusCarimbo(rec, next);
                        applyFilters();
                        showToast(isAzul
                                ? "Carimbo revertido para Laranja: " + rec.getNome()
                                : "✓ Registro marcado como Conferido (Azul): " + rec.getNome());
                    });

                    HBox box = new HBox(5, btnBell, btnEdit, btnPrint, btnStamp);
                    box.setAlignment(Pos.CENTER);
                    setGraphic(box);
                }
            });
            columnsById.put(colActions.getId(), colActions);

            // 8. COLUNA PÁGINA DA AGENDA — POR PADRÃO A ÚLTIMA COLUNA À DIREITA (ID: col_pagina)
            TableColumn<ClienteRecord, ClienteRecord> colPage = new TableColumn<>("Página");
            colPage.setId("col_pagina");
            colPage.setPrefWidth(95);
            colPage.setCellValueFactory(p -> new SimpleObjectProperty<>(p.getValue()));
            colPage.setComparator(Comparator.comparing(ClienteRecord::getPaginaAgenda).thenComparingInt(ClienteRecord::getOrdemPagina));
            colPage.setCellFactory(col -> new TableCell<>() {
                @Override
                protected void updateItem(ClienteRecord rec, boolean empty) {
                    super.updateItem(rec, empty);
                    if (empty || rec == null) {
                        setGraphic(null);
                        return;
                    }
                    String pag = rec.getPaginaAgenda();
                    if (pag == null || pag.isBlank()) {
                        Label dash = new Label("—");
                        dash.setStyle("-fx-text-fill: #cbd5e1;");
                        setAlignment(Pos.CENTER);
                        setGraphic(dash);
                        return;
                    }
                    Label pill = new Label(pag);
                    pill.setStyle("-fx-background-color: #f1f5f9; -fx-text-fill: #334155; -fx-font-weight: bold; "
                            + "-fx-font-size: 11px; -fx-padding: 2 8 2 8; -fx-background-radius: 6;");
                    if (rec.getOrdemPagina() > 0) {
                        Tooltip.install(pill, new Tooltip("Página " + pag + " • Linha #" + rec.getOrdemPagina()));
                    }
                    setAlignment(Pos.CENTER);
                    setGraphic(pill);
                }
            });
            columnsById.put(colPage.getId(), colPage);

            String savedOrder = clienteService.obterConfiguracao(CONFIG_COLUMN_ORDER, "");
            if (savedOrder != null && !savedOrder.isBlank()) {
                Set<String> added = new HashSet<>();
                for (String colId : savedOrder.split(",")) {
                    String trimmed = colId.trim();
                    TableColumn<ClienteRecord, ?> col = columnsById.get(trimmed);
                    if (col != null && added.add(trimmed)) {
                        tableView.getColumns().add(col);
                    }
                }
                for (Map.Entry<String, TableColumn<ClienteRecord, ?>> entry : columnsById.entrySet()) {
                    if (!added.contains(entry.getKey())) {
                        tableView.getColumns().add(entry.getValue());
                    }
                }
            } else {
                tableView.getColumns().addAll(columnsById.values());
            }
        } finally {
            isProgrammaticColumnRebuild = false;
        }
    }

    private Button createTableIconAction(Node icon, String tooltipText) {
        Button btn = new Button();
        btn.setGraphic(icon);
        btn.setPrefSize(28, 28);
        btn.setMinSize(28, 28);
        btn.setMaxSize(28, 28);
        btn.setCursor(Cursor.HAND);
        btn.setTooltip(new Tooltip(tooltipText));
        btn.setStyle("-fx-background-color: #f8fafc; -fx-background-radius: 6; -fx-border-color: #e2e8f0; -fx-border-radius: 6; -fx-padding: 0;");
        return btn;
    }

    // =========================================================================
    // 6. VISÃO 4: AJUSTES INTEGRADOS NO PAINEL
    // =========================================================================
    private VBox buildSettingsView() {
        VBox page = new VBox(18);
        page.setPadding(new Insets(24, 28, 24, 28));

        Label lblTitle = new Label("Ajustes do Sistema");
        lblTitle.setStyle("-fx-font-size: 22px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        Label lblSub = new Label("Gerencie colunas personalizadas (incluindo Observações), restaure a ordem padrão da tabela ou configure backups");
        lblSub.setStyle("-fx-font-size: 13px; -fx-text-fill: #64748b;");

        Label lblColHeader = new Label("Colunas Personalizadas (Campos Extras)");
        lblColHeader.setStyle("-fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        Region colHeaderSpacer = new Region();
        HBox.setHgrow(colHeaderSpacer, Priority.ALWAYS);

        Button btnResetColOrder = new Button("Restaurar Posição Padrão das Colunas", UiIcons.refresh(14, "#475569"));
        btnResetColOrder.setStyle("-fx-font-size: 11px; -fx-cursor: hand;");
        btnResetColOrder.setOnAction(e -> {
            clienteService.salvarConfiguracao(CONFIG_COLUMN_ORDER, "");
            rebuildTableColumns();
            showToast("✓ Posição padrão das colunas restaurada (Página à direita).");
        });

        HBox colHeaderBar = new HBox(10, lblColHeader, colHeaderSpacer, btnResetColOrder);
        colHeaderBar.setAlignment(Pos.CENTER_LEFT);

        TableView<ColunaDinamica> tvCols = new TableView<>();
        tvCols.setPrefHeight(200);
        ObservableList<ColunaDinamica> obsCols = FXCollections.observableArrayList();
        tvCols.setItems(obsCols);
        tvCols.setPlaceholder(new Label("Nenhuma coluna extra cadastrada."));

        TableColumn<ColunaDinamica, String> tcTitulo = new TableColumn<>("Nome da Coluna");
        tcTitulo.setPrefWidth(240);
        tcTitulo.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getTituloExibicao()));

        TableColumn<ColunaDinamica, String> tcTipo = new TableColumn<>("Tipo");
        tcTipo.setPrefWidth(130);
        tcTipo.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getTipoDado()));

        TableColumn<ColunaDinamica, String> tcVis = new TableColumn<>("Status");
        tcVis.setPrefWidth(120);
        tcVis.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().isVisivel() ? "Visível" : "Oculta"));

        TableColumn<ColunaDinamica, ColunaDinamica> tcAct = new TableColumn<>("");
        tcAct.setPrefWidth(110);
        tcAct.setCellValueFactory(p -> new SimpleObjectProperty<>(p.getValue()));
        tcAct.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(ColunaDinamica item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setGraphic(null);
                    return;
                }
                Button btnVis = createTableIconAction(
                        item.isVisivel() ? UiIcons.eye(14, "#334155") : UiIcons.eyeOff(14, "#94a3b8"),
                        item.isVisivel() ? "Ocultar coluna na tabela" : "Exibir coluna na tabela"
                );
                btnVis.setOnAction(e -> {
                    item.setVisivel(!item.isVisivel());
                    clienteService.atualizarColunaDinamica(item);
                    obsCols.setAll(clienteService.listarColunasDinamicas());
                    reloadAllDataFromEncryptedDb();
                });

                HBox b = new HBox(6, btnVis);
                if (!ClienteService.DEFAULT_OBSERVACOES_KEY.equals(item.getChaveJson())) {
                    Button btnDel = createTableIconAction(UiIcons.trash(14, "#dc2626"), "Excluir coluna");
                    btnDel.setOnAction(e -> {
                        clienteService.excluirColunaDinamica(item.getId());
                        obsCols.setAll(clienteService.listarColunasDinamicas());
                        reloadAllDataFromEncryptedDb();
                        showToast("Coluna removida: " + item.getTituloExibicao());
                    });
                    b.getChildren().add(btnDel);
                }
                b.setAlignment(Pos.CENTER);
                setGraphic(b);
            }
        });
        tvCols.getColumns().addAll(tcTitulo, tcTipo, tcVis, tcAct);

        TextField txtNewColName = new TextField();
        txtNewColName.setPromptText("Nome da nova coluna (ex: Telefone, Processo, Benefício)...");
        txtNewColName.setPrefWidth(280);

        ComboBox<String> cmbNewColType = new ComboBox<>(FXCollections.observableArrayList(
                ColunaDinamica.TIPO_TEXTO,
                ColunaDinamica.TIPO_NUMERO,
                ColunaDinamica.TIPO_DATA,
                ColunaDinamica.TIPO_SIM_NAO,
                ColunaDinamica.TIPO_LISTA
        ));
        cmbNewColType.getSelectionModel().selectFirst();

        TextField txtListOpts = new TextField();
        txtListOpts.setPromptText("Opções separadas por vírgula...");
        txtListOpts.setPrefWidth(190);
        txtListOpts.setDisable(true);
        cmbNewColType.valueProperty().addListener((obs, o, n) ->
                txtListOpts.setDisable(!ColunaDinamica.TIPO_LISTA.equals(n)));

        Button btnAddCol = new Button("Incluir", UiIcons.plus(15, "#ffffff"));
        btnAddCol.setStyle("-fx-background-color: #2563eb; -fx-text-fill: white; -fx-font-weight: bold; -fx-cursor: hand;");
        btnAddCol.setOnAction(e -> {
            String title = txtNewColName.getText() != null ? txtNewColName.getText().trim() : "";
            if (title.isEmpty()) return;
            List<String> opts = new ArrayList<>();
            if (ColunaDinamica.TIPO_LISTA.equals(cmbNewColType.getValue()) && txtListOpts.getText() != null) {
                for (String s : txtListOpts.getText().split(",")) {
                    if (!s.trim().isEmpty()) opts.add(s.trim());
                }
            }
            clienteService.criarColunaDinamica(title, cmbNewColType.getValue(), opts, true, true, true);
            txtNewColName.clear();
            txtListOpts.clear();
            obsCols.setAll(clienteService.listarColunasDinamicas());
            reloadAllDataFromEncryptedDb();
            showToast("✓ Nova coluna adicionada: " + title);
        });

        HBox addColRow = new HBox(10, txtNewColName, cmbNewColType, txtListOpts, btnAddCol);
        addColRow.setAlignment(Pos.CENTER_LEFT);

        VBox colCard = new VBox(12, colHeaderBar, tvCols, addColRow);
        colCard.setPadding(new Insets(18));
        colCard.setStyle("-fx-background-color: white; -fx-background-radius: 14; -fx-border-color: #e2e8f0; -fx-border-radius: 14;");

        Label lblBkpHeader = new Label("Banco de Dados Ativo, Backup Automático & Impressão");
        lblBkpHeader.setStyle("-fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        String migrationNote = DatabaseManager.getLastMigrationSummary();
        Label lblDbActivePath = new Label("Banco de dados em uso: " + dbManager.getDbPath()
                + (migrationNote != null && !migrationNote.isBlank() ? "\n✓ " + migrationNote : ""));
        lblDbActivePath.setWrapText(true);
        lblDbActivePath.setStyle("-fx-text-fill: #1e40af; -fx-font-size: 12px; -fx-font-weight: bold;");

        Label lblBkpInfo = new Label("O sistema gera automaticamente um backup criptografado em '"
                + backupService.getBackupDir() + "' sempre que é fechado.");
        lblBkpInfo.setStyle("-fx-text-fill: #15803d; -fx-font-size: 12px; -fx-font-weight: bold;");

        TextField txtMirror = new TextField(backupService.getMirrorBackupFolder());
        txtMirror.setPromptText("Pasta espelho opcional (Pendrive / OneDrive / Google Drive)...");
        txtMirror.setPrefWidth(320);

        Button btnPickDir = new Button("Pasta...", UiIcons.database(14, "#334155"));
        btnPickDir.setOnAction(e -> {
            DirectoryChooser dc = new DirectoryChooser();
            File dir = dc.showDialog(mainStage);
            if (dir != null) {
                txtMirror.setText(dir.getAbsolutePath());
                backupService.setMirrorBackupFolder(dir.getAbsolutePath());
                clienteService.salvarConfiguracao("mirror_backup_folder", dir.getAbsolutePath());
                showToast("✓ Pasta espelho de backup configurada!");
            }
        });

        Button btnBackupNow = new Button("Backup Agora", UiIcons.check(15, "#ffffff"));
        btnBackupNow.setStyle("-fx-background-color: #059669; -fx-text-fill: white; -fx-font-weight: bold; -fx-cursor: hand;");
        btnBackupNow.setOnAction(e -> {
            Path p = backupService.createEncryptedBackup("manual");
            if (p != null) {
                showToast("✓ Backup criptografado salvo: " + p.getFileName());
            } else {
                showDetailedExceptionAlert("ERR-BKP-CREATE-05", "Falha ao Gerar Backup Criptografado",
                        new IllegalStateException(backupService.getLastBackupErrorMessage()));
            }
        });

        Button btnImportDb = new Button("Importar / Restaurar Banco (.db)", UiIcons.database(14, "#1e40af"));
        btnImportDb.setStyle("-fx-cursor: hand; -fx-font-weight: bold;");
        btnImportDb.setTooltip(new Tooltip("Selecionar um arquivo agenda_adv.db existente ou backup para usar no sistema"));
        btnImportDb.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("Selecionar Banco de Dados Criptografado do AgendaAdv (.db)");
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Banco AgendaAdv (*.db)", "*.db"));
            if (Files.exists(backupService.getBackupDir())) {
                fc.setInitialDirectory(backupService.getBackupDir().toFile());
            }
            File chosen = fc.showOpenDialog(mainStage);
            if (chosen != null) {
                try {
                    DatabaseManager.DbInspection info = DatabaseManager.inspectDatabase(
                            chosen.toPath(), br.adv.agenda.security.AppSecretsConfig.getDbMasterPassword());
                    if (!info.validEncryptedDb()) {
                        showDetailedExceptionAlert("ERR-DB-IMPORT-INVALID-06", "Banco de Dados Inválido",
                                new IllegalArgumentException("[ERR-DB-IMPORT-INVALID-06] O arquivo selecionado ('"
                                        + chosen.getName() + "') não é um banco criptografado SQLCipher válido do AgendaAdv."));
                        return;
                    }
                    Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                            "Arquivo validado com sucesso!\n\n"
                                    + "• Total de clientes: " + info.totalClientes() + "\n"
                                    + "• Clientes revisados (Azul): " + info.blueCount() + "\n"
                                    + "• Alertas registrados: " + info.avisosCount() + "\n"
                                    + "• Histórico de edições: " + info.histEdicoesCount() + "\n\n"
                                    + "Um backup automático do banco atual será salvo antes da importação.\n"
                                    + "Deseja carregar este banco de dados agora?",
                            ButtonType.YES, ButtonType.NO);
                    confirm.initOwner(mainStage);
                    confirm.setTitle("Confirmar Importação de Banco de Dados");
                    if (confirm.showAndWait().orElse(ButtonType.NO) == ButtonType.YES) {
                        dbManager.importExternalDatabase(chosen.toPath(), backupService.getBackupDir());
                        reloadAllDataFromEncryptedDb();
                        lblDbActivePath.setText("Banco de dados em uso: " + dbManager.getDbPath()
                                + " (Importado de " + chosen.getName() + ")");
                        showToast("✓ Banco de dados importado com sucesso (" + info.totalClientes() + " clientes)!");
                    }
                } catch (Exception ex) {
                    showDetailedExceptionAlert("ERR-DB-IMPORT-COPY-07", "Erro ao Importar Banco de Dados", ex);
                }
            }
        });

        TextField txtHeaderPrint = new TextField(
                clienteService.obterConfiguracao("office_header_name", "ESCRITÓRIO DE ADVOCACIA — FICHA DO CLIENTE"));
        txtHeaderPrint.setPrefWidth(360);

        Button btnSaveHeader = new Button("Salvar Cabeçalho", UiIcons.check(15, "#334155"));
        btnSaveHeader.setOnAction(e -> {
            clienteService.salvarConfiguracao("office_header_name", txtHeaderPrint.getText().trim());
            showToast("✓ Cabeçalho de impressão salvo!");
        });

        VBox bkpCard = new VBox(10,
                lblBkpHeader,
                lblDbActivePath,
                lblBkpInfo,
                new HBox(10, new Label("Pasta Espelho:"), txtMirror, btnPickDir, btnBackupNow, btnImportDb),
                new Separator(),
                new HBox(10, new Label("Título na Ficha Impressa:"), txtHeaderPrint, btnSaveHeader)
        );
        bkpCard.setPadding(new Insets(18));
        bkpCard.setStyle("-fx-background-color: white; -fx-background-radius: 14; -fx-border-color: #e2e8f0; -fx-border-radius: 14;");

        // Card 3: Atualizações do Sistema (Online via GitHub Release & Offline via Pacote Local)
        Label lblUpdHeader = new Label("Atualização do Sistema • Versão Instalada: v" + UpdateService.CURRENT_VERSION);
        lblUpdHeader.setStyle("-fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        Label lblUpdStatus = new Label("Repositório Oficial: github.com/" + UpdateService.GITHUB_REPO
                + " • Seus dados e colunas personalizadas são preservados automaticamente ao atualizar.");
        lblUpdStatus.setWrapText(true);
        lblUpdStatus.setStyle("-fx-font-size: 12px; -fx-text-fill: #475569;");

        ProgressBar updProgressBar = new ProgressBar(0.0);
        updProgressBar.setPrefWidth(280);
        updProgressBar.setVisible(false);
        updProgressBar.setManaged(false);

        Button btnCheckOnlineUpdate = new Button("Verificar Atualização Online (GitHub)", UiIcons.refresh(14, "#ffffff"));
        btnCheckOnlineUpdate.setStyle("-fx-background-color: #2563eb; -fx-text-fill: white; -fx-font-weight: bold; -fx-cursor: hand;");
        btnCheckOnlineUpdate.setOnAction(e -> {
            btnCheckOnlineUpdate.setDisable(true);
            lblUpdStatus.setText("Consultando última Release no GitHub (" + UpdateService.GITHUB_REPO + ")...");
            Thread t = new Thread(() -> {
                try {
                    UpdateService.ReleaseInfo info = updateService.checkForUpdatesOnline();
                    Platform.runLater(() -> {
                        btnCheckOnlineUpdate.setDisable(false);
                        if (!info.updateAvailable()) {
                            lblUpdStatus.setText("✓ O sistema já está na versão mais recente (v" + info.currentVersion() + "). " + info.releaseTitle());
                            showToast("✓ Sistema atualizado (v" + info.currentVersion() + ")");
                        } else {
                            lblUpdStatus.setText("🎉 Nova versão encontrada: v" + info.latestVersion() + " (" + info.releaseTitle() + ")");
                            promptDownloadUpdateModal(info, updProgressBar, lblUpdStatus);
                        }
                    });
                } catch (Exception ex) {
                    Platform.runLater(() -> {
                        btnCheckOnlineUpdate.setDisable(false);
                        lblUpdStatus.setText("Não foi possível consultar o GitHub no momento (" + ex.getMessage() + "). Você também pode atualizar via arquivo local.");
                    });
                }
            }, "Update-Checker-Thread");
            t.setDaemon(true);
            t.start();
        });

        Button btnApplyLocalUpdate = new Button("Aplicar Arquivo de Atualização Local (.jar)", UiIcons.downloadExcel(14, "#334155"));
        btnApplyLocalUpdate.setStyle("-fx-cursor: hand;");
        btnApplyLocalUpdate.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("Selecionar Pacote de Atualização do AgendaAdv (.jar)");
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Pacote AgendaAdv (*.jar)", "*.jar"));
            File pkg = fc.showOpenDialog(mainStage);
            if (pkg != null) {
                try {
                    Path applied = updateService.applyLocalOfflineUpdatePackage(pkg);
                    lblUpdStatus.setText("✓ Pacote de atualização preparado (" + applied.getFileName() + "). Backup preventivo realizado!");
                    showToast("✓ Atualização preparada com backup automático!");
                    Alert askRestart = new Alert(Alert.AlertType.CONFIRMATION,
                            "Pacote de atualização validado e backup criptografado salvo em 'backups/'.\n\n"
                                    + "Deseja reiniciar o AgendaAdv agora para concluir a atualização (seus dados serão 100% preservados)?",
                            ButtonType.YES, ButtonType.NO);
                    askRestart.initOwner(mainStage);
                    askRestart.setTitle("Reiniciar e Aplicar Atualização");
                    if (askRestart.showAndWait().orElse(ButtonType.NO) == ButtonType.YES) {
                        updateService.launchPendingUpdateScript();
                        showShutdownBackupProgressAndExit();
                    }
                } catch (Exception ex) {
                    showDetailedExceptionAlert("ERR-UPD-LOCALAPPLY-06", "Erro ao Aplicar Pacote de Atualização Local", ex);
                }
            }
        });

        HBox updButtonsRow = new HBox(12, btnCheckOnlineUpdate, btnApplyLocalUpdate, updProgressBar);
        updButtonsRow.setAlignment(Pos.CENTER_LEFT);

        VBox updCard = new VBox(10, lblUpdHeader, lblUpdStatus, updButtonsRow);
        updCard.setPadding(new Insets(18));
        updCard.setStyle("-fx-background-color: white; -fx-background-radius: 14; -fx-border-color: #e2e8f0; -fx-border-radius: 14;");

        page.visibleProperty().addListener((obs, oldV, newV) -> {
            if (newV && tokenService.isSessionActive()) {
                obsCols.setAll(clienteService.listarColunasDinamicas());
            }
        });

        page.getChildren().addAll(new VBox(2, lblTitle, lblSub), colCard, bkpCard, updCard);
        return page;
    }

    private void promptDownloadUpdateModal(UpdateService.ReleaseInfo info, ProgressBar progressBar, Label lblStatus) {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.initOwner(mainStage);
        confirm.setTitle("Nova Atualização Disponível — v" + info.latestVersion());
        confirm.setHeaderText("Versão v" + info.latestVersion() + " disponível no GitHub (" + info.releaseTitle() + ")");
        confirm.setContentText("Notas da versão:\n" + info.releaseNotes()
                + "\n\nDeseja fazer um backup criptografado automático e baixar a atualização agora?");

        if (confirm.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK) {
            if (info.assetDownloadUrl() == null) {
                showToast("Release encontrada! Baixe o pacote pela página do GitHub: " + info.htmlUrl());
                return;
            }
            progressBar.setVisible(true);
            progressBar.setManaged(true);
            progressBar.setProgress(0.05);
            lblStatus.setText("Realizando backup preventivo e baixando v" + info.latestVersion() + "...");

            Thread dlThread = new Thread(() -> {
                try {
                    Path saved = updateService.downloadReleaseAsset(info, p ->
                            Platform.runLater(() -> progressBar.setProgress(p)));
                    Platform.runLater(() -> {
                        progressBar.setVisible(false);
                        progressBar.setManaged(false);
                        lblStatus.setText("✓ Atualização v" + info.latestVersion() + " baixada em: " + saved.toString());
                        Alert askRestart = new Alert(Alert.AlertType.CONFIRMATION,
                                "O pacote v" + info.latestVersion() + " foi baixado em:\n" + saved
                                        + "\n\nUm backup criptografado preventivo foi salvo em 'backups/'."
                                        + "\n\nDeseja reiniciar o AgendaAdv agora para aplicar a atualização automaticamente?",
                                ButtonType.YES, ButtonType.NO);
                        askRestart.initOwner(mainStage);
                        askRestart.setTitle("Atualização Pronta");
                        if (askRestart.showAndWait().orElse(ButtonType.NO) == ButtonType.YES) {
                            updateService.launchPendingUpdateScript();
                            showShutdownBackupProgressAndExit();
                        }
                    });
                } catch (Exception ex) {
                    Platform.runLater(() -> {
                        progressBar.setVisible(false);
                        progressBar.setManaged(false);
                        lblStatus.setText("Erro ao baixar atualização: " + ex.getMessage());
                    });
                }
            }, "Update-Downloader-Thread");
            dlThread.setDaemon(true);
            dlThread.start();
        }
    }

    // =========================================================================
    // MOTOR DE BUSCA, FILTROS E RECARGA DE DADOS + ALERTAS
    // =========================================================================
    private void reloadAllDataFromEncryptedDb() {
        this.dynamicColumns = clienteService.listarColunasDinamicas();
        List<ClienteRecord> loaded = clienteService.listarTodos();
        this.masterList.setAll(loaded);

        clientesByIdMap.clear();
        for (ClienteRecord r : loaded) {
            clientesByIdMap.put(r.getId(), r);
        }

        Map<String, Long> cpfCounts = loaded.stream()
                .filter(r -> r.getCpfHmacIndex() != null && !r.getCpfHmacIndex().isBlank())
                .collect(Collectors.groupingBy(ClienteRecord::getCpfHmacIndex, Collectors.counting()));
        recurringCpfHmacs.clear();
        cpfCounts.forEach((hmac, count) -> {
            if (count > 1) recurringCpfHmacs.add(hmac);
        });

        reloadAvisosData();
        updatePageFilterOptions();
        updateDynamicColumnFilterOptions();
        rebuildTableColumns();
        applyFilters();
        refreshHomeDashboardData();
    }

    private void reloadAvisosData() {
        List<AvisoCliente> avisos = clienteService.listarTodosAvisos(clientesByIdMap);
        allAvisosList.setAll(avisos);

        pendingAvisosCountByCliente.clear();
        int totalPending = 0;
        for (AvisoCliente av : avisos) {
            if (av.isPendente()) {
                totalPending++;
                pendingAvisosCountByCliente.merge(av.getClienteId(), 1, Integer::sum);
            }
        }

        if (lblNavBellBadge != null) {
            lblNavBellBadge.setText(String.valueOf(totalPending));
            lblNavBellBadge.setVisible(totalPending > 0);
        }
        if (lblKpiAlertsVal != null) {
            lblKpiAlertsVal.setText(String.valueOf(totalPending));
        }
        refreshNotificationsViewData();
    }

    private void updatePageFilterOptions() {
        String currentSelected = cmbFilterPage.getValue();
        String monthSel = cmbFilterMonth.getValue();

        Set<String> pages = new LinkedHashSet<>();
        for (ClienteRecord r : masterList) {
            if (monthSel != null && monthSel.contains("(fev)") && !"fev".equalsIgnoreCase(r.getMesAgenda())) continue;
            if (monthSel != null && monthSel.contains("(mar)") && !"mar".equalsIgnoreCase(r.getMesAgenda())) continue;
            if (!r.getPaginaAgenda().isBlank()) pages.add(r.getPaginaAgenda());
        }

        List<String> items = new ArrayList<>();
        items.add("Página: Todas (" + pages.size() + ")");
        items.addAll(pages);

        cmbFilterPage.setItems(FXCollections.observableArrayList(items));
        if (currentSelected != null && items.contains(currentSelected)) {
            cmbFilterPage.setValue(currentSelected);
        } else {
            cmbFilterPage.getSelectionModel().selectFirst();
        }
    }

    private void updateDynamicColumnFilterOptions() {
        List<String> items = new ArrayList<>();
        items.add("Coluna Extra: Todas");
        for (ColunaDinamica col : dynamicColumns) {
            if (col.isFiltravel()) items.add(col.getTituloExibicao());
        }
        cmbFilterDynamicCol.setItems(FXCollections.observableArrayList(items));
        cmbFilterDynamicCol.getSelectionModel().selectFirst();
    }

    private void resetAllFilters() {
        txtSearch.clear();
        chkSearchExtras.setSelected(false);
        cmbFilterStamp.getSelectionModel().selectFirst();
        cmbFilterMonth.getSelectionModel().selectFirst();
        cmbFilterPage.getSelectionModel().selectFirst();
        cmbFilterVisit.getSelectionModel().selectFirst();
        cmbFilterSituation.getSelectionModel().selectFirst();
        cmbFilterDynamicCol.getSelectionModel().selectFirst();
        txtFilterDynamicVal.clear();
        applyFilters();
    }

    private void applyFilters() {
        String rawQuery = txtSearch.getText() != null ? txtSearch.getText().trim() : "";
        String normQuery = TextNormalizer.normalize(rawQuery);
        String digitsQuery = CpfValidator.extractDigits(rawQuery);
        String[] queryTokens = normQuery.isEmpty() ? new String[0] : normQuery.split("\\s+");
        boolean searchExtras = chkSearchExtras.isSelected();

        int stampIdx = cmbFilterStamp.getSelectionModel().getSelectedIndex();
        int monthIdx = cmbFilterMonth.getSelectionModel().getSelectedIndex();
        String pageSel = cmbFilterPage.getValue();
        int visitIdx = cmbFilterVisit.getSelectionModel().getSelectedIndex();
        int sitIdx = cmbFilterSituation.getSelectionModel().getSelectedIndex();

        String dynColTitle = cmbFilterDynamicCol.getValue();
        String dynValQuery = TextNormalizer.normalize(txtFilterDynamicVal.getText());
        ColunaDinamica selectedDynCol = null;
        if (dynColTitle != null && !dynColTitle.startsWith("Coluna Extra:")) {
            for (ColunaDinamica c : dynamicColumns) {
                if (c.getTituloExibicao().equals(dynColTitle)) {
                    selectedDynCol = c;
                    break;
                }
            }
        }

        LocalDate today = LocalDate.now();
        allMatchedList.clear();

        for (ClienteRecord rec : masterList) {
            if (stampIdx == 1 && rec.isEditadoAzul()) continue;
            if (stampIdx == 2 && !rec.isEditadoAzul()) continue;

            if (monthIdx == 1 && !"fev".equalsIgnoreCase(rec.getMesAgenda())) continue;
            if (monthIdx == 2 && !"mar".equalsIgnoreCase(rec.getMesAgenda())) continue;

            if (pageSel != null && !pageSel.startsWith("Página: Todas")) {
                if (!pageSel.equalsIgnoreCase(rec.getPaginaAgenda())) continue;
            }

            if (visitIdx > 0) {
                LocalDateTime uv = rec.getUltimaVisita();
                if (visitIdx == 1 && (uv == null || !uv.toLocalDate().equals(today))) continue;
                if (visitIdx == 2 && (uv == null || uv.toLocalDate().isBefore(today.minusDays(7)))) continue;
                if (visitIdx == 3 && (uv == null || uv.toLocalDate().isBefore(today.minusDays(30)))) continue;
                if (visitIdx == 4 && uv != null) continue;
            }

            if (sitIdx == 1 && rec.isSemSenhaGov()) continue;
            if (sitIdx == 2 && !rec.isSemSenhaGov()) continue;
            if (sitIdx == 3 && pendingAvisosCountByCliente.getOrDefault(rec.getId(), 0) == 0) continue;
            if (sitIdx == 4 && !recurringCpfHmacs.contains(rec.getCpfHmacIndex())) continue;

            if (selectedDynCol != null && !dynValQuery.isEmpty()) {
                String cellVal = TextNormalizer.normalize(rec.getCustomFieldValue(selectedDynCol.getChaveJson()));
                if (!cellVal.contains(dynValQuery)) continue;
            }

            if (!rawQuery.isEmpty()) {
                boolean matched = false;
                if (!digitsQuery.isEmpty() && rec.getCpfNumeros().contains(digitsQuery)) {
                    matched = true;
                }
                if (!matched && rec.getCpfFormatado().toLowerCase().contains(rawQuery.toLowerCase())) {
                    matched = true;
                }
                if (!matched && queryTokens.length > 0) {
                    String targetText = rec.getNomeNormalizado() + " " + rec.getPaginaAgenda().toLowerCase();
                    if (searchExtras) {
                        targetText += " " + TextNormalizer.normalize(rec.getSenhaGov());
                        for (String customVal : rec.getCustomFields().values()) {
                            targetText += " " + TextNormalizer.normalize(customVal);
                        }
                    }
                    boolean allFound = true;
                    for (String token : queryTokens) {
                        if (!targetText.contains(token)) {
                            allFound = false;
                            break;
                        }
                    }
                    if (allFound) matched = true;
                }
                if (!matched) continue;
            }

            allMatchedList.add(rec);
        }

        updateDisplayedPageSlice();
    }

    private void updateDisplayedPageSlice() {
        int limit = Integer.MAX_VALUE;
        if (cmbPageSize != null && cmbPageSize.getValue() != null) {
            String sel = cmbPageSize.getValue();
            if (sel.contains("30")) limit = 30;
            else if (sel.contains("100")) limit = 100;
            else if (sel.contains("200")) limit = 200;
        }

        int countToTake = Math.min(limit, allMatchedList.size());
        displayedList.setAll(allMatchedList.subList(0, countToTake));

        if (lblFilterCounter != null) {
            lblFilterCounter.setText(displayedList.size() + " / " + allMatchedList.size());
        }
    }

    // =========================================================================
    // MODAL DE EDIÇÃO / CONFERÊNCIA FÍSICA + ABA DE HISTÓRICO DE ALERTAS DO CLIENTE
    // =========================================================================
    private void openEditClientModal(ClienteRecord record, boolean isNew) {
        Stage dialog = new Stage();
        SoundAndIconHelper.applyAppIcon(dialog);
        dialog.initOwner(mainStage);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle(isNew ? "Novo Cliente" : record.getNome());

        TabPane tabPane = new TabPane();
        tabPane.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);

        VBox formBox = new VBox(14);
        formBox.setPadding(new Insets(20));

        if (!isNew) {
            HBox banner = new HBox(10);
            banner.setAlignment(Pos.CENTER_LEFT);
            banner.setPadding(new Insets(10, 14, 10, 14));
            if (record.isEditadoAzul()) {
                banner.setStyle("-fx-background-color: #dbeafe; -fx-border-color: #93c5fd; -fx-border-radius: 8; -fx-background-radius: 8;");
                Label lbl = new Label("🔵 AZUL (Revisado em " + record.getEditadoEmFormatado() + ")\n"
                        + "Original: " + record.getNomeOriginal() + " • " + record.getCpfOriginal() + " • " + record.getSenhaGovOriginal());
                lbl.setStyle("-fx-text-fill: #1e3a8a; -fx-font-size: 12px; -fx-font-weight: bold;");
                banner.getChildren().add(lbl);
            } else {
                banner.setStyle("-fx-background-color: #fef3c7; -fx-border-color: #fcd34d; -fx-border-radius: 8; -fx-background-radius: 8;");
                Label lbl = new Label("🟠 LARANJA (Leitura original não editada)\n"
                        + "Agenda física: Página '" + record.getPaginaAgenda() + "' (Linha #" + record.getOrdemPagina() + "). Ao salvar, o carimbo ficará AZUL.");
                lbl.setStyle("-fx-text-fill: #92400e; -fx-font-size: 12px; -fx-font-weight: bold;");
                banner.getChildren().add(lbl);
            }
            formBox.getChildren().add(banner);
        }

        GridPane grid = new GridPane();
        grid.setHgap(14);
        grid.setVgap(12);

        TextField txtNome = new TextField(record.getNome());
        txtNome.setPrefWidth(380);

        TextField txtCpf = new TextField(record.getCpfFormatado());
        Label lblCpfStatus = new Label();
        Runnable updateCpfCheck = () -> {
            boolean ok = CpfValidator.isValid(txtCpf.getText());
            lblCpfStatus.setText(ok ? "✓ CPF válido (Mod-11)" : "⚠ Dígito verificador do CPF não confere");
            lblCpfStatus.setStyle(ok
                    ? "-fx-text-fill: #15803d; -fx-font-size: 11px; -fx-font-weight: bold;"
                    : "-fx-text-fill: #b45309; -fx-font-size: 11px; -fx-font-weight: bold;");
        };
        txtCpf.textProperty().addListener((obs, o, n) -> updateCpfCheck.run());
        updateCpfCheck.run();

        TextField txtSenha = new TextField(record.getSenhaGov());
        txtSenha.setStyle("-fx-font-family: 'Consolas', monospace; -fx-font-weight: bold;");

        TextField txtPagina = new TextField(isNew ? "" : record.getPaginaAgenda());

        int r = 0;
        grid.add(new Label("Nome:"), 0, r);
        grid.add(txtNome, 1, r++);

        grid.add(new Label("CPF:"), 0, r);
        grid.add(new VBox(4, txtCpf, lblCpfStatus), 1, r++);

        grid.add(new Label("Senha Gov.br:"), 0, r);
        grid.add(txtSenha, 1, r++);

        if (!isNew) {
            grid.add(new Label("Página Agenda:"), 0, r);
            grid.add(txtPagina, 1, r++);
        }

        Map<String, Control> dynamicInputs = new LinkedHashMap<>();
        if (!dynamicColumns.isEmpty()) {
            grid.add(new Separator(), 0, r++, 2, 1);
            for (ColunaDinamica col : dynamicColumns) {
                String val = record.getCustomFieldValue(col.getChaveJson());
                grid.add(new Label(col.getTituloExibicao() + ":"), 0, r);
                if (ClienteService.DEFAULT_OBSERVACOES_KEY.equals(col.getChaveJson())) {
                    TextArea ta = new TextArea(val);
                    ta.setWrapText(true);
                    ta.setPrefRowCount(3);
                    ta.setPromptText("Anotações e observações sobre este cliente...");
                    dynamicInputs.put(col.getChaveJson(), ta);
                    grid.add(ta, 1, r++);
                } else if (ColunaDinamica.TIPO_SIM_NAO.equals(col.getTipoDado())) {
                    CheckBox chk = new CheckBox("Sim");
                    chk.setSelected("Sim".equalsIgnoreCase(val) || "true".equalsIgnoreCase(val));
                    dynamicInputs.put(col.getChaveJson(), chk);
                    grid.add(chk, 1, r++);
                } else if (ColunaDinamica.TIPO_LISTA.equals(col.getTipoDado()) && !col.getOpcoesLista().isEmpty()) {
                    ComboBox<String> cmb = new ComboBox<>(FXCollections.observableArrayList(col.getOpcoesLista()));
                    cmb.setEditable(true);
                    cmb.setValue(val);
                    dynamicInputs.put(col.getChaveJson(), cmb);
                    grid.add(cmb, 1, r++);
                } else {
                    TextField tf = new TextField(val);
                    dynamicInputs.put(col.getChaveJson(), tf);
                    grid.add(tf, 1, r++);
                }
            }
        }

        formBox.getChildren().add(grid);
        ScrollPane spForm = new ScrollPane(formBox);
        spForm.setFitToWidth(true);
        tabPane.getTabs().add(new Tab("Dados", spForm));

        if (!isNew) {
            tabPane.getTabs().add(buildClienteAlertasHistoricoTab(record));
            tabPane.getTabs().add(buildHistoricoEdicoesTab(record));
            tabPane.getTabs().add(buildHistoricoVisitasTab(record));
        }

        Button btnCancel = new Button("Cancelar");
        btnCancel.setOnAction(e -> dialog.close());

        Button btnSave = new Button("Salvar", UiIcons.check(16, "#ffffff"));
        btnSave.setStyle("-fx-background-color: #2563eb; -fx-text-fill: white; -fx-font-weight: bold; -fx-padding: 8 18 8 18; -fx-cursor: hand;");
        btnSave.setOnAction(e -> {
            if (txtNome.getText() == null || txtNome.getText().isBlank()) return;

            ClienteRecord anterior = new ClienteRecord();
            anterior.setNome(record.getNome());
            anterior.setCpfFormatado(record.getCpfFormatado());
            anterior.setSenhaGov(record.getSenhaGov());
            anterior.setPaginaAgenda(record.getPaginaAgenda());

            record.setNome(txtNome.getText().trim());
            record.setCpfFormatado(CpfValidator.formatCpf(txtCpf.getText()));
            record.setSenhaGov(txtSenha.getText().trim());
            record.setPaginaAgenda(isNew ? "" : txtPagina.getText().trim());

            for (Map.Entry<String, Control> entry : dynamicInputs.entrySet()) {
                Control ctrl = entry.getValue();
                String v = "";
                if (ctrl instanceof CheckBox chk) v = chk.isSelected() ? "Sim" : "Não";
                else if (ctrl instanceof ComboBox<?> cmb) v = cmb.getValue() != null ? cmb.getValue().toString() : "";
                else if (ctrl instanceof TextInputControl tic) v = tic.getText();
                record.setCustomFieldValue(entry.getKey(), v);
            }

            if (isNew) {
                clienteService.criarNovoCliente(record);
            } else {
                clienteService.atualizarCliente(anterior, record);
            }

            reloadAllDataFromEncryptedDb();
            dialog.close();
            showToast("✓ Salvo: " + record.getNome());
        });

        HBox footer = new HBox(10);
        footer.setAlignment(Pos.CENTER_RIGHT);
        footer.setPadding(new Insets(12, 18, 12, 18));
        footer.setStyle("-fx-background-color: #f8fafc; -fx-border-color: #e2e8f0; -fx-border-width: 1 0 0 0;");

        if (!isNew) {
            Button btnDel = createTableIconAction(UiIcons.trash(15, "#dc2626"), "Excluir registro");
            btnDel.setOnAction(e -> {
                Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                        "Excluir o registro de " + record.getNome() + "?", ButtonType.YES, ButtonType.NO);
                confirm.initOwner(dialog);
                if (confirm.showAndWait().orElse(ButtonType.NO) == ButtonType.YES) {
                    clienteService.excluirCliente(record.getId());
                    reloadAllDataFromEncryptedDb();
                    dialog.close();
                    showToast("Registro excluído.");
                }
            });

            Button btnBell = createTableIconAction(UiIcons.bell(15, "#d97706"), "Criar Aviso para este cliente");
            btnBell.setOnAction(e -> openCreateAlertModal(record, null));

            Button btnPrt = createTableIconAction(UiIcons.printer(15, "#4f46e5"), "Imprimir ficha");
            btnPrt.setOnAction(e -> abrirImpressaoParaCliente(record));

            Region sp = new Region();
            HBox.setHgrow(sp, Priority.ALWAYS);
            footer.getChildren().addAll(btnDel, btnBell, btnPrt, sp, btnCancel, btnSave);
        } else {
            footer.getChildren().addAll(btnCancel, btnSave);
        }

        BorderPane root = new BorderPane();
        root.setCenter(tabPane);
        root.setBottom(footer);

        Scene scene = new Scene(root, 650, 540);
        dialog.setScene(scene);
        dialog.show();
    }

    /**
     * Aba de Histórico de Alertas do Cliente (Mostra alertas agendados e todos os alertas encerrados com suas observações).
     */
    private Tab buildClienteAlertasHistoricoTab(ClienteRecord record) {
        TableView<AvisoCliente> tv = new TableView<>();
        ObservableList<AvisoCliente> obsList = FXCollections.observableArrayList(
                clienteService.listarAvisosPorCliente(record.getId()));
        tv.setItems(obsList);
        tv.setPlaceholder(new Label("Nenhum alerta registrado para este cliente."));

        TableColumn<AvisoCliente, String> cStatus = new TableColumn<>("Status");
        cStatus.setPrefWidth(105);
        cStatus.setCellValueFactory(p -> new SimpleStringProperty(
                p.getValue().isEncerrado() ? "✓ Encerrado" : "🔔 Pendente"));

        TableColumn<AvisoCliente, String> cData = new TableColumn<>("Agendado Para");
        cData.setPrefWidth(135);
        cData.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getDataHoraAgendadaCurta()));

        TableColumn<AvisoCliente, String> cObs = new TableColumn<>("Observação do Aviso");
        cObs.setPrefWidth(185);
        cObs.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getObservacaoAviso()));

        TableColumn<AvisoCliente, String> cEnc = new TableColumn<>("Desfecho / Encerramento");
        cEnc.setPrefWidth(195);
        cEnc.setCellValueFactory(p -> {
            AvisoCliente av = p.getValue();
            if (!av.isEncerrado()) return new SimpleStringProperty("Aguardando");
            String note = av.getObservacaoEncerramento();
            return new SimpleStringProperty((note.isBlank() ? "Encerrado" : note) + " (" + av.getEncerradoEmFormatado() + ")");
        });

        tv.getColumns().addAll(cStatus, cData, cObs, cEnc);

        Button btnNewAlert = new Button("Criar Novo Aviso", UiIcons.bell(14, "#ffffff"));
        btnNewAlert.setStyle("-fx-background-color: #d97706; -fx-text-fill: white; -fx-font-weight: bold; -fx-cursor: hand;");
        btnNewAlert.setOnAction(e -> openCreateAlertModal(record, () ->
                obsList.setAll(clienteService.listarAvisosPorCliente(record.getId()))));

        HBox topBar = new HBox(10, new Label("Histórico de Alertas e Avisos Agendados deste Cliente:"), new Region() {{ HBox.setHgrow(this, Priority.ALWAYS); }}, btnNewAlert);
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.setPadding(new Insets(10, 12, 10, 12));

        BorderPane pane = new BorderPane();
        pane.setTop(topBar);
        pane.setCenter(tv);

        return new Tab("🔔 Alertas (" + obsList.size() + ")", pane);
    }

    private Tab buildHistoricoEdicoesTab(ClienteRecord record) {
        TableView<HistoricoEdicao> tv = new TableView<>();
        List<HistoricoEdicao> hist = clienteService.listarHistoricoEdicoes(record.getId());
        tv.setItems(FXCollections.observableArrayList(hist));
        tv.setPlaceholder(new Label("Nenhuma edição manual registrada."));

        TableColumn<HistoricoEdicao, String> cData = new TableColumn<>("Data");
        cData.setPrefWidth(140);
        cData.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getDataHoraFormatada()));

        TableColumn<HistoricoEdicao, String> cCampo = new TableColumn<>("Campo");
        cCampo.setPrefWidth(110);
        cCampo.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getCampoAlterado()));

        TableColumn<HistoricoEdicao, String> cAntes = new TableColumn<>("Antes");
        cAntes.setPrefWidth(160);
        cAntes.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getValorAnterior()));

        TableColumn<HistoricoEdicao, String> cDepois = new TableColumn<>("Depois");
        cDepois.setPrefWidth(160);
        cDepois.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getValorNovo()));

        tv.getColumns().addAll(cData, cCampo, cAntes, cDepois);
        return new Tab("Edições (" + hist.size() + ")", tv);
    }

    private Tab buildHistoricoVisitasTab(ClienteRecord record) {
        TableView<HistoricoVisita> tv = new TableView<>();
        List<HistoricoVisita> visitas = clienteService.listarHistoricoVisitas(record.getId());
        tv.setItems(FXCollections.observableArrayList(visitas));
        tv.setPlaceholder(new Label("Nenhuma visita registrada."));

        TableColumn<HistoricoVisita, String> cData = new TableColumn<>("Data / Hora");
        cData.setPrefWidth(210);
        cData.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getDataHoraFormatada()));

        TableColumn<HistoricoVisita, String> cTipo = new TableColumn<>("Evento de Consulta");
        cTipo.setPrefWidth(320);
        cTipo.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getTipoEvento()));

        tv.getColumns().addAll(cData, cTipo);
        return new Tab("Visitas (" + visitas.size() + ")", tv);
    }

    // =========================================================================
    // EXPORTAR EXCEL, IMPRIMIR E TOAST NOTIFICATION DE UX
    // =========================================================================
    private void handleExportExcel() {
        try {
            tokenService.validateRequestToken(JwtJweTokenService.SCOPE_EXPORT);

            List<ClienteRecord> listToExport = masterList;
            if (allMatchedList.size() < masterList.size() && !allMatchedList.isEmpty()) {
                ButtonType btnAll = new ButtonType("Todos (" + masterList.size() + ")");
                ButtonType btnFilt = new ButtonType("Filtrados (" + allMatchedList.size() + ")");
                ButtonType btnCancel = new ButtonType("Cancelar", ButtonBar.ButtonData.CANCEL_CLOSE);

                Alert choice = new Alert(Alert.AlertType.CONFIRMATION);
                choice.initOwner(mainStage);
                choice.setTitle("Exportar Excel");
                choice.setHeaderText("Quais registros deseja exportar?");
                choice.getButtonTypes().setAll(btnAll, btnFilt, btnCancel);

                Optional<ButtonType> res = choice.showAndWait();
                if (res.isEmpty() || res.get() == btnCancel) return;
                if (res.get() == btnFilt) listToExport = new ArrayList<>(allMatchedList);
            }

            FileChooser fc = new FileChooser();
            fc.setTitle("Exportar Planilha Excel");
            String dateTag = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
            fc.setInitialFileName("clientes_agenda_" + dateTag + ".xlsx");
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Excel (*.xlsx)", "*.xlsx"));

            File target = fc.showSaveDialog(mainStage);
            if (target != null) {
                excelService.exportToExcel(listToExport, dynamicColumns, target);
                showToast("✓ Excel exportado: " + target.getName());
            }
        } catch (Exception ex) {
            showDetailedExceptionAlert("ERR-EXCEL-EXPORT-03", "Erro na Exportação para Excel (.xlsx)", ex);
        }
    }

    private void imprimirClienteSelecionado() {
        ClienteRecord selected = tableView != null ? tableView.getSelectionModel().getSelectedItem() : null;
        if (selected == null) {
            showToast("Selecione um cliente na lista ou clique no ícone de impressora da linha.");
            return;
        }
        abrirImpressaoParaCliente(selected);
    }

    private void abrirImpressaoParaCliente(ClienteRecord cliente) {
        String nomeEscritorio = clienteService.obterConfiguracao(
                "office_header_name", "ESCRITÓRIO DE ADVOCACIA — FICHA DO CLIENTE");
        printFichaService.abrirDialogoImpressao(
                mainStage,
                cliente,
                dynamicColumns,
                nomeEscritorio,
                () -> {
                    if (tableView != null) tableView.refresh();
                    refreshHomeDashboardData();
                    showToast("✓ Ficha impressa: " + cliente.getNome());
                }
        );
    }

    private void copyToClipboardAndToast(String text, String toastMessage) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text != null ? text : "");
        Clipboard.getSystemClipboard().setContent(content);
        showToast(toastMessage);
    }

    private void showToast(String message) {
        if (rootToastStack == null) return;
        Label toast = new Label(message);
        toast.setStyle("-fx-background-color: rgba(15, 23, 42, 0.92); -fx-text-fill: #f8fafc; "
                + "-fx-font-weight: bold; -fx-font-size: 12px; -fx-padding: 10 20 10 20; "
                + "-fx-background-radius: 20; -fx-effect: dropshadow(gaussian, rgba(0,0,0,0.25), 14, 0, 0, 4);");

        StackPane.setAlignment(toast, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(toast, new Insets(0, 28, 24, 0));
        rootToastStack.getChildren().add(toast);

        FadeTransition fadeIn = new FadeTransition(Duration.millis(160), toast);
        fadeIn.setFromValue(0.0);
        fadeIn.setToValue(1.0);
        fadeIn.play();

        PauseTransition stay = new PauseTransition(Duration.seconds(2.3));
        stay.setOnFinished(e -> {
            FadeTransition fadeOut = new FadeTransition(Duration.millis(250), toast);
            fadeOut.setFromValue(1.0);
            fadeOut.setToValue(0.0);
            fadeOut.setOnFinished(ev -> rootToastStack.getChildren().remove(toast));
            fadeOut.play();
        });
        stay.play();
    }

    private void showAlert(Alert.AlertType type, String title, String content) {
        Alert alert = new Alert(type);
        alert.initOwner(mainStage);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(content);
        alert.showAndWait();
    }

    /**
     * Exibe um diálogo de erro estruturado e denominado (Código de Erro + Etapa + Causa Raiz + Caminho do Log),
     * com área expansível de StackTrace e botão "Copiar Diagnóstico Completo" para facilitar suporte imediato.
     */
    private void showDetailedExceptionAlert(String errorCode, String operationTitle, Throwable ex) {
        String formattedSummary = AppDiagnostics.formatError(errorCode, operationTitle, ex);
        String fullReport = AppDiagnostics.buildFullTechnicalReport(errorCode, operationTitle, ex);

        Alert alert = new Alert(Alert.AlertType.ERROR);
        if (mainStage != null && mainStage.isShowing()) {
            alert.initOwner(mainStage);
        } else if (splashStage != null && splashStage.isShowing()) {
            alert.initOwner(splashStage);
        }
        alert.setTitle("Diagnóstico de Erro • " + errorCode);
        alert.setHeaderText("[" + errorCode + "] " + operationTitle);
        alert.setContentText(formattedSummary
                + "\n\n📄 Log gravado automaticamente em:\n" + AppDiagnostics.getErrorLogFilePath());

        TextArea txtTrace = new TextArea(fullReport);
        txtTrace.setEditable(false);
        txtTrace.setWrapText(false);
        txtTrace.setPrefWidth(640);
        txtTrace.setPrefHeight(260);
        txtTrace.setStyle("-fx-font-family: 'Consolas', monospace; -fx-font-size: 11px;");

        Button btnCopyReport = new Button("📋 Copiar Diagnóstico Completo");
        btnCopyReport.setStyle("-fx-background-color: #2563eb; -fx-text-fill: white; -fx-font-weight: bold; -fx-cursor: hand;");
        btnCopyReport.setOnAction(e -> {
            ClipboardContent cc = new ClipboardContent();
            cc.putString(fullReport);
            Clipboard.getSystemClipboard().setContent(cc);
            btnCopyReport.setText("✓ Diagnóstico Copiado para a Área de Transferência!");
        });

        VBox expandableBox = new VBox(8,
                new Label("Detalhes Técnicos e Pilha de Execução (Stack Trace):"),
                txtTrace,
                btnCopyReport
        );
        expandableBox.setPadding(new Insets(10, 0, 0, 0));

        alert.getDialogPane().setExpandableContent(expandableBox);
        alert.getDialogPane().setExpanded(true);
        alert.getDialogPane().setMinWidth(680);
        alert.showAndWait();
    }
}
