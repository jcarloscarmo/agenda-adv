package br.adv.agenda.service;

import br.adv.agenda.model.ClienteRecord;
import br.adv.agenda.model.ColunaDinamica;
import br.adv.agenda.model.CredencialCliente;
import br.adv.agenda.security.JwtJweTokenService;
import br.adv.agenda.util.AppDiagnostics;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.print.PageLayout;
import javafx.print.PageOrientation;
import javafx.print.Paper;
import javafx.print.Printer;
import javafx.print.PrinterJob;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.transform.Scale;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Serviço de Pré-visualização e Impressão da Ficha de Registro do Cliente (AgendaAdv v2.0).
 * Protegido pelo Interceptor de Token JWE (SCOPE_PRINT_FICHA).
 */
public class PrintFichaService {

    private static final DateTimeFormatter NOW_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm");

    private final JwtJweTokenService tokenService;
    private final ClienteService clienteService;

    public PrintFichaService(JwtJweTokenService tokenService, ClienteService clienteService) {
        this.tokenService = tokenService;
        this.clienteService = clienteService;
    }

    public void abrirDialogoImpressao(Window owner,
                                      ClienteRecord cliente,
                                      List<ColunaDinamica> colunasDinamicas,
                                      String nomeEscritorio,
                                      Runnable onVisitUpdated) {
        tokenService.validateRequestToken(JwtJweTokenService.SCOPE_PRINT);

        Stage dialog = new Stage();
        br.adv.agenda.util.SoundAndIconHelper.applyAppIcon(dialog);
        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("Imprimir Ficha do Cliente — " + cliente.getNome());

        CheckBox chkIncluirCredenciais = new CheckBox("Incluir Credenciais / Senhas na Ficha Impressa");
        chkIncluirCredenciais.setSelected(true);
        chkIncluirCredenciais.setStyle("-fx-font-weight: bold; -fx-text-fill: #1e293b;");

        CheckBox chkIncluirMetadados = new CheckBox("Incluir Status, Tags e Última Visita");
        chkIncluirMetadados.setSelected(true);

        StackPane previewContainer = new StackPane();
        previewContainer.setPadding(new Insets(20));
        previewContainer.setStyle("-fx-background-color: #cbd5e1;");

        final VBox[] currentPrintableCard = new VBox[1];
        Runnable rebuildCard = () -> {
            currentPrintableCard[0] = buildPrintableCard(
                    cliente,
                    colunasDinamicas,
                    nomeEscritorio,
                    chkIncluirCredenciais.isSelected(),
                    chkIncluirMetadados.isSelected()
            );
            previewContainer.getChildren().setAll(currentPrintableCard[0]);
        };

        chkIncluirCredenciais.selectedProperty().addListener((obs, o, n) -> rebuildCard.run());
        chkIncluirMetadados.selectedProperty().addListener((obs, o, n) -> rebuildCard.run());
        rebuildCard.run();

        ScrollPane scrollPreview = new ScrollPane(previewContainer);
        scrollPreview.setFitToWidth(true);
        scrollPreview.setStyle("-fx-background-color: #cbd5e1;");

        HBox optionsBar = new HBox(20, chkIncluirCredenciais, chkIncluirMetadados);
        optionsBar.setAlignment(Pos.CENTER_LEFT);
        optionsBar.setPadding(new Insets(12, 18, 12, 18));
        optionsBar.setStyle("-fx-background-color: #f8fafc; -fx-border-color: #e2e8f0; -fx-border-width: 0 0 1 0;");

        Button btnCancelar = new Button("Fechar");
        btnCancelar.setOnAction(e -> dialog.close());

        Button btnImprimir = new Button("Imprimir / Salvar PDF");
        btnImprimir.setStyle("-fx-background-color: #2563eb; -fx-text-fill: white; -fx-font-weight: bold; -fx-padding: 8 18 8 18; -fx-cursor: hand;");
        btnImprimir.setOnAction(e -> {
            tokenService.validateRequestToken(JwtJweTokenService.SCOPE_PRINT);
            executarImpressaoHardware(dialog, currentPrintableCard[0], cliente, onVisitUpdated);
        });

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox footerBar = new HBox(12, new Label("Dica: Você pode selecionar uma impressora física ou 'Microsoft Print to PDF'."), spacer, btnCancelar, btnImprimir);
        footerBar.setAlignment(Pos.CENTER_LEFT);
        footerBar.setPadding(new Insets(12, 18, 12, 18));
        footerBar.setStyle("-fx-background-color: #ffffff; -fx-border-color: #e2e8f0; -fx-border-width: 1 0 0 0;");

        BorderPane root = new BorderPane();
        root.setTop(optionsBar);
        root.setCenter(scrollPreview);
        root.setBottom(footerBar);

        Scene scene = new Scene(root, 700, 600);
        dialog.setScene(scene);
        dialog.show();
    }

