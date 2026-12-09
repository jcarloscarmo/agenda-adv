package br.adv.agenda.service;

import br.adv.agenda.model.ClienteRecord;
import br.adv.agenda.model.ColunaDinamica;
import br.adv.agenda.util.AppDiagnostics;
import br.adv.agenda.util.CpfValidator;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Serviço responsável pela Importação da Planilha Inicial (clientes_agenda.xlsx)
 * e pela Exportação Completa para Excel (.xlsx) incluindo Status Carimbo,
 * Última Visita e todas as Colunas Dinâmicas criadas pelo escritório.
 */
public class ExcelService {

    /**
     * Lê os registros a partir do arquivo clientes_agenda.xlsx (local ou embarcado no JAR).
     */
    public List<ClienteRecord> loadSeedRecords() {
        File localFile = new File("clientes_agenda.xlsx");
        if (localFile.exists() && localFile.isFile()) {
            try (InputStream is = new FileInputStream(localFile)) {
                return parseExcelStream(is);
            } catch (Exception e) {
                AppDiagnostics.logWarning("ERR-EXCEL-LOCALSEED-01",
                        "Falha ao ler clientes_agenda.xlsx local, tentando seed embarcado no JAR", e);
            }
        }
        try (InputStream is = getClass().getResourceAsStream("/seed/clientes_agenda.xlsx")) {
            if (is == null) {
                return new ArrayList<>();
            }
            return parseExcelStream(is);
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-EXCEL-JARSEED-02",
                    "Erro ao carregar dados iniciais do Excel (/seed/clientes_agenda.xlsx)", e);
        }
    }

    public List<ClienteRecord> parseExcelFile(File excelFile) throws Exception {
        try (InputStream is = new FileInputStream(excelFile)) {
            return parseExcelStream(is);
        }
    }

    private List<ClienteRecord> parseExcelStream(InputStream is) throws Exception {
        List<ClienteRecord> result = new ArrayList<>();
        Map<String, Integer> pageCounters = new LinkedHashMap<>();
        DataFormatter formatter = new DataFormatter();

        try (Workbook wb = new XSSFWorkbook(is)) {
            Sheet sheet = wb.getSheetAt(0);
            int firstRow = sheet.getFirstRowNum() + 1; // pula cabeçalho
            int lastRow = sheet.getLastRowNum();

            for (int r = firstRow; r <= lastRow; r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                String nome = formatter.formatCellValue(row.getCell(0)).trim();
                String cpf = formatter.formatCellValue(row.getCell(1)).trim();
                String senha = formatter.formatCellValue(row.getCell(2)).trim();
                String pagina = formatter.formatCellValue(row.getCell(3)).trim();

                if (nome.isEmpty() && cpf.isEmpty()) {
                    continue;
                }
                if (pagina.isEmpty()) {
                    pagina = "sem-pag";
                }

                int ordem = pageCounters.getOrDefault(pagina, 0) + 1;
                pageCounters.put(pagina, ordem);

                ClienteRecord rec = new ClienteRecord();
                rec.setNome(nome);
                rec.setCpfFormatado(CpfValidator.formatCpf(cpf));
                rec.setSenhaGov(senha);
                rec.setPaginaAgenda(pagina);
                rec.setOrdemPagina(ordem);
                rec.setStatusCarimbo(ClienteRecord.STATUS_LARANJA);
                rec.setNomeOriginal(rec.getNome());
                rec.setCpfOriginal(rec.getCpfFormatado());
                rec.setSenhaGovOriginal(rec.getSenhaGov());
                rec.setCriadoEm(LocalDateTime.now());
                result.add(rec);
            }
        }
        return result;
    }

    /**
     * Exporta a lista de clientes (completa ou filtrada) para uma planilha Excel (.xlsx) estilizada.
     */
    public void exportToExcel(List<ClienteRecord> records, List<ColunaDinamica> customColumns, File targetFile) throws Exception {
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Clientes Agenda");

            // Estilos
            CellStyle headerStyle = wb.createCellStyle();
            headerStyle.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            headerStyle.setAlignment(HorizontalAlignment.CENTER);
            headerStyle.setVerticalAlignment(VerticalAlignment.CENTER);
            Font headerFont = wb.createFont();
            headerFont.setFontName("Calibri");
            headerFont.setFontHeightInPoints((short) 11);
            headerFont.setBold(true);
            headerFont.setColor(IndexedColors.WHITE.getIndex());
            headerStyle.setFont(headerFont);

            CellStyle orangeStampStyle = wb.createCellStyle();
            orangeStampStyle.setFillForegroundColor(IndexedColors.LIGHT_ORANGE.getIndex());
            orangeStampStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            orangeStampStyle.setAlignment(HorizontalAlignment.CENTER);
            Font boldFont = wb.createFont();
            boldFont.setBold(true);
            orangeStampStyle.setFont(boldFont);

            CellStyle blueStampStyle = wb.createCellStyle();
            blueStampStyle.setFillForegroundColor(IndexedColors.PALE_BLUE.getIndex());
            blueStampStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            blueStampStyle.setAlignment(HorizontalAlignment.CENTER);
            blueStampStyle.setFont(boldFont);

            CellStyle defaultStyle = wb.createCellStyle();
            defaultStyle.setVerticalAlignment(VerticalAlignment.CENTER);

            CellStyle centerStyle = wb.createCellStyle();
            centerStyle.setAlignment(HorizontalAlignment.CENTER);
            centerStyle.setVerticalAlignment(VerticalAlignment.CENTER);

            // Monta cabeçalho: 4 colunas originais + Status Carimbo + Última Visita + Editado Em + Colunas Dinâmicas
            List<String> headers = new ArrayList<>();
            headers.add("Nome");
            headers.add("CPF");
            headers.add("Senha Gov");
            headers.add("Página da Agenda");
            headers.add("Carimbo (Status)");
            headers.add("Última Visita");
            headers.add("Última Edição");

            List<ColunaDinamica> activeCols = new ArrayList<>();
            if (customColumns != null) {
                for (ColunaDinamica col : customColumns) {
                    activeCols.add(col);
                    headers.add(col.getTituloExibicao());
                }
            }

            Row headerRow = sheet.createRow(0);
            headerRow.setHeightInPoints(24);
            for (int c = 0; c < headers.size(); c++) {
                Cell cell = headerRow.createCell(c);
                cell.setCellValue(headers.get(c));
                cell.setCellStyle(headerStyle);
            }

            int rowIdx = 1;
            for (ClienteRecord rec : records) {
                Row row = sheet.createRow(rowIdx++);

                Cell cNome = row.createCell(0);
                cNome.setCellValue(rec.getNome());
                cNome.setCellStyle(defaultStyle);

                Cell cCpf = row.createCell(1);
                cCpf.setCellValue(rec.getCpfFormatado());
                cCpf.setCellStyle(centerStyle);

                Cell cSenha = row.createCell(2);
                cSenha.setCellValue(rec.getSenhaGov());
                cSenha.setCellStyle(defaultStyle);

                Cell cPag = row.createCell(3);
                cPag.setCellValue(rec.getPaginaAgenda());
                cPag.setCellStyle(centerStyle);

                Cell cCarimbo = row.createCell(4);
                boolean isAzul = rec.isEditadoAzul();
                cCarimbo.setCellValue(isAzul ? "AZUL (Editado/Revisado)" : "LARANJA (Nunca Editado)");
                cCarimbo.setCellStyle(isAzul ? blueStampStyle : orangeStampStyle);

                Cell cVisita = row.createCell(5);
                cVisita.setCellValue(rec.getUltimaVisitaFormatada());
                cVisita.setCellStyle(centerStyle);

                Cell cEditado = row.createCell(6);
                cEditado.setCellValue(rec.getEditadoEmFormatado());
                cEditado.setCellStyle(centerStyle);

                int colOffset = 7;
                for (ColunaDinamica dynCol : activeCols) {
                    Cell cDyn = row.createCell(colOffset++);
                    cDyn.setCellValue(rec.getCustomFieldValue(dynCol.getChaveJson()));
                    cDyn.setCellStyle(defaultStyle);
                }
            }

            sheet.createFreezePane(0, 1);
            sheet.setAutoFilter(new CellRangeAddress(0, Math.max(1, records.size()), 0, headers.size() - 1));

            int[] baseWidths = {36, 18, 38, 18, 26, 22, 22};
            for (int i = 0; i < headers.size(); i++) {
                int w = i < baseWidths.length ? baseWidths[i] : 24;
                sheet.setColumnWidth(i, w * 256);
            }

            try (FileOutputStream fos = new FileOutputStream(targetFile)) {
                wb.write(fos);
            }
        } catch (Exception e) {
            throw AppDiagnostics.illegalState("ERR-EXCEL-EXPORT-03",
                    "Falha ao exportar planilha Excel para '" + targetFile
                            + "' (verifique se o arquivo já está aberto em outro programa)", e);
        }
    }
}
