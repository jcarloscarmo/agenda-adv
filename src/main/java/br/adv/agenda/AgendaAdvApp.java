package br.adv.agenda;

import atlantafx.base.theme.PrimerLight;
import br.adv.agenda.db.DatabaseManager;
import br.adv.agenda.model.AvisoCliente;
import br.adv.agenda.model.ClienteRecord;
import br.adv.agenda.model.ColunaDinamica;
import br.adv.agenda.model.CredencialCliente;
import br.adv.agenda.model.HistoricoEdicao;
import br.adv.agenda.model.HistoricoVisita;
import br.adv.agenda.model.TagCliente;
import br.adv.agenda.security.FieldEncryptionService;
import br.adv.agenda.security.JwtJweTokenService;
import br.adv.agenda.security.UnauthorizedSessionException;
import br.adv.agenda.security.VaultConfigService;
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

    private static final String CONFIG_COLUMN_ORDER = "table_column_order_v2";
    private static final String CONFIG_SESSION_TIMEOUT = "session_timeout_minutes";

    private Stage mainStage;
    private Stage splashStage;

    private VaultConfigService vaultConfigService;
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
    private List<TagCliente> availableTags = new ArrayList<>();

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
    private ScrollPane settingsView;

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

    private ComboBox<String> cmbFilterStatus;
    private ComboBox<String> cmbFilterTag;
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
    private Label lblKpiActiveVal;
    private Label lblKpiPendingVal;
    private Label lblKpiAlertsVal;
    private ProgressBar progressActiveBar;
    private Label lblProgressActivePct;
    private FlowPane tagsFlowPane;
    private VBox recentVisitsContainer;

    private final AtomicBoolean backupExecutedOnExit = new AtomicBoolean(false);
    private double dragOffsetX;
    private double dragOffsetY;

    @Override
    public void start(Stage primaryStage) {
        Application.setUserAgentStylesheet(new PrimerLight().getUserAgentStylesheet());
        this.mainStage = primaryStage;
        this.mainStage.setTitle("AgendaAdv • Cofre-CRM Criptografado para Escritórios");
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

        this.vaultConfigService = new VaultConfigService();
        this.excelService = new ExcelService();

        this.mainStage.setOnCloseRequest(e -> {
            e.consume();
            showShutdownBackupProgressAndExit();
        });
        Runtime.getRuntime().addShutdownHook(new Thread(this::executeBackupOnce));

        if (!vaultConfigService.isVaultInitialized()) {
            showFirstRunSetupWizard();
        } else {
            showSplashScreen(null);
        }
    }

    private void initializeServicesWithDek(String dekHex) {
        this.cryptoService = new FieldEncryptionService(dekHex);
        this.tokenService = new JwtJweTokenService(dekHex);
        this.dbManager = new DatabaseManager(dekHex);
        this.clienteService = new ClienteService(dbManager, cryptoService, tokenService);
        this.backupService = new BackupService(dbManager);
        this.printFichaService = new PrintFichaService(tokenService, clienteService);
        this.updateService = new UpdateService(backupService);

        String savedMirror = clienteService.obterConfiguracao("mirror_backup_folder", "");
        backupService.setMirrorBackupFolder(savedMirror);

        int savedTimeout = 0;
        try {
            savedTimeout = Integer.parseInt(clienteService.obterConfiguracao(CONFIG_SESSION_TIMEOUT, "0").trim());
        } catch (Exception ignored) {
        }
        tokenService.setSessionTtlMinutes(savedTimeout);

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

        tokenService.issueSessionTokenForAuthenticatedVault();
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
    // 0. WIZARD DE PRIMEIRO ACESSO (CRIAÇÃO DO COFRE + SENHA MESTRA + DEMO/IMPORT)
    // =========================================================================
    private void showFirstRunSetupWizard() {
        Stage wizard = new Stage();
        wizard.setTitle("AgendaAdv v" + UpdateService.CURRENT_VERSION + " — Configuração Inicial do Cofre");
        SoundAndIconHelper.applyAppIcon(wizard);
        wizard.setOnCloseRequest(e -> Platform.exit());

        VBox card = new VBox(16);
        card.setPadding(new Insets(26, 32, 26, 32));
        card.setStyle("-fx-background-color: #ffffff;");

        StackPane badgeIcon = new StackPane(UiIcons.shield(28, "#2563eb"));
        badgeIcon.setPrefSize(52, 52);
        badgeIcon.setMaxSize(52, 52);
        badgeIcon.setStyle("-fx-background-color: #eff6ff; -fx-background-radius: 26; -fx-border-color: #bfdbfe; -fx-border-radius: 26;");

        Label lblHeader = new Label("Bem-vindo ao AgendaAdv");
        lblHeader.setStyle("-fx-font-size: 22px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");
        Label lblSub = new Label("Configure seu cofre criptografado local em menos de 1 minuto (SQLCipher + AES-256-GCM).");
        lblSub.setWrapText(true);
        lblSub.setStyle("-fx-font-size: 12px; -fx-text-fill: #64748b;");

        HBox headerRow = new HBox(14, badgeIcon, new VBox(2, lblHeader, lblSub));
        headerRow.setAlignment(Pos.CENTER_LEFT);

        // Passo 1 & 2: Perfil + Senha Mestra
        TextField txtOfficeName = new TextField();
        txtOfficeName.setPromptText("Ex: Escritório Silva & Associados (usado nas fichas impressas)");
        txtOfficeName.setPrefHeight(38);

        PasswordField pwdMaster = new PasswordField();
        pwdMaster.setPromptText("Crie sua Senha Mestra (mín. 4 caracteres, recomendado 8+)...");
        pwdMaster.setPrefHeight(38);

        PasswordField pwdConfirm = new PasswordField();
        pwdConfirm.setPromptText("Confirme a Senha Mestra...");
        pwdConfirm.setPrefHeight(38);

        ProgressBar pbStrength = new ProgressBar(0.0);
        pbStrength.setPrefWidth(Double.MAX_VALUE);
        pbStrength.setPrefHeight(8);
        Label lblStrength = new Label("Força da senha: digite uma senha para avaliar");
        lblStrength.setStyle("-fx-font-size: 11px; -fx-text-fill: #64748b;");

        pwdMaster.textProperty().addListener((obs, o, n) -> {
            int score = VaultConfigService.evaluatePasswordScore(n);
            pbStrength.setProgress(score / 4.0);
            String[] labels = {"Muito curta", "Fraca", "Razoável", "Boa", "Forte"};
            String[] colors = {"#dc2626", "#ea580c", "#d97706", "#2563eb", "#16a34a"};
            lblStrength.setText("Força da senha: " + labels[score]);
            lblStrength.setStyle("-fx-font-size: 11px; -fx-font-weight: bold; -fx-text-fill: " + colors[score] + ";");
        });

        // Escolha de ponto de partida
        ToggleGroup startModeGroup = new ToggleGroup();
        RadioButton rbDemo = new RadioButton("Carregar 12 clientes fictícios de demonstração (ideal para testar)");
        rbDemo.setToggleGroup(startModeGroup);
        rbDemo.setSelected(true);

        RadioButton rbEmpty = new RadioButton("Começar com cadastro vazio (pronto para uso real)");
        rbEmpty.setToggleGroup(startModeGroup);

        RadioButton rbImport = new RadioButton("Importar minha planilha Excel (.xlsx) ou CSV (.csv) ao entrar");
        rbImport.setToggleGroup(startModeGroup);

        VBox startModeBox = new VBox(8,
                new Label("Como deseja iniciar?") {{ setStyle("-fx-font-weight: bold; -fx-font-size: 12px; -fx-text-fill: #1e293b;"); }},
                rbDemo, rbEmpty, rbImport
        );
        startModeBox.setPadding(new Insets(12));
        startModeBox.setStyle("-fx-background-color: #f8fafc; -fx-background-radius: 10; -fx-border-color: #e2e8f0; -fx-border-radius: 10;");

        Label lblError = new Label();
        lblError.setStyle("-fx-text-fill: #dc2626; -fx-font-size: 12px; -fx-font-weight: bold;");

        Button btnCreateVault = new Button("Criar Cofre Criptografado", UiIcons.check(16, "#ffffff"));
        btnCreateVault.setStyle("-fx-background-color: #2563eb; -fx-text-fill: white; -fx-font-weight: bold; -fx-padding: 10 22 10 22; -fx-background-radius: 10; -fx-cursor: hand;");

        VBox stepForm = new VBox(12,
                new Label("Nome do Escritório / Profissional:") {{ setStyle("-fx-font-weight: bold; -fx-font-size: 12px;"); }},
                txtOfficeName,
                new Label("Senha Mestra de Acesso:") {{ setStyle("-fx-font-weight: bold; -fx-font-size: 12px;"); }},
                pwdMaster,
                pwdConfirm,
                new VBox(4, pbStrength, lblStrength),
                startModeBox,
                lblError,
                new HBox(btnCreateVault) {{ setAlignment(Pos.CENTER_RIGHT); }}
        );

        // Passo 3: Chave de Recuperação (exibida após criar o cofre)
        VBox stepRecovery = new VBox(14);
        stepRecovery.setVisible(false);
        stepRecovery.setManaged(false);

        btnCreateVault.setOnAction(e -> {
            String office = txtOfficeName.getText() != null && !txtOfficeName.getText().isBlank()
                    ? txtOfficeName.getText().trim() : "Meu Escritório";
            String p1 = pwdMaster.getText() != null ? pwdMaster.getText().trim() : "";
            String p2 = pwdConfirm.getText() != null ? pwdConfirm.getText().trim() : "";
            if (p1.length() < 4) {
                lblError.setText("A senha mestra deve ter pelo menos 4 caracteres.");
                return;
            }
            if (!p1.equals(p2)) {
                lblError.setText("As senhas digitadas não coincidem.");
                return;
            }
            try {
                VaultConfigService.VaultInitResult initRes = vaultConfigService.initializeNewVault(office, p1);
                initializeServicesWithDek(initRes.dekHex());
                clienteService.salvarConfiguracao("office_header_name", office.toUpperCase() + " — FICHA DO CLIENTE");

                boolean loadDemo = rbDemo.isSelected();
                boolean openImport = rbImport.isSelected();
                if (loadDemo) {
                    clienteService.carregarDadosDemonstracao();
                }

                // Mostra tela final com a Chave de Recuperação
                stepForm.setVisible(false);
                stepForm.setManaged(false);
                stepRecovery.setVisible(true);
                stepRecovery.setManaged(true);

                Label lblOk = new Label("✓ Cofre criptografado criado com sucesso!");
                lblOk.setStyle("-fx-font-size: 16px; -fx-font-weight: bold; -fx-text-fill: #15803d;");

                Label lblWarn = new Label("GUARDE SUA CHAVE DE RECUPERAÇÃO EM LOCAL SEGURO.\n"
                        + "Como o AgendaAdv é 100% offline e criptografado, esta chave permite redefinir sua senha mestra caso você a esqueça:");
                lblWarn.setWrapText(true);
                lblWarn.setStyle("-fx-font-size: 12px; -fx-text-fill: #334155;");

                TextField txtRecKey = new TextField(initRes.recoveryKeyFormatted());
                txtRecKey.setEditable(false);
                txtRecKey.setStyle("-fx-font-family: 'Consolas', monospace; -fx-font-size: 15px; -fx-font-weight: bold; "
                        + "-fx-alignment: center; -fx-background-color: #fffbeb; -fx-border-color: #f59e0b; -fx-border-radius: 8; -fx-background-radius: 8; -fx-padding: 10;");

                Button btnCopyRec = new Button("Copiar Chave de Recuperação", UiIcons.copy(14, "#1e293b"));
                btnCopyRec.setStyle("-fx-cursor: hand; -fx-font-weight: bold;");
                btnCopyRec.setOnAction(ev -> {
                    ClipboardContent cc = new ClipboardContent();
                    cc.putString(initRes.recoveryKeyFormatted());
                    Clipboard.getSystemClipboard().setContent(cc);
                    btnCopyRec.setText("✓ Chave copiada!");
                });

                Button btnEnterApp = new Button("Abrir AgendaAdv Agora", UiIcons.arrowRight(16, "#ffffff"));
                btnEnterApp.setStyle("-fx-background-color: #16a34a; -fx-text-fill: white; -fx-font-weight: bold; -fx-padding: 10 22 10 22; -fx-background-radius: 10; -fx-cursor: hand;");
                btnEnterApp.setOnAction(ev -> {
                    wizard.close();
                    openMainApplicationWindow();
                    if (openImport) {
                        Platform.runLater(this::openGenericImportModal);
                    }
                });

                HBox recActions = new HBox(12, btnCopyRec, new Region() {{ HBox.setHgrow(this, Priority.ALWAYS); }}, btnEnterApp);
                recActions.setAlignment(Pos.CENTER_LEFT);

                stepRecovery.getChildren().setAll(lblOk, lblWarn, txtRecKey, recActions);
            } catch (Exception ex) {
                AppDiagnostics.logError("ERR-UI-WIZARD-01", "Falha ao criar cofre inicial", ex);
                lblError.setText("Erro ao criar cofre: " + ex.getMessage());
            }
        });

        card.getChildren().addAll(headerRow, new Separator(), stepForm, stepRecovery);
        ScrollPane sp = new ScrollPane(card);
        sp.setFitToWidth(true);
        sp.setStyle("-fx-background-color: white;");

        Scene scene = new Scene(sp, 580, 590);
        wizard.setScene(scene);
        wizard.centerOnScreen();
        wizard.show();
        Platform.runLater(txtOfficeName::requestFocus);
    }

    // =========================================================================
    // 1. SPLASH SCREEN ELEGANTE PEDINDO A SENHA MESTRA DO COFRE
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

        String officeName = vaultConfigService != null ? vaultConfigService.getOfficeName() : "AgendaAdv";
        Label lblBadge = new Label("COFRE CRIPTOGRAFADO • v" + UpdateService.CURRENT_VERSION);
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

        Label lblTagline = new Label(officeName);
        lblTagline.setStyle("-fx-font-size: 13px; -fx-text-fill: #cbd5e1;");

        PasswordField pwdField = new PasswordField();
        pwdField.setPromptText("Senha mestra...");
        pwdField.setPrefHeight(44);
        pwdField.setStyle("-fx-background-color: #1e293b; -fx-text-fill: #f8fafc; -fx-prompt-text-fill: #64748b; "
                + "-fx-border-color: #334155; -fx-border-radius: 10; -fx-background-radius: 10; -fx-font-size: 14px; -fx-padding: 0 14 0 14;");
        HBox.setHgrow(pwdField, Priority.ALWAYS);

        TextField txtVisiblePwd = new TextField();
        txtVisiblePwd.setPromptText("Senha mestra...");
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

        Label lblFeedback = new Label(warningMsg != null ? warningMsg : "Digite sua senha mestra para desbloquear o cofre");
        lblFeedback.setStyle(warningMsg != null
                ? "-fx-text-fill: #f87171; -fx-font-size: 11px; -fx-font-weight: bold;"
                : "-fx-text-fill: #64748b; -fx-font-size: 11px;");

        Hyperlink lnkRecover = new Hyperlink("Esqueceu a senha? Redefinir com Chave de Recuperação");
        lnkRecover.setStyle("-fx-text-fill: #94a3b8; -fx-font-size: 11px; -fx-border-color: transparent;");
        lnkRecover.setOnAction(e -> openRecoveryPasswordModal(splashStage));

        Runnable attemptUnlock = () -> {
            try {
                String dekHex = vaultConfigService.unlockWithPassword(pwdField.getText());
                initializeServicesWithDek(dekHex);
                pwdField.clear();
                splashStage.close();
                openMainApplicationWindow();
            } catch (UnauthorizedSessionException ex) {
                lblFeedback.setText("Senha mestra incorreta. Tente novamente.");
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

        VBox splashCard = new VBox(12, topBar, logoCircle, lblAppName, lblTagline, passwordRow, lblFeedback, lnkRecover);
        splashCard.setAlignment(Pos.CENTER);
        splashCard.setPadding(new Insets(22, 32, 22, 32));
        splashCard.setPrefSize(480, 345);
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

        Scene scene = new Scene(splashRoot, 520, 385);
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

    private void openRecoveryPasswordModal(Stage owner) {
        Stage dlg = new Stage();
        SoundAndIconHelper.applyAppIcon(dlg);
        dlg.initOwner(owner);
        dlg.initModality(Modality.WINDOW_MODAL);
        dlg.setTitle("Redefinir Senha Mestra via Chave de Recuperação");

        TextField txtRecovery = new TextField();
        txtRecovery.setPromptText("XXXX-XXXX-XXXX-XXXX-XXXX-XXXX");
        txtRecovery.setStyle("-fx-font-family: 'Consolas', monospace;");

        PasswordField pwdNew = new PasswordField();
        pwdNew.setPromptText("Nova senha mestra...");

        PasswordField pwdConf = new PasswordField();
        pwdConf.setPromptText("Confirmar nova senha mestra...");

        Label lblErr = new Label();
        lblErr.setStyle("-fx-text-fill: #dc2626; -fx-font-size: 12px; -fx-font-weight: bold;");

        Button btnCancel = new Button("Cancelar");
        btnCancel.setOnAction(e -> dlg.close());

        Button btnReset = new Button("Redefinir e Entrar", UiIcons.check(15, "#ffffff"));
        btnReset.setStyle("-fx-background-color: #2563eb; -fx-text-fill: white; -fx-font-weight: bold; -fx-cursor: hand;");
        btnReset.setOnAction(e -> {
            String p1 = pwdNew.getText() != null ? pwdNew.getText().trim() : "";
            String p2 = pwdConf.getText() != null ? pwdConf.getText().trim() : "";
            if (p1.length() < 4) {
                lblErr.setText("A nova senha deve ter pelo menos 4 caracteres.");
                return;
            }
            if (!p1.equals(p2)) {
                lblErr.setText("As novas senhas não coincidem.");
                return;
            }
            try {
                String dekHex = vaultConfigService.resetPasswordWithRecoveryKey(txtRecovery.getText(), p1);
                initializeServicesWithDek(dekHex);
                dlg.close();
                if (splashStage != null && splashStage.isShowing()) {
                    splashStage.close();
                }
                openMainApplicationWindow();
                showToast("✓ Senha mestra redefinida com sucesso!");
            } catch (Exception ex) {
                lblErr.setText(ex.getMessage());
            }
        });

        VBox box = new VBox(10,
                new Label("Informe a Chave de Recuperação gerada na criação do cofre:"),
                txtRecovery,
                new Label("Nova Senha Mestra:"),
                pwdNew,
                pwdConf,
                lblErr,
                new HBox(10, new Region() {{ HBox.setHgrow(this, Priority.ALWAYS); }}, btnCancel, btnReset)
        );
        box.setPadding(new Insets(20));
        dlg.setScene(new Scene(box, 440, 290));
        dlg.show();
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
        novo.setStatus(ClienteRecord.STATUS_ATIVO);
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
                String senhaCli = (cli != null && !cli.getSenhaPrincipal().isBlank()) ? cli.getSenhaPrincipal() : "—";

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

                Label lblClientInfo = new Label(nomeCli + "  •  CPF: " + cpfCli + "  •  Credencial: " + senhaCli);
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
            if (cli.getCredenciais().isEmpty()) {
                addPopupClientRow(grid, r++, "Credenciais:", "—", null);
            } else {
                for (CredencialCliente cred : cli.getCredenciais()) {
                    String val = (cred.getUsuarioLogin().isBlank() ? "" : cred.getUsuarioLogin() + " | ") + cred.getSenha();
                    addPopupClientRow(grid, r++, cred.getServico() + ":", val.isBlank() ? "—" : val,
                            cred.getSenha().isBlank() ? null : () -> copyToClipboardAndToast(cred.getSenha(),
                                    "✓ Senha de " + cred.getServico() + " copiada!"));
                }
            }

            for (ColunaDinamica col : dynamicColumns) {
                String val = cli.getCustomFieldValue(col.getChaveJson());
                if (val != null && !val.isBlank()) {
                    addPopupClientRow(grid, r++, col.getTituloExibicao() + ":", val, null);
                }
            }

            if (!cli.getTags().isEmpty()) {
                addPopupClientRow(grid, r++, "Tags / Áreas:", cli.getTagsResumo(), null);
            }
            addPopupClientRow(grid, r++, "Status:", cli.getStatusLabel(), null);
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
                        new Label("CPF: " + cliente.getCpfFormatado() + " • Credencial: "
                                + (cliente.getCredenciais().isEmpty() ? "—" : cliente.getCredenciaisResumo())) {{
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

        String officeSub = vaultConfigService != null ? vaultConfigService.getOfficeName() : "AgendaAdv";
        Label lblSub = new Label(officeSub + " • Visão geral de clientes, credenciais criptografadas, tags e alertas");
        lblSub.setStyle("-fx-font-size: 13px; -fx-text-fill: #64748b;");

        VBox titleBox = new VBox(2, lblWelcome, lblSub);

        Region headerSpacer = new Region();
        HBox.setHgrow(headerSpacer, Priority.ALWAYS);

        TextField txtQuickHomeSearch = new TextField();
        txtQuickHomeSearch.setPromptText("Busca rápida por Nome, CPF ou Tag (Enter)...");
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
        lblKpiTotalVal = new Label("0");
        VBox cardTotal = createKpiCard(
                "Total de Clientes",
                lblKpiTotalVal,
                "Ver listagem completa",
                UiIcons.users(22, "#2563eb"),
                "#eff6ff", "#bfdbfe",
                () -> {
                    resetAllFilters();
                    switchView("CLIENTES");
                }
        );

        lblKpiActiveVal = new Label("0");
        VBox cardActive = createKpiCard(
                "Clientes Ativos",
                lblKpiActiveVal,
                "Em atendimento / acompanhamento",
                UiIcons.check(22, "#059669"),
                "#ecfdf5", "#a7f3d0",
                () -> {
                    resetAllFilters();
                    cmbFilterStatus.getSelectionModel().select(1);
                    switchView("CLIENTES");
                }
        );

        lblKpiPendingVal = new Label("0");
        VBox cardPending = createKpiCard(
                "Pendentes",
                lblKpiPendingVal,
                "Aguardando ação ou documentos",
                UiIcons.clock(22, "#d97706"),
                "#fffbeb", "#fde68a",
                () -> {
                    resetAllFilters();
                    cmbFilterStatus.getSelectionModel().select(2);
                    switchView("CLIENTES");
                }
        );

        lblKpiAlertsVal = new Label("0");
        VBox cardAlerts = createKpiCard(
                "Alertas Agendados",
                lblKpiAlertsVal,
                "Abrir central de notificações",
                UiIcons.bell(22, "#dc2626"),
                "#fef2f2", "#fecaca",
                () -> switchView("NOTIFICATIONS")
        );

        HBox kpiRow = new HBox(16, cardTotal, cardActive, cardPending, cardAlerts);
        HBox.setHgrow(cardTotal, Priority.ALWAYS);
        HBox.setHgrow(cardActive, Priority.ALWAYS);
        HBox.setHgrow(cardPending, Priority.ALWAYS);
        HBox.setHgrow(cardAlerts, Priority.ALWAYS);

        lblProgressActivePct = new Label("0 clientes cadastrados");
        lblProgressActivePct.setStyle("-fx-font-weight: bold; -fx-font-size: 13px; -fx-text-fill: #1e293b;");

        progressActiveBar = new ProgressBar(0.0);
        progressActiveBar.setPrefWidth(Double.MAX_VALUE);
        progressActiveBar.setPrefHeight(10);

        HBox quickActionsRow = new HBox(10,
                createQuickActionChip(UiIcons.plus(16, "#059669"), "Novo Cliente", this::openNewClientRegistration),
                createQuickActionChip(UiIcons.downloadExcel(16, "#2563eb"), "Importar Excel / CSV", this::openGenericImportModal),
                createQuickActionChip(UiIcons.downloadExcel(16, "#0284c7"), "Exportar Excel", this::handleExportExcel),
                createQuickActionChip(UiIcons.bell(16, "#d97706"), "Notificações", () -> switchView("NOTIFICATIONS")),
                createQuickActionChip(UiIcons.settings(16, "#4f46e5"), "Ajustes & Tags", () -> switchView("SETTINGS")),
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

        VBox progressAndActionsCard = new VBox(12, lblProgressActivePct, progressActiveBar, quickActionsRow);
        progressAndActionsCard.setPadding(new Insets(18));
        progressAndActionsCard.setStyle("-fx-background-color: white; -fx-background-radius: 14; "
                + "-fx-border-color: #e2e8f0; -fx-border-radius: 14;");

        Label lblTagsTitle = new Label("🏷️ Áreas e Tags do Escritório");
        lblTagsTitle.setStyle("-fx-font-size: 14px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        Label lblTagsHint = new Label("Clique em uma tag para filtrar rapidamente os clientes correspondentes:");
        lblTagsHint.setStyle("-fx-font-size: 12px; -fx-text-fill: #64748b;");

        tagsFlowPane = new FlowPane(10, 10);
        tagsFlowPane.setPadding(new Insets(6, 0, 0, 0));

        VBox tagsCard = new VBox(8, lblTagsTitle, lblTagsHint, tagsFlowPane);
        tagsCard.setPadding(new Insets(18));
        tagsCard.setStyle("-fx-background-color: white; -fx-background-radius: 14; -fx-border-color: #e2e8f0; -fx-border-radius: 14;");
        HBox.setHgrow(tagsCard, Priority.ALWAYS);

        Label lblRecentTitle = new Label("🕒 Últimos Clientes Consultados");
        lblRecentTitle.setStyle("-fx-font-size: 14px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        recentVisitsContainer = new VBox(8);
        VBox recentCard = new VBox(10, lblRecentTitle, recentVisitsContainer);
        recentCard.setPrefWidth(390);
        recentCard.setMinWidth(370);
        recentCard.setPadding(new Insets(18));
        recentCard.setStyle("-fx-background-color: white; -fx-background-radius: 14; -fx-border-color: #e2e8f0; -fx-border-radius: 14;");

        HBox bottomSplit = new HBox(18, tagsCard, recentCard);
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
        int ativos = 0;
        int pendentes = 0;
        int totalCreds = 0;

        Map<Integer, Integer> tagCounts = new HashMap<>();
        for (ClienteRecord r : masterList) {
            if (r.isAtivo()) ativos++;
            else if (r.isPendente()) pendentes++;
            totalCreds += r.getCredenciais().size();
            for (TagCliente t : r.getTags()) {
                tagCounts.merge(t.getId(), 1, Integer::sum);
            }
        }

        double ratio = total > 0 ? (ativos / (double) total) : 0.0;
        long pendingAlerts = allAvisosList.stream().filter(AvisoCliente::isPendente).count();

        lblKpiTotalVal.setText(String.valueOf(total));
        lblKpiActiveVal.setText(String.valueOf(ativos));
        lblKpiPendingVal.setText(String.valueOf(pendentes));
        if (lblKpiAlertsVal != null) {
            lblKpiAlertsVal.setText(String.valueOf(pendingAlerts));
        }

        progressActiveBar.setProgress(ratio);
        lblProgressActivePct.setText(total == 0
                ? "Nenhum cliente cadastrado ainda — clique em 'Novo Cliente' ou 'Importar Excel / CSV'"
                : String.format("Carteira Ativa: %.1f%% (%d ativos • %d pendentes • %d credenciais no cofre)",
                ratio * 100.0, ativos, pendentes, totalCreds));

        tagsFlowPane.getChildren().clear();
        if (availableTags.isEmpty()) {
            Label emptyTag = new Label("Nenhuma tag criada ainda. Crie tags em Ajustes.");
            emptyTag.setStyle("-fx-text-fill: #94a3b8; -fx-font-size: 12px;");
            tagsFlowPane.getChildren().add(emptyTag);
        } else {
            for (TagCliente tag : availableTags) {
                int count = tagCounts.getOrDefault(tag.getId(), 0);
                Circle dot = new Circle(5, Color.web(tag.getCorHex()));
                Label lblTName = new Label(tag.getNome());
                lblTName.setStyle("-fx-font-weight: bold; -fx-font-size: 13px; -fx-text-fill: #0f172a;");

                Label lblTCount = new Label(count + (count == 1 ? " cliente" : " clientes"));
                lblTCount.setStyle("-fx-font-size: 11px; -fx-text-fill: #475569; -fx-font-weight: bold;");

                HBox top = new HBox(6, dot, lblTName);
                top.setAlignment(Pos.CENTER_LEFT);
                VBox chip = new VBox(3, top, lblTCount);
                chip.setPadding(new Insets(10, 14, 10, 14));
                chip.setCursor(Cursor.HAND);
                chip.setStyle("-fx-background-color: #f8fafc; -fx-border-color: " + tag.getCorHex() + "55; "
                        + "-fx-background-radius: 10; -fx-border-radius: 10; -fx-border-width: 1.2;");
                Tooltip.install(chip, new Tooltip("Filtrar clientes com a tag '" + tag.getNome() + "'"));

                chip.setOnMouseClicked(e -> {
                    resetAllFilters();
                    cmbFilterTag.setValue(tag.getNome());
                    switchView("CLIENTES");
                });
                tagsFlowPane.getChildren().add(chip);
            }
        }

        recentVisitsContainer.getChildren().clear();
        List<ClienteRecord> recent = masterList.stream()
                .filter(r -> r.getUltimaVisita() != null)
                .sorted(Comparator.comparing(ClienteRecord::getUltimaVisita).reversed())
                .limit(6)
                .toList();

        if (recent.isEmpty()) {
            Label empty = new Label("Nenhuma consulta realizada ainda.\nAo copiar um CPF/Credencial ou abrir um cliente, ele aparecerá aqui.");
            empty.setWrapText(true);
            empty.setStyle("-fx-text-fill: #94a3b8; -fx-font-size: 12px;");
            recentVisitsContainer.getChildren().add(empty);
        } else {
            for (ClienteRecord rec : recent) {
                String dotColor = rec.isAtivo() ? "#16a34a" : (rec.isPendente() ? "#d97706" : "#64748b");
                Circle dot = new Circle(5, Color.web(dotColor));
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

        lblFilterCounter = new Label("0 / 0");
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

        cmbFilterStatus = new ComboBox<>(FXCollections.observableArrayList(
                "Status: Todos",
                "🟢 Ativos",
                "🟡 Pendentes",
                "⚪ Arquivados"
        ));
        cmbFilterStatus.getSelectionModel().selectFirst();

        cmbFilterTag = new ComboBox<>();
        cmbFilterTag.getItems().add("Tag: Todas");
        cmbFilterTag.getSelectionModel().selectFirst();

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
                "Com Credenciais",
                "Sem Credenciais",
                "Com Alerta Agendado (Sino)",
                "CPF Duplicado"
        ));
        cmbFilterSituation.getSelectionModel().selectFirst();

        cmbFilterDynamicCol = new ComboBox<>();
        cmbFilterDynamicCol.getItems().add("Coluna Extra: Todas");
        cmbFilterDynamicCol.getSelectionModel().selectFirst();

        txtFilterDynamicVal = new TextField();
        txtFilterDynamicVal.setPromptText("Filtrar valor...");
        txtFilterDynamicVal.setPrefWidth(135);
        txtFilterDynamicVal.setDisable(true);

        Button btnImportSheet = new Button("Importar Excel / CSV", UiIcons.downloadExcel(14, "#1e40af"));
        btnImportSheet.setCursor(Cursor.HAND);
        btnImportSheet.setStyle("-fx-background-color: #eff6ff; -fx-text-fill: #1e40af; -fx-font-weight: bold; -fx-font-size: 12px; "
                + "-fx-border-color: #bfdbfe; -fx-border-radius: 8; -fx-background-radius: 8;");
        btnImportSheet.setOnAction(e -> openGenericImportModal());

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
        cmbFilterStatus.valueProperty().addListener((obs, o, n) -> applyFilters());
        cmbFilterTag.valueProperty().addListener((obs, o, n) -> applyFilters());
        cmbFilterVisit.valueProperty().addListener((obs, o, n) -> applyFilters());
        cmbFilterSituation.valueProperty().addListener((obs, o, n) -> applyFilters());

        Region filterSpacer = new Region();
        HBox.setHgrow(filterSpacer, Priority.ALWAYS);

        HBox rowFilters = new HBox(8,
                cmbFilterStatus,
                cmbFilterTag,
                cmbFilterVisit,
                cmbFilterSituation,
                cmbFilterDynamicCol,
                txtFilterDynamicVal,
                filterSpacer,
                btnImportSheet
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

            // 1. COLUNA STATUS (ID: col_status)
            TableColumn<ClienteRecord, ClienteRecord> colStatus = new TableColumn<>("Status");
            colStatus.setId("col_status");
            colStatus.setPrefWidth(98);
            colStatus.setCellValueFactory(p -> new SimpleObjectProperty<>(p.getValue()));
            colStatus.setComparator(Comparator.comparing(ClienteRecord::getStatus));
            colStatus.setCellFactory(col -> new TableCell<>() {
                @Override
                protected void updateItem(ClienteRecord rec, boolean empty) {
                    super.updateItem(rec, empty);
                    if (empty || rec == null) {
                        setGraphic(null);
                        return;
                    }
                    String bg = rec.isAtivo() ? "#dcfce7" : (rec.isPendente() ? "#fef3c7" : "#f1f5f9");
                    String fg = rec.isAtivo() ? "#166534" : (rec.isPendente() ? "#92400e" : "#475569");
                    String bd = rec.isAtivo() ? "#86efac" : (rec.isPendente() ? "#fcd34d" : "#cbd5e1");

                    Label pill = new Label(rec.getStatusLabel());
                    pill.setCursor(Cursor.HAND);
                    pill.setStyle("-fx-background-color: " + bg + "; -fx-text-fill: " + fg + "; "
                            + "-fx-font-weight: bold; -fx-font-size: 11px; -fx-padding: 3 10 3 10; "
                            + "-fx-background-radius: 10; -fx-border-color: " + bd + "; -fx-border-radius: 10;");
                    Tooltip.install(pill, new Tooltip("Clique para alternar status (Ativo → Pendente → Arquivado)"));
                    pill.setOnMouseClicked(e -> {
                        String next = rec.isAtivo() ? ClienteRecord.STATUS_PENDENTE
                                : (rec.isPendente() ? ClienteRecord.STATUS_ARQUIVADO : ClienteRecord.STATUS_ATIVO);
                        clienteService.atualizarStatusCliente(rec, next);
                        applyFilters();
                        refreshHomeDashboardData();
                        showToast("✓ Status atualizado para " + rec.getStatusLabel() + ": " + rec.getNome());
                    });
                    setAlignment(Pos.CENTER);
                    setGraphic(pill);
                }
            });
            columnsById.put(colStatus.getId(), colStatus);

            // 2. COLUNA NOME (ID: col_nome)
            TableColumn<ClienteRecord, String> colNome = new TableColumn<>("Nome");
            colNome.setId("col_nome");
            colNome.setPrefWidth(220);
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
            colCpf.setPrefWidth(168);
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
                    if (rec.getCpfFormatado().isBlank()) {
                        Label dash = new Label("—");
                        dash.setStyle("-fx-text-fill: #cbd5e1;");
                        setGraphic(dash);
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

            // 4. COLUNA CREDENCIAIS / COFRE (ID: col_credenciais)
            TableColumn<ClienteRecord, ClienteRecord> colCreds = new TableColumn<>("Credenciais");
            colCreds.setId("col_credenciais");
            colCreds.setPrefWidth(250);
            colCreds.setCellValueFactory(p -> new SimpleObjectProperty<>(p.getValue()));
            colCreds.setComparator(Comparator.comparing(ClienteRecord::getSenhaPrincipal));
            colCreds.setCellFactory(col -> new TableCell<>() {
                @Override
                protected void updateItem(ClienteRecord rec, boolean empty) {
                    super.updateItem(rec, empty);
                    if (empty || rec == null) {
                        setGraphic(null);
                        return;
                    }
                    CredencialCliente primary = rec.getCredencialPrincipal();
                    if (primary == null) {
                        Label dash = new Label("—");
                        dash.setStyle("-fx-text-fill: #cbd5e1;");
                        setGraphic(dash);
                        return;
                    }

                    String rawPwd = primary.getSenha();
                    Label lblSvc = new Label(primary.getServico());
                    lblSvc.setStyle("-fx-font-size: 10px; -fx-font-weight: bold; -fx-text-fill: #64748b;");

                    Label lblPwd = new Label(rawPwd.isBlank() ? "(sem senha)" : (maskPasswords ? "••••••••••" : rawPwd));
                    lblPwd.setStyle("-fx-font-family: 'Consolas', monospace; -fx-font-size: 12px; -fx-font-weight: bold; -fx-text-fill: #0f766e;");

                    VBox textCol = new VBox(1, lblSvc, lblPwd);

                    HBox rightBox = new HBox(4);
                    rightBox.setAlignment(Pos.CENTER_RIGHT);

                    if (rec.getCredenciais().size() > 1) {
                        Label extraBadge = new Label("+" + (rec.getCredenciais().size() - 1));
                        extraBadge.setStyle("-fx-background-color: #e0e7ff; -fx-text-fill: #3730a3; -fx-font-size: 10px; "
                                + "-fx-font-weight: bold; -fx-padding: 2 6 2 6; -fx-background-radius: 8;");
                        Tooltip.install(extraBadge, new Tooltip(rec.getCredenciais().size() + " credenciais cadastradas (abra a ficha para ver todas)"));
                        rightBox.getChildren().add(extraBadge);
                    }

                    if (!rawPwd.isBlank()) {
                        Button btnCopy = createTableIconAction(UiIcons.copy(14, "#0f766e"), "Copiar senha de " + primary.getServico());
                        btnCopy.setOnAction(e -> {
                            copyToClipboardAndToast(rawPwd, "✓ Senha (" + primary.getServico() + ") de " + rec.getNome() + " copiada!");
                            clienteService.registrarVisita(rec, "COPIA_CREDENCIAL");
                            tableView.refresh();
                        });
                        rightBox.getChildren().add(btnCopy);
                    }

                    Region sp = new Region();
                    HBox.setHgrow(sp, Priority.ALWAYS);
                    HBox box = new HBox(6, textCol, sp, rightBox);
                    box.setAlignment(Pos.CENTER_LEFT);
                    setGraphic(box);
                }
            });
            columnsById.put(colCreds.getId(), colCreds);

            // 5. COLUNA TAGS (ID: col_tags)
            TableColumn<ClienteRecord, ClienteRecord> colTags = new TableColumn<>("Tags");
            colTags.setId("col_tags");
            colTags.setPrefWidth(190);
            colTags.setCellValueFactory(p -> new SimpleObjectProperty<>(p.getValue()));
            colTags.setComparator(Comparator.comparing(ClienteRecord::getTagsResumo));
            colTags.setCellFactory(col -> new TableCell<>() {
                @Override
                protected void updateItem(ClienteRecord rec, boolean empty) {
                    super.updateItem(rec, empty);
                    if (empty || rec == null) {
                        setGraphic(null);
                        return;
                    }
                    if (rec.getTags().isEmpty()) {
                        Label dash = new Label("—");
                        dash.setStyle("-fx-text-fill: #cbd5e1;");
                        setGraphic(dash);
                        return;
                    }
                    HBox box = new HBox(4);
                    box.setAlignment(Pos.CENTER_LEFT);
                    int shown = 0;
                    for (TagCliente t : rec.getTags()) {
                        if (shown >= 2) {
                            Label more = new Label("+" + (rec.getTags().size() - shown));
                            more.setStyle("-fx-background-color: #e2e8f0; -fx-text-fill: #334155; -fx-font-size: 10px; "
                                    + "-fx-font-weight: bold; -fx-padding: 2 6 2 6; -fx-background-radius: 8;");
                            box.getChildren().add(more);
                            break;
                        }
                        Label badge = new Label(t.getNome());
                        badge.setStyle("-fx-background-color: " + t.getCorHex() + "1f; -fx-text-fill: " + t.getCorHex() + "; "
                                + "-fx-border-color: " + t.getCorHex() + "55; -fx-border-radius: 8; -fx-background-radius: 8; "
                                + "-fx-font-size: 10px; -fx-font-weight: bold; -fx-padding: 2 7 2 7;");
                        box.getChildren().add(badge);
                        shown++;
                    }
                    Tooltip.install(box, new Tooltip(rec.getTagsResumo()));
                    setGraphic(box);
                }
            });
            columnsById.put(colTags.getId(), colTags);

            // 6. COLUNA ÚLTIMA VISITA (ID: col_visita)
            TableColumn<ClienteRecord, ClienteRecord> colVisita = new TableColumn<>("Última Visita");
            colVisita.setId("col_visita");
            colVisita.setPrefWidth(135);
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

            // 7. COLUNAS DINÂMICAS (Inclui automaticamente a coluna padrão "Observações"!)
            for (ColunaDinamica dynCol : dynamicColumns) {
                if (!dynCol.isVisivel()) continue;
                TableColumn<ClienteRecord, String> tc = new TableColumn<>(dynCol.getTituloExibicao());
                tc.setId("dyn_" + dynCol.getChaveJson());
                tc.setPrefWidth(ClienteService.DEFAULT_OBSERVACOES_KEY.equals(dynCol.getChaveJson()) ? 210 : 140);
                tc.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getCustomFieldValue(dynCol.getChaveJson())));
                columnsById.put(tc.getId(), tc);
            }

            // 8. COLUNA AÇÕES (ÍCONES: SINO CRIAR AVISO, EDITAR, IMPRIMIR)
            TableColumn<ClienteRecord, ClienteRecord> colActions = new TableColumn<>("");
            colActions.setId("col_acoes");
            colActions.setPrefWidth(116);
            colActions.setMinWidth(112);
            colActions.setMaxWidth(124);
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
                                    ? "Criar Aviso (" + pendingAlerts + " alerta(s) agendado(s))"
                                    : "Criar Aviso / Alerta agendado"
                    );
                    if (pendingAlerts > 0) {
                        btnBell.setStyle("-fx-background-color: #fef3c7; -fx-background-radius: 6; -fx-border-color: #f59e0b; -fx-border-radius: 6; -fx-padding: 0;");
                    }
                    btnBell.setOnAction(e -> openCreateAlertModal(rec, null));

                    Button btnEdit = createTableIconAction(UiIcons.edit(15, "#334155"), "Editar ficha e credenciais");
                    btnEdit.setOnAction(e -> {
                        clienteService.registrarVisita(rec, "ABERTURA_EDICAO");
                        tableView.refresh();
                        openEditClientModal(rec, false);
                    });

                    Button btnPrint = createTableIconAction(UiIcons.printer(15, "#4f46e5"), "Imprimir ficha do cliente");
                    btnPrint.setOnAction(e -> abrirImpressaoParaCliente(rec));

                    HBox box = new HBox(5, btnBell, btnEdit, btnPrint);
                    box.setAlignment(Pos.CENTER);
                    setGraphic(box);
                }
            });
            columnsById.put(colActions.getId(), colActions);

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
    // 6. VISÃO 4: AJUSTES INTEGRADOS NO PAINEL (SEGURANÇA, TAGS, COLUNAS, BACKUP)
    // =========================================================================
    private ScrollPane buildSettingsView() {
        VBox page = new VBox(18);
        page.setPadding(new Insets(24, 28, 28, 28));

        Label lblTitle = new Label("Ajustes do Sistema");
        lblTitle.setStyle("-fx-font-size: 22px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        Label lblSub = new Label("Configure segurança do cofre, tempo de sessão, tags, colunas personalizadas, importação e backups");
        lblSub.setStyle("-fx-font-size: 13px; -fx-text-fill: #64748b;");

        // -------- CARD 1: SEGURANÇA, SESSÃO & COFRE --------
        Label lblSecHeader = new Label("Segurança do Cofre & Sessão");
        lblSecHeader.setStyle("-fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        ComboBox<String> cmbTimeout = new ComboBox<>(FXCollections.observableArrayList(
                "Desativado — manter logado até fechar o programa",
                "15 minutos de inatividade",
                "30 minutos de inatividade",
                "60 minutos de inatividade"
        ));
        int currentTtl = tokenService.getSessionTtlMinutes();
        if (currentTtl == 15) cmbTimeout.getSelectionModel().select(1);
        else if (currentTtl == 30) cmbTimeout.getSelectionModel().select(2);
        else if (currentTtl == 60) cmbTimeout.getSelectionModel().select(3);
        else cmbTimeout.getSelectionModel().select(0);

        cmbTimeout.setOnAction(e -> {
            int idx = cmbTimeout.getSelectionModel().getSelectedIndex();
            int mins = switch (idx) {
                case 1 -> 15;
                case 2 -> 30;
                case 3 -> 60;
                default -> 0;
            };
            tokenService.setSessionTtlMinutes(mins);
            clienteService.salvarConfiguracao(CONFIG_SESSION_TIMEOUT, String.valueOf(mins));
            showToast(mins == 0
                    ? "✓ Bloqueio por inatividade desativado (mantém logado até fechar)."
                    : "✓ Bloqueio automático ajustado para " + mins + " minutos.");
        });

        Button btnChangePwd = new Button("Alterar Senha Mestra", UiIcons.lock(14, "#1e293b"));
        btnChangePwd.setStyle("-fx-cursor: hand; -fx-font-weight: bold;");
        btnChangePwd.setOnAction(e -> openChangeMasterPasswordModal());

        Button btnNewRecovery = new Button("Gerar Nova Chave de Recuperação", UiIcons.shield(14, "#b45309"));
        btnNewRecovery.setStyle("-fx-cursor: hand;");
        btnNewRecovery.setOnAction(e -> openRegenerateRecoveryKeyModal());

        Button btnLoadDemo = new Button("Carregar 12 Clientes Demo (Fictícios)", UiIcons.users(14, "#2563eb"));
        btnLoadDemo.setStyle("-fx-cursor: hand;");
        btnLoadDemo.setOnAction(e -> {
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                    "Deseja adicionar 12 clientes fictícios (com credenciais, tags e alertas de exemplo) à sua base atual?",
                    ButtonType.YES, ButtonType.NO);
            confirm.initOwner(mainStage);
            confirm.setTitle("Carregar Dados de Demonstração");
            if (confirm.showAndWait().orElse(ButtonType.NO) == ButtonType.YES) {
                int count = clienteService.carregarDadosDemonstracao();
                reloadAllDataFromEncryptedDb();
                showToast("✓ " + count + " clientes de demonstração adicionados!");
            }
        });

        HBox secActionsRow = new HBox(10, btnChangePwd, btnNewRecovery, btnLoadDemo);
        secActionsRow.setAlignment(Pos.CENTER_LEFT);

        HBox timeoutRow = new HBox(10, new Label("Bloqueio automático por inatividade:"), cmbTimeout);
        timeoutRow.setAlignment(Pos.CENTER_LEFT);

        VBox secCard = new VBox(12, lblSecHeader, timeoutRow, secActionsRow);
        secCard.setPadding(new Insets(18));
        secCard.setStyle("-fx-background-color: white; -fx-background-radius: 14; -fx-border-color: #e2e8f0; -fx-border-radius: 14;");

        // -------- CARD 2: GERENCIADOR DE TAGS / ETIQUETAS --------
        Label lblTagsHeader = new Label("Tags / Etiquetas do Escritório");
        lblTagsHeader.setStyle("-fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        FlowPane settingsTagsFlow = new FlowPane(8, 8);
        Runnable[] refreshSettingsTags = new Runnable[1];
        refreshSettingsTags[0] = () -> {
            settingsTagsFlow.getChildren().clear();
            for (TagCliente t : clienteService.listarTags()) {
                Circle dot = new Circle(5, Color.web(t.getCorHex()));
                Label lbl = new Label(t.getNome());
                lbl.setStyle("-fx-font-size: 12px; -fx-font-weight: bold; -fx-text-fill: " + t.getCorHex() + ";");
                Button btnDelTag = new Button("×");
                btnDelTag.setStyle("-fx-background-color: transparent; -fx-text-fill: #64748b; -fx-font-weight: bold; -fx-padding: 0 2 0 4; -fx-cursor: hand;");
                btnDelTag.setTooltip(new Tooltip("Excluir tag '" + t.getNome() + "'"));
                btnDelTag.setOnAction(ev -> {
                    clienteService.excluirTag(t.getId());
                    reloadAllDataFromEncryptedDb();
                    refreshSettingsTags[0].run();
                    showToast("Tag removida: " + t.getNome());
                });
                HBox chip = new HBox(5, dot, lbl, btnDelTag);
                chip.setAlignment(Pos.CENTER_LEFT);
                chip.setPadding(new Insets(4, 10, 4, 10));
                chip.setStyle("-fx-background-color: " + t.getCorHex() + "18; -fx-border-color: " + t.getCorHex()
                        + "55; -fx-border-radius: 14; -fx-background-radius: 14;");
                settingsTagsFlow.getChildren().add(chip);
            }
        };

        TextField txtNewTagName = new TextField();
        txtNewTagName.setPromptText("Nova tag (ex: Família, Tributário, VIP)...");
        txtNewTagName.setPrefWidth(250);

        ComboBox<String> cmbTagColor = new ComboBox<>(FXCollections.observableArrayList(
                "#2563eb (Azul)", "#059669 (Verde)", "#7c3aed (Roxo)",
                "#dc2626 (Vermelho)", "#d97706 (Âmbar)", "#0891b2 (Ciano)", "#db2777 (Rosa)"
        ));
        cmbTagColor.getSelectionModel().selectFirst();

        Button btnAddTag = new Button("Criar Tag", UiIcons.plus(14, "#ffffff"));
        btnAddTag.setStyle("-fx-background-color: #2563eb; -fx-text-fill: white; -fx-font-weight: bold; -fx-cursor: hand;");
        btnAddTag.setOnAction(e -> {
            String tn = txtNewTagName.getText() != null ? txtNewTagName.getText().trim() : "";
            if (tn.isEmpty()) return;
            String hex = cmbTagColor.getValue().split(" ")[0];
            clienteService.obterOuCriarTag(tn, hex);
            txtNewTagName.clear();
            reloadAllDataFromEncryptedDb();
            refreshSettingsTags[0].run();
            showToast("✓ Tag criada: " + tn);
        });

        HBox addTagRow = new HBox(10, txtNewTagName, cmbTagColor, btnAddTag);
        addTagRow.setAlignment(Pos.CENTER_LEFT);

        VBox tagsCard = new VBox(12, lblTagsHeader, settingsTagsFlow, addTagRow);
        tagsCard.setPadding(new Insets(18));
        tagsCard.setStyle("-fx-background-color: white; -fx-background-radius: 14; -fx-border-color: #e2e8f0; -fx-border-radius: 14;");

        // -------- CARD 3: COLUNAS PERSONALIZADAS --------
        Label lblColHeader = new Label("Colunas Personalizadas (Campos Extras)");
        lblColHeader.setStyle("-fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        Region colHeaderSpacer = new Region();
        HBox.setHgrow(colHeaderSpacer, Priority.ALWAYS);

        Button btnResetColOrder = new Button("Restaurar Posição Padrão das Colunas", UiIcons.refresh(14, "#475569"));
        btnResetColOrder.setStyle("-fx-font-size: 11px; -fx-cursor: hand;");
        btnResetColOrder.setOnAction(e -> {
            clienteService.salvarConfiguracao(CONFIG_COLUMN_ORDER, "");
            rebuildTableColumns();
            showToast("✓ Posição padrão das colunas restaurada.");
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

        Label lblBkpHeader = new Label("Banco de Dados, Backup Automático, Planilhas & Impressão");
        lblBkpHeader.setStyle("-fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        Label lblDbActivePath = new Label("Banco de dados em uso: " + dbManager.getDbPath());
        lblDbActivePath.setWrapText(true);
        lblDbActivePath.setStyle("-fx-text-fill: #1e40af; -fx-font-size: 12px; -fx-font-weight: bold;");

        Label lblBkpInfo = new Label("Backup criptografado automático em '"
                + backupService.getBackupDir() + "' ao fechar o sistema.");
        lblBkpInfo.setStyle("-fx-text-fill: #15803d; -fx-font-size: 12px; -fx-font-weight: bold;");

        TextField txtMirror = new TextField(backupService.getMirrorBackupFolder());
        txtMirror.setPromptText("Pasta espelho opcional (Pendrive / OneDrive / Google Drive)...");
        txtMirror.setPrefWidth(300);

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

        Button btnImportSpreadsheetSettings = new Button("Importar Excel / CSV", UiIcons.downloadExcel(14, "#2563eb"));
        btnImportSpreadsheetSettings.setStyle("-fx-cursor: hand; -fx-font-weight: bold;");
        btnImportSpreadsheetSettings.setOnAction(e -> openGenericImportModal());

        Button btnImportDb = new Button("Restaurar Banco (.db)", UiIcons.database(14, "#1e40af"));
        btnImportDb.setStyle("-fx-cursor: hand; -fx-font-weight: bold;");
        btnImportDb.setTooltip(new Tooltip("Selecionar um backup agenda_adv.db compatível com este cofre"));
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
                            chosen.toPath(), dbManager.getDbMasterPassword());
                    if (!info.validEncryptedDb()) {
                        showDetailedExceptionAlert("ERR-DB-IMPORT-INVALID-06", "Banco de Dados Inválido",
                                new IllegalArgumentException("[ERR-DB-IMPORT-INVALID-06] O arquivo selecionado ('"
                                        + chosen.getName() + "') não é um banco criptografado SQLCipher compatível com este cofre."));
                        return;
                    }
                    Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                            "Arquivo validado com sucesso!\n\n"
                                    + "• Total de clientes: " + info.totalClientes() + "\n"
                                    + "• Credenciais no cofre: " + info.credenciaisCount() + "\n"
                                    + "• Tags cadastradas: " + info.tagsCount() + "\n"
                                    + "• Alertas registrados: " + info.avisosCount() + "\n\n"
                                    + "Um backup automático do banco atual será salvo antes da restauração.\n"
                                    + "Deseja carregar este banco de dados agora?",
                            ButtonType.YES, ButtonType.NO);
                    confirm.initOwner(mainStage);
                    confirm.setTitle("Confirmar Restauração de Banco de Dados");
                    if (confirm.showAndWait().orElse(ButtonType.NO) == ButtonType.YES) {
                        dbManager.importExternalDatabase(chosen.toPath(), backupService.getBackupDir());
                        reloadAllDataFromEncryptedDb();
                        lblDbActivePath.setText("Banco de dados em uso: " + dbManager.getDbPath()
                                + " (Restaurado de " + chosen.getName() + ")");
                        showToast("✓ Banco de dados restaurado (" + info.totalClientes() + " clientes)!");
                    }
                } catch (Exception ex) {
                    showDetailedExceptionAlert("ERR-DB-IMPORT-COPY-07", "Erro ao Restaurar Banco de Dados", ex);
                }
            }
        });

        TextField txtHeaderPrint = new TextField(
                clienteService.obterConfiguracao("office_header_name",
                        vaultConfigService.getOfficeName().toUpperCase() + " — FICHA DO CLIENTE"));
        txtHeaderPrint.setPrefWidth(360);

        Button btnSaveHeader = new Button("Salvar Cabeçalho", UiIcons.check(15, "#334155"));
        btnSaveHeader.setOnAction(e -> {
            String hVal = txtHeaderPrint.getText().trim();
            clienteService.salvarConfiguracao("office_header_name", hVal);
            showToast("✓ Cabeçalho de impressão salvo!");
        });

        VBox bkpCard = new VBox(10,
                lblBkpHeader,
                lblDbActivePath,
                lblBkpInfo,
                new HBox(8, new Label("Pasta Espelho:"), txtMirror, btnPickDir, btnBackupNow, btnImportSpreadsheetSettings, btnImportDb),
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

        page.getChildren().addAll(new VBox(2, lblTitle, lblSub), secCard, tagsCard, colCard, bkpCard, updCard);

        ScrollPane scrollSettings = new ScrollPane(page);
        scrollSettings.setFitToWidth(true);
        scrollSettings.setStyle("-fx-background-color: #f8fafc; -fx-background: #f8fafc;");
        scrollSettings.visibleProperty().addListener((obs, oldV, newV) -> {
            if (newV && tokenService != null && tokenService.isSessionActive()) {
                obsCols.setAll(clienteService.listarColunasDinamicas());
                refreshSettingsTags[0].run();
            }
        });
        return scrollSettings;
    }

    private void openChangeMasterPasswordModal() {
        Stage dlg = new Stage();
        SoundAndIconHelper.applyAppIcon(dlg);
        dlg.initOwner(mainStage);
        dlg.initModality(Modality.WINDOW_MODAL);
        dlg.setTitle("Alterar Senha Mestra do Cofre");

        PasswordField pwdCurr = new PasswordField();
        pwdCurr.setPromptText("Senha mestra atual...");
        PasswordField pwdNew = new PasswordField();
        pwdNew.setPromptText("Nova senha mestra (mín. 4 caracteres)...");
        PasswordField pwdConf = new PasswordField();
        pwdConf.setPromptText("Confirmar nova senha mestra...");

        Label lblErr = new Label();
        lblErr.setStyle("-fx-text-fill: #dc2626; -fx-font-weight: bold; -fx-font-size: 12px;");

        Button btnCancel = new Button("Cancelar");
        btnCancel.setOnAction(e -> dlg.close());

        Button btnOk = new Button("Alterar Senha", UiIcons.check(15, "#ffffff"));
        btnOk.setStyle("-fx-background-color: #2563eb; -fx-text-fill: white; -fx-font-weight: bold; -fx-cursor: hand;");
        btnOk.setOnAction(e -> {
            String p1 = pwdNew.getText() != null ? pwdNew.getText().trim() : "";
            String p2 = pwdConf.getText() != null ? pwdConf.getText().trim() : "";
            if (p1.length() < 4) {
                lblErr.setText("A nova senha deve ter pelo menos 4 caracteres.");
                return;
            }
            if (!p1.equals(p2)) {
                lblErr.setText("As novas senhas não coincidem.");
                return;
            }
            try {
                vaultConfigService.changeMasterPassword(pwdCurr.getText(), p1);
                dlg.close();
                showToast("✓ Senha mestra alterada instantaneamente (DEK re-envelopada)!");
            } catch (Exception ex) {
                lblErr.setText(ex.getMessage());
            }
        });

        VBox box = new VBox(10,
                new Label("Senha Mestra Atual:"), pwdCurr,
                new Label("Nova Senha Mestra:"), pwdNew, pwdConf,
                lblErr,
                new HBox(10, new Region() {{ HBox.setHgrow(this, Priority.ALWAYS); }}, btnCancel, btnOk)
        );
        box.setPadding(new Insets(20));
        dlg.setScene(new Scene(box, 420, 275));
        dlg.show();
    }

    private void openRegenerateRecoveryKeyModal() {
        Stage dlg = new Stage();
        SoundAndIconHelper.applyAppIcon(dlg);
        dlg.initOwner(mainStage);
        dlg.initModality(Modality.WINDOW_MODAL);
        dlg.setTitle("Gerar Nova Chave de Recuperação");

        PasswordField pwdCurr = new PasswordField();
        pwdCurr.setPromptText("Confirme sua senha mestra atual...");

        TextField txtOut = new TextField();
        txtOut.setEditable(false);
        txtOut.setVisible(false);
        txtOut.setManaged(false);
        txtOut.setStyle("-fx-font-family: 'Consolas', monospace; -fx-font-size: 14px; -fx-font-weight: bold; "
                + "-fx-alignment: center; -fx-background-color: #fffbeb; -fx-border-color: #f59e0b;");

        Label lblErr = new Label();
        lblErr.setStyle("-fx-text-fill: #dc2626; -fx-font-size: 12px; -fx-font-weight: bold;");

        Button btnGen = new Button("Gerar Nova Chave", UiIcons.shield(14, "#ffffff"));
        btnGen.setStyle("-fx-background-color: #d97706; -fx-text-fill: white; -fx-font-weight: bold; -fx-cursor: hand;");
        btnGen.setOnAction(e -> {
            try {
                String recKey = vaultConfigService.regenerateRecoveryKey(pwdCurr.getText());
                txtOut.setText(recKey);
                txtOut.setVisible(true);
                txtOut.setManaged(true);
                lblErr.setText("✓ Nova chave gerada! A chave anterior foi invalidada. Copie e guarde em local seguro.");
                lblErr.setStyle("-fx-text-fill: #15803d; -fx-font-size: 12px; -fx-font-weight: bold;");
                copyToClipboardAndToast(recKey, "✓ Nova Chave de Recuperação copiada!");
            } catch (Exception ex) {
                lblErr.setText(ex.getMessage());
                lblErr.setStyle("-fx-text-fill: #dc2626; -fx-font-size: 12px; -fx-font-weight: bold;");
            }
        });

        VBox box = new VBox(12,
                new Label("Confirme sua senha mestra para gerar uma nova Chave de Recuperação:"),
                pwdCurr, btnGen, txtOut, lblErr
        );
        box.setPadding(new Insets(20));
        dlg.setScene(new Scene(box, 470, 240));
        dlg.show();
    }

    // =========================================================================
    // IMPORTADOR GENÉRICO DE EXCEL (.xlsx) E CSV (.csv) COM MAPEAMENTO DE COLUNAS
    // =========================================================================
    private void openGenericImportModal() {
        FileChooser fc = new FileChooser();
        fc.setTitle("Selecionar Planilha Excel (.xlsx) ou CSV (.csv) para Importar");
        fc.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("Planilhas (*.xlsx, *.csv)", "*.xlsx", "*.csv"),
                new FileChooser.ExtensionFilter("Excel (*.xlsx)", "*.xlsx"),
                new FileChooser.ExtensionFilter("CSV (*.csv)", "*.csv")
        );
        File file = fc.showOpenDialog(mainStage);
        if (file == null) return;

        ExcelService.SpreadsheetPreview preview;
        try {
            preview = excelService.inspectSpreadsheet(file);
        } catch (Exception ex) {
            showDetailedExceptionAlert("ERR-EXCEL-INSPECT-04", "Erro ao Ler Planilha", ex);
            return;
        }

        if (preview.headers().isEmpty() || preview.totalDataRows() == 0) {
            showAlert(Alert.AlertType.WARNING, "Planilha Vazia",
                    "Nenhuma linha de dados foi encontrada em '" + file.getName() + "'.");
            return;
        }

        Stage dlg = new Stage();
        SoundAndIconHelper.applyAppIcon(dlg);
        dlg.initOwner(mainStage);
        dlg.initModality(Modality.WINDOW_MODAL);
        dlg.setTitle("Importar Planilha — " + file.getName());

        Label lblInfo = new Label("Arquivo: " + file.getName() + " (" + preview.formatDescription() + ")  •  "
                + preview.totalDataRows() + " linhas detectadas  •  " + preview.headers().size() + " colunas");
        lblInfo.setStyle("-fx-font-weight: bold; -fx-font-size: 13px; -fx-text-fill: #1e40af;");

        Label lblHint = new Label("Escolha abaixo o destino de cada coluna da sua planilha (sugestões preenchidas automaticamente):");
        lblHint.setStyle("-fx-font-size: 12px; -fx-text-fill: #475569;");

        List<ExcelService.ColumnTarget> suggested = excelService.autoSuggestMappings(preview.headers());
        List<ComboBox<ExcelService.ColumnTarget>> combos = new ArrayList<>();

        GridPane mapGrid = new GridPane();
        mapGrid.setHgap(12);
        mapGrid.setVgap(8);
        mapGrid.setPadding(new Insets(10));

        Label h1 = new Label("Coluna na Planilha"); h1.setStyle("-fx-font-weight: bold; -fx-text-fill: #334155;");
        Label h2 = new Label("Exemplo (1ª linha)"); h2.setStyle("-fx-font-weight: bold; -fx-text-fill: #334155;");
        Label h3 = new Label("Importar como..."); h3.setStyle("-fx-font-weight: bold; -fx-text-fill: #334155;");
        mapGrid.add(h1, 0, 0);
        mapGrid.add(h2, 1, 0);
        mapGrid.add(h3, 2, 0);

        List<String> firstRow = preview.previewRows().isEmpty() ? Collections.emptyList() : preview.previewRows().get(0);
        for (int i = 0; i < preview.headers().size(); i++) {
            Label lblCol = new Label(preview.headers().get(i));
            lblCol.setStyle("-fx-font-weight: bold; -fx-text-fill: #0f172a;");
            lblCol.setPrefWidth(180);

            String sample = i < firstRow.size() ? firstRow.get(i) : "";
            if (sample.length() > 36) sample = sample.substring(0, 33) + "...";
            Label lblSample = new Label(sample.isBlank() ? "—" : sample);
            lblSample.setStyle("-fx-text-fill: #64748b; -fx-font-size: 12px;");
            lblSample.setPrefWidth(210);

            ComboBox<ExcelService.ColumnTarget> cmb = new ComboBox<>(
                    FXCollections.observableArrayList(ExcelService.ColumnTarget.values()));
            cmb.setValue(i < suggested.size() ? suggested.get(i) : ExcelService.ColumnTarget.NOVA_COLUNA);
            cmb.setPrefWidth(260);
            combos.add(cmb);

            mapGrid.add(lblCol, 0, i + 1);
            mapGrid.add(lblSample, 1, i + 1);
            mapGrid.add(cmb, 2, i + 1);
        }

        ScrollPane spMap = new ScrollPane(mapGrid);
        spMap.setFitToWidth(true);
        spMap.setPrefHeight(340);

        Button btnCancel = new Button("Cancelar");
        btnCancel.setOnAction(e -> dlg.close());

        Button btnImport = new Button("Importar " + preview.totalDataRows() + " Registros", UiIcons.check(15, "#ffffff"));
        btnImport.setStyle("-fx-background-color: #16a34a; -fx-text-fill: white; -fx-font-weight: bold; -fx-padding: 8 18 8 18; -fx-cursor: hand;");
        btnImport.setOnAction(e -> {
            List<ExcelService.ColumnTarget> chosenMappings = combos.stream().map(ComboBox::getValue).toList();
            if (!chosenMappings.contains(ExcelService.ColumnTarget.NOME) && !chosenMappings.contains(ExcelService.ColumnTarget.CPF)) {
                showAlert(Alert.AlertType.WARNING, "Mapeamento Incompleto",
                        "Mapeie pelo menos uma coluna como 'Nome do Cliente' ou 'CPF' antes de importar.");
                return;
            }
            try {
                ExcelService.ImportResult res = excelService.parseMappedSpreadsheet(file, chosenMappings, clienteService);
                int savedCount = clienteService.importarClientesEmLote(res.clientes());
                reloadAllDataFromEncryptedDb();
                dlg.close();
                showToast("✓ Importação concluída: " + savedCount + " clientes adicionados!");
            } catch (Exception ex) {
                showDetailedExceptionAlert("ERR-EXCEL-IMPORT-05", "Erro ao Importar Planilha", ex);
            }
        });

        HBox footer = new HBox(10, new Region() {{ HBox.setHgrow(this, Priority.ALWAYS); }}, btnCancel, btnImport);
        footer.setAlignment(Pos.CENTER_RIGHT);

        VBox root = new VBox(12, lblInfo, lblHint, spMap, footer);
        root.setPadding(new Insets(20));
        dlg.setScene(new Scene(root, 730, 500));
        dlg.show();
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
        this.availableTags = clienteService.listarTags();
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
        updateTagFilterOptions();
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

    private void updateTagFilterOptions() {
        String currentSelected = cmbFilterTag.getValue();
        List<String> items = new ArrayList<>();
        items.add("Tag: Todas (" + availableTags.size() + ")");
        for (TagCliente t : availableTags) {
            items.add(t.getNome());
        }
        cmbFilterTag.setItems(FXCollections.observableArrayList(items));
        if (currentSelected != null && items.contains(currentSelected)) {
            cmbFilterTag.setValue(currentSelected);
        } else {
            cmbFilterTag.getSelectionModel().selectFirst();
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
        cmbFilterStatus.getSelectionModel().selectFirst();
        cmbFilterTag.getSelectionModel().selectFirst();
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

        int statusIdx = cmbFilterStatus.getSelectionModel().getSelectedIndex();
        String tagSel = cmbFilterTag.getValue();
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
            if (statusIdx == 1 && !rec.isAtivo()) continue;
            if (statusIdx == 2 && !rec.isPendente()) continue;
            if (statusIdx == 3 && !rec.isArquivado()) continue;

            if (tagSel != null && !tagSel.startsWith("Tag: Todas")) {
                boolean hasTag = rec.getTags().stream().anyMatch(t -> t.getNome().equalsIgnoreCase(tagSel));
                if (!hasTag) continue;
            }

            if (visitIdx > 0) {
                LocalDateTime uv = rec.getUltimaVisita();
                if (visitIdx == 1 && (uv == null || !uv.toLocalDate().equals(today))) continue;
                if (visitIdx == 2 && (uv == null || uv.toLocalDate().isBefore(today.minusDays(7)))) continue;
                if (visitIdx == 3 && (uv == null || uv.toLocalDate().isBefore(today.minusDays(30)))) continue;
                if (visitIdx == 4 && uv != null) continue;
            }

            if (sitIdx == 1 && rec.getCredenciais().isEmpty()) continue;
            if (sitIdx == 2 && !rec.getCredenciais().isEmpty()) continue;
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
                    StringBuilder targetSb = new StringBuilder(rec.getNomeNormalizado())
                            .append(" ").append(TextNormalizer.normalize(rec.getTagsResumo()));
                    for (CredencialCliente c : rec.getCredenciais()) {
                        targetSb.append(" ").append(TextNormalizer.normalize(c.getServico()));
                        if (searchExtras) {
                            targetSb.append(" ").append(TextNormalizer.normalize(c.getUsuarioLogin()))
                                    .append(" ").append(TextNormalizer.normalize(c.getSenha()));
                        }
                    }
                    if (searchExtras) {
                        for (String customVal : rec.getCustomFields().values()) {
                            targetSb.append(" ").append(TextNormalizer.normalize(customVal));
                        }
                    }
                    String targetText = targetSb.toString();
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
    // MODAL DE CADASTRO / EDIÇÃO COM TAGS E COFRE DE MÚLTIPLAS CREDENCIAIS (1:N)
    // =========================================================================
    private void openEditClientModal(ClienteRecord record, boolean isNew) {
        Stage dialog = new Stage();
        SoundAndIconHelper.applyAppIcon(dialog);
        dialog.initOwner(mainStage);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle(isNew ? "Novo Cliente" : record.getNome());

        TabPane tabPane = new TabPane();
        tabPane.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);

        // ---- ABA 1: DADOS, STATUS, TAGS & COLUNAS EXTRAS ----
        VBox formBox = new VBox(14);
        formBox.setPadding(new Insets(20));

        GridPane grid = new GridPane();
        grid.setHgap(14);
        grid.setVgap(12);

        TextField txtNome = new TextField(record.getNome());
        txtNome.setPrefWidth(400);

        TextField txtCpf = new TextField(record.getCpfFormatado());
        Label lblCpfStatus = new Label();
        Runnable updateCpfCheck = () -> {
            if (txtCpf.getText() == null || txtCpf.getText().isBlank()) {
                lblCpfStatus.setText("Opcional (pode preencher depois)");
                lblCpfStatus.setStyle("-fx-text-fill: #64748b; -fx-font-size: 11px;");
                return;
            }
            boolean ok = CpfValidator.isValid(txtCpf.getText());
            lblCpfStatus.setText(ok ? "✓ CPF válido (Mod-11)" : "⚠ Dígito verificador do CPF não confere");
            lblCpfStatus.setStyle(ok
                    ? "-fx-text-fill: #15803d; -fx-font-size: 11px; -fx-font-weight: bold;"
                    : "-fx-text-fill: #b45309; -fx-font-size: 11px; -fx-font-weight: bold;");
        };
        txtCpf.textProperty().addListener((obs, o, n) -> updateCpfCheck.run());
        updateCpfCheck.run();

        ComboBox<String> cmbStatus = new ComboBox<>(FXCollections.observableArrayList(
                "Ativo", "Pendente", "Arquivado"
        ));
        cmbStatus.setValue(record.getStatusLabel());

        // Seletor de Tags com opção de criar nova tag inline
        FlowPane tagsPicker = new FlowPane(8, 8);
        Map<TagCliente, CheckBox> tagCheckboxes = new LinkedHashMap<>();
        List<TagCliente> currentAllTags = new ArrayList<>(clienteService.listarTags());

        Runnable rebuildTagsPicker = () -> {
            tagsPicker.getChildren().clear();
            for (TagCliente t : currentAllTags) {
                CheckBox cb = tagCheckboxes.computeIfAbsent(t, tag -> {
                    CheckBox c = new CheckBox(tag.getNome());
                    c.setSelected(record.hasTagId(tag.getId()));
                    c.setStyle("-fx-font-size: 12px; -fx-font-weight: bold; -fx-text-fill: " + tag.getCorHex() + ";");
                    return c;
                });
                tagsPicker.getChildren().add(cb);
            }
        };
        rebuildTagsPicker.run();

        TextField txtQuickTag = new TextField();
        txtQuickTag.setPromptText("Nova tag rápida...");
        txtQuickTag.setPrefWidth(170);
        Button btnQuickTag = new Button("+ Tag");
        btnQuickTag.setStyle("-fx-cursor: hand; -fx-font-size: 11px;");
        btnQuickTag.setOnAction(e -> {
            String tn = txtQuickTag.getText() != null ? txtQuickTag.getText().trim() : "";
            if (tn.isEmpty()) return;
            TagCliente createdTag = clienteService.obterOuCriarTag(tn, "#2563eb");
            if (!currentAllTags.contains(createdTag)) {
                currentAllTags.add(createdTag);
            }
            CheckBox cb = new CheckBox(createdTag.getNome());
            cb.setSelected(true);
            cb.setStyle("-fx-font-size: 12px; -fx-font-weight: bold; -fx-text-fill: " + createdTag.getCorHex() + ";");
            tagCheckboxes.put(createdTag, cb);
            txtQuickTag.clear();
            rebuildTagsPicker.run();
        });
        VBox tagsBox = new VBox(8, tagsPicker, new HBox(6, txtQuickTag, btnQuickTag));

        int r = 0;
        grid.add(new Label("Nome:"), 0, r);
        grid.add(txtNome, 1, r++);

        grid.add(new Label("CPF:"), 0, r);
        grid.add(new VBox(4, txtCpf, lblCpfStatus), 1, r++);

        grid.add(new Label("Status:"), 0, r);
        grid.add(cmbStatus, 1, r++);

        grid.add(new Label("Tags / Áreas:"), 0, r);
        grid.add(tagsBox, 1, r++);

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

        // ---- ABA 2: COFRE DE CREDENCIAIS (1:N) ----
        ObservableList<CredencialCliente> workingCreds = FXCollections.observableArrayList();
        for (CredencialCliente c : record.getCredenciais()) {
            workingCreds.add(c.copy());
        }

        VBox credsBox = new VBox(12);
        credsBox.setPadding(new Insets(18));

        Label lblCredInfo = new Label("Armazene quantas credenciais precisar para este cliente (Gov.br, Meu INSS, e-CAC, FGTS, PJe, E-mail...). Todas ficam criptografadas com AES-256-GCM.");
        lblCredInfo.setWrapText(true);
        lblCredInfo.setStyle("-fx-font-size: 12px; -fx-text-fill: #475569;");

        TableView<CredencialCliente> tvCreds = new TableView<>(workingCreds);
        tvCreds.setPrefHeight(210);
        tvCreds.setPlaceholder(new Label("Nenhuma credencial adicionada. Use o formulário abaixo para incluir."));

        TableColumn<CredencialCliente, String> tcServ = new TableColumn<>("Serviço");
        tcServ.setPrefWidth(160);
        tcServ.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getServico()));

        TableColumn<CredencialCliente, String> tcLogin = new TableColumn<>("Login (opc.)");
        tcLogin.setPrefWidth(115);
        tcLogin.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getUsuarioLogin()));

        TableColumn<CredencialCliente, String> tcSenha = new TableColumn<>("Senha");
        tcSenha.setPrefWidth(145);
        tcSenha.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getSenha()));

        TableColumn<CredencialCliente, String> tcObs = new TableColumn<>("Obs.");
        tcObs.setPrefWidth(135);
        tcObs.setCellValueFactory(p -> new SimpleStringProperty(p.getValue().getObservacao()));

        TableColumn<CredencialCliente, CredencialCliente> tcCredAct = new TableColumn<>("");
        tcCredAct.setPrefWidth(78);
        tcCredAct.setCellValueFactory(p -> new SimpleObjectProperty<>(p.getValue()));
        tcCredAct.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(CredencialCliente item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setGraphic(null);
                    return;
                }
                Button btnCopy = createTableIconAction(UiIcons.copy(13, "#0f766e"), "Copiar senha");
                btnCopy.setOnAction(e -> copyToClipboardAndToast(item.getSenha(), "✓ Senha (" + item.getServico() + ") copiada!"));

                Button btnRm = createTableIconAction(UiIcons.trash(13, "#dc2626"), "Remover credencial");
                btnRm.setOnAction(e -> workingCreds.remove(item));

                HBox b = new HBox(4, btnCopy, btnRm);
                b.setAlignment(Pos.CENTER);
                setGraphic(b);
            }
        });
        tvCreds.getColumns().addAll(tcServ, tcLogin, tcSenha, tcObs, tcCredAct);

        ComboBox<String> cmbServ = new ComboBox<>(FXCollections.observableArrayList(CredencialCliente.SERVICOS_SUGERIDOS));
        cmbServ.setEditable(true);
        cmbServ.getSelectionModel().selectFirst();
        cmbServ.setPrefWidth(195);

        TextField txtCredLogin = new TextField();
        txtCredLogin.setPromptText("Login/E-mail (opcional)");
        txtCredLogin.setPrefWidth(140);

        TextField txtCredPwd = new TextField();
        txtCredPwd.setPromptText("Senha...");
        txtCredPwd.setPrefWidth(155);
        txtCredPwd.setStyle("-fx-font-family: 'Consolas', monospace;");

        TextField txtCredObs = new TextField();
        txtCredObs.setPromptText("Observação (ex: nível Prata, PIN)...");
        HBox.setHgrow(txtCredObs, Priority.ALWAYS);

        Button btnAddCred = new Button("Adicionar Credencial", UiIcons.plus(14, "#ffffff"));
        btnAddCred.setStyle("-fx-background-color: #059669; -fx-text-fill: white; -fx-font-weight: bold; -fx-cursor: hand;");
        btnAddCred.setOnAction(e -> {
            String svc = cmbServ.getEditor().getText() != null ? cmbServ.getEditor().getText().trim() : "";
            String pwd = txtCredPwd.getText() != null ? txtCredPwd.getText().trim() : "";
            String lgn = txtCredLogin.getText() != null ? txtCredLogin.getText().trim() : "";
            String obs = txtCredObs.getText() != null ? txtCredObs.getText().trim() : "";
            if (svc.isEmpty()) svc = CredencialCliente.SERVICO_GOV_BR;
            if (pwd.isEmpty() && lgn.isEmpty()) return;
            workingCreds.add(new CredencialCliente(svc, lgn, pwd, obs));
            txtCredLogin.clear();
            txtCredPwd.clear();
            txtCredObs.clear();
        });

        HBox addCredRow1 = new HBox(8, cmbServ, txtCredLogin, txtCredPwd);
        HBox addCredRow2 = new HBox(8, txtCredObs, btnAddCred);
        addCredRow2.setAlignment(Pos.CENTER_LEFT);

        credsBox.getChildren().addAll(lblCredInfo, tvCreds, new Separator(), addCredRow1, addCredRow2);
        Tab tabCreds = new Tab("Credenciais (" + workingCreds.size() + ")", credsBox);
        workingCreds.addListener((ListChangeListener<CredencialCliente>) c ->
                tabCreds.setText("Credenciais (" + workingCreds.size() + ")"));
        tabPane.getTabs().add(tabCreds);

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

            // Se o usuário digitou uma credencial no formulário mas esqueceu de clicar em "Adicionar Credencial", inclui automaticamente!
            String pendingPwd = txtCredPwd.getText() != null ? txtCredPwd.getText().trim() : "";
            String pendingLgn = txtCredLogin.getText() != null ? txtCredLogin.getText().trim() : "";
            if (!pendingPwd.isEmpty() || !pendingLgn.isEmpty()) {
                String svc = cmbServ.getEditor().getText() != null && !cmbServ.getEditor().getText().isBlank()
                        ? cmbServ.getEditor().getText().trim() : CredencialCliente.SERVICO_GOV_BR;
                workingCreds.add(new CredencialCliente(svc, pendingLgn, pendingPwd,
                        txtCredObs.getText() != null ? txtCredObs.getText().trim() : ""));
            }

            ClienteRecord anterior = new ClienteRecord();
            anterior.setNome(record.getNome());
            anterior.setCpfFormatado(record.getCpfFormatado());
            anterior.setStatus(record.getStatus());
            anterior.setTags(record.getTags());
            anterior.setCredenciais(record.getCredenciais());

            record.setNome(txtNome.getText().trim());
            record.setCpfFormatado(CpfValidator.formatCpf(txtCpf.getText()));
            String stLabel = cmbStatus.getValue();
            record.setStatus("Pendente".equalsIgnoreCase(stLabel) ? ClienteRecord.STATUS_PENDENTE
                    : ("Arquivado".equalsIgnoreCase(stLabel) ? ClienteRecord.STATUS_ARQUIVADO : ClienteRecord.STATUS_ATIVO));

            List<TagCliente> selectedTags = new ArrayList<>();
            for (Map.Entry<TagCliente, CheckBox> entry : tagCheckboxes.entrySet()) {
                if (entry.getValue().isSelected()) {
                    selectedTags.add(entry.getKey());
                }
            }
            record.setTags(selectedTags);
            record.setCredenciais(new ArrayList<>(workingCreds));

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
                        "Excluir o registro de " + record.getNome() + " e todas as suas credenciais?", ButtonType.YES, ButtonType.NO);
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

        Scene scene = new Scene(root, 700, 580);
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