    private VBox buildPrintableCard(ClienteRecord cliente,
                                    List<ColunaDinamica> colunasDinamicas,
                                    String nomeEscritorio,
                                    boolean incluirCredenciais,
                                    boolean incluirMetadados) {
        VBox card = new VBox(14);
        card.setPrefWidth(520);
        card.setMaxWidth(520);
        card.setPadding(new Insets(28));
        card.setStyle("-fx-background-color: white; -fx-border-color: #1e293b; -fx-border-width: 1.5; -fx-border-radius: 6; -fx-background-radius: 6;");

        String tituloEsc = (nomeEscritorio == null || nomeEscritorio.isBlank())
                ? "FICHA DO CLIENTE — AGENDAADV"
                : nomeEscritorio.toUpperCase();

        Label lblEscritorio = new Label(tituloEsc);
        lblEscritorio.setStyle("-fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");

        Label lblSub = new Label("Ficha de Cadastro e Credenciais • Emitida em " + LocalDateTime.now().format(NOW_FMT));
        lblSub.setStyle("-fx-font-size: 11px; -fx-text-fill: #475569;");

        VBox headerBox = new VBox(4, lblEscritorio, lblSub);

        GridPane grid = new GridPane();
        grid.setHgap(16);
        grid.setVgap(12);
        grid.setPadding(new Insets(10, 0, 10, 0));

        int row = 0;
        addFieldRow(grid, row++, "NOME DO CLIENTE:", cliente.getNome(), false);
        addFieldRow(grid, row++, "CPF:", cliente.getCpfFormatado().isBlank() ? "(Não informado)" : cliente.getCpfFormatado(), true);

        if (incluirCredenciais) {
            if (cliente.getCredenciais().isEmpty()) {
                addFieldRow(grid, row++, "CREDENCIAIS:", "(Nenhuma credencial cadastrada)", false);
            } else {
                for (CredencialCliente cred : cliente.getCredenciais()) {
                    StringBuilder credLine = new StringBuilder();
                    if (!cred.getUsuarioLogin().isBlank()) {
                        credLine.append("Login: ").append(cred.getUsuarioLogin()).append(" | ");
                    }
                    credLine.append("Senha: ").append(cred.getSenha().isBlank() ? "(vazia)" : cred.getSenha());
                    if (!cred.getObservacao().isBlank()) {
                        credLine.append("\nObs.: ").append(cred.getObservacao());
                    }
                    addFieldRow(grid, row++, cred.getServico().toUpperCase() + ":", credLine.toString(), true);
                }
            }
        }

        if (incluirMetadados) {
            addFieldRow(grid, row++, "STATUS:", cliente.getStatusLabel(), false);
            if (!cliente.getTags().isEmpty()) {
                addFieldRow(grid, row++, "TAGS / ÁREAS:", cliente.getTagsResumo(), false);
            }
            addFieldRow(grid, row++, "ÚLTIMA VISITA:", cliente.getUltimaVisitaFormatada(), false);
        }

        if (colunasDinamicas != null) {
            for (ColunaDinamica col : colunasDinamicas) {
                if (!col.isImprimivel()) continue;
                String val = cliente.getCustomFieldValue(col.getChaveJson());
                if (val != null && !val.isBlank()) {
                    addFieldRow(grid, row++, col.getTituloExibicao().toUpperCase() + ":", val, false);
                }
            }
        }

        Label lblRodape = new Label("Documento confidencial de uso exclusivo do cliente e do escritório. Mantenha suas credenciais em local seguro.");
        lblRodape.setWrapText(true);
        lblRodape.setStyle("-fx-font-size: 10px; -fx-text-fill: #64748b;");

        card.getChildren().addAll(headerBox, new Separator(), grid, new Separator(), lblRodape);
        return card;
    }

    private void addFieldRow(GridPane grid, int row, String labelText, String valueText, boolean monospaceHighlight) {
        Label lbl = new Label(labelText);
        lbl.setMinWidth(165);
        lbl.setStyle("-fx-font-size: 12px; -fx-font-weight: bold; -fx-text-fill: #334155;");

        Label val = new Label(valueText);
        val.setWrapText(true);
        if (monospaceHighlight) {
            val.setStyle("-fx-font-family: 'Consolas', 'Courier New', monospace; -fx-font-size: 13px; -fx-font-weight: bold; "
                    + "-fx-text-fill: #0f172a; -fx-background-color: #f1f5f9; -fx-padding: 5 10 5 10; "
                    + "-fx-border-color: #cbd5e1; -fx-border-radius: 4; -fx-background-radius: 4;");
        } else {
            val.setStyle("-fx-font-size: 13px; -fx-font-weight: bold; -fx-text-fill: #0f172a;");
        }

        grid.add(lbl, 0, row);
        grid.add(val, 1, row);
    }

    private void executarImpressaoHardware(Stage dialog, Node printableNode, ClienteRecord cliente, Runnable onVisitUpdated) {
        Printer defaultPrinter = Printer.getDefaultPrinter();
        if (defaultPrinter == null) {
            Alert alert = new Alert(Alert.AlertType.WARNING);
            alert.initOwner(dialog);
            alert.setTitle("Nenhuma Impressora Encontrada");
            alert.setHeaderText("Não há impressora configurada no Windows.");
            alert.setContentText("Instale ou ative a impressora (ou 'Microsoft Print to PDF') nas configurações do Windows.");
            alert.showAndWait();
            return;
        }

        PrinterJob job = PrinterJob.createPrinterJob();
        if (job != null && job.showPrintDialog(dialog)) {
            PageLayout pageLayout = job.getPrinter().createPageLayout(
                    Paper.A4, PageOrientation.PORTRAIT, Printer.MarginType.DEFAULT);

            double scaleX = pageLayout.getPrintableWidth() / Math.max(1.0, printableNode.getBoundsInParent().getWidth());
            double scaleY = pageLayout.getPrintableHeight() / Math.max(1.0, printableNode.getBoundsInParent().getHeight());
            double scale = Math.min(1.0, Math.min(scaleX, scaleY));

            Scale scaleTransform = new Scale(scale, scale);
            printableNode.getTransforms().add(scaleTransform);
            try {
                boolean success = job.printPage(pageLayout, printableNode);
                if (success) {
                    job.endJob();
                    clienteService.registrarVisita(cliente, "IMPRESSAO_FICHA");
                    if (onVisitUpdated != null) {
                        onVisitUpdated.run();
                    }
                    dialog.close();
                } else {
                    throw AppDiagnostics.illegalState("ERR-PRINT-JOB-01",
                            "O spooler/driver de impressão do Windows recusou a página da ficha de '"
                                    + cliente.getNome() + "'", null);
                }
            } catch (Exception e) {
                AppDiagnostics.logError("ERR-PRINT-HW-02",
                        "Falha ao imprimir ficha do cliente '" + cliente.getNome() + "'", e);
                throw (e instanceof RuntimeException re) ? re
                        : AppDiagnostics.illegalState("ERR-PRINT-HW-02",
                                "Falha ao imprimir ficha do cliente '" + cliente.getNome() + "'", e);
            } finally {
                printableNode.getTransforms().remove(scaleTransform);
            }
        }
    }
}
