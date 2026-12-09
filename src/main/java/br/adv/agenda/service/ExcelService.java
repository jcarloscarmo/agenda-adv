package br.adv.agenda.service;

import br.adv.agenda.model.ClienteRecord;
import br.adv.agenda.model.ColunaDinamica;
import br.adv.agenda.model.CredencialCliente;
import br.adv.agenda.model.TagCliente;
import br.adv.agenda.util.AppDiagnostics;
import br.adv.agenda.util.CpfValidator;
import br.adv.agenda.util.TextNormalizer;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Serviço Genérico de Importação (Excel .xlsx e CSV .csv com mapeamento de colunas)
 * e Exportação Completa para Excel (.xlsx) do AgendaAdv Open Source (v2.0).
 */
public class ExcelService {

    public enum ColumnTarget {
        IGNORAR("Ignorar coluna"),
        NOME("Nome do Cliente"),
        CPF("CPF"),
        SENHA_GOV("Credencial / Senha (Gov.br)"),
        USUARIO_LOGIN("Login / Usuário da Credencial"),
        SERVICO_CREDENCIAL("Nome do Serviço da Credencial"),
        TAGS("Tags / Categorias (separadas por vírgula)"),
        STATUS("Status (Ativo / Pendente / Arquivado)"),
        OBSERVACOES("Observações"),
        NOVA_COLUNA("Criar como Coluna Personalizada");

        private final String label;

        ColumnTarget(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public record SpreadsheetPreview(
            List<String> headers,
            List<List<String>> previewRows,
            int totalDataRows,
            String formatDescription
    ) {}

    public record ImportResult(
            List<ClienteRecord> clientes,
            int skippedRows,
            List<String> createdCustomColumns
    ) {}

    private static final String[] TAG_PALETTE = {
            "#2563eb", "#059669", "#7c3aed", "#dc2626", "#d97706", "#0891b2", "#db2777", "#4f46e5"
    };

    /**
     * Inspeciona uma planilha .xlsx ou .csv retornando cabeçalhos, prévia (até 5 linhas) e contagem total.
     */
    public SpreadsheetPreview inspectSpreadsheet(File file) throws Exception {
        List<List<String>> allRows = readAllRows(file);
        if (allRows.isEmpty()) {
            return new SpreadsheetPreview(Collections.emptyList(), Collections.emptyList(), 0,
                    isCsv(file) ? "CSV" : "Excel (.xlsx)");
        }
        List<String> headers = new ArrayList<>(allRows.get(0));
        int maxCols = headers.size();
        for (int i = 1; i < allRows.size(); i++) {
            maxCols = Math.max(maxCols, allRows.get(i).size());
        }
        while (headers.size() < maxCols) {
            headers.add("Coluna " + (headers.size() + 1));
        }
        for (int i = 0; i < headers.size(); i++) {
            if (headers.get(i) == null || headers.get(i).isBlank()) {
                headers.set(i, "Coluna " + (i + 1));
            }
        }

        List<List<String>> preview = new ArrayList<>();
        int dataRows = 0;
        for (int r = 1; r < allRows.size(); r++) {
            List<String> row = padRow(allRows.get(r), maxCols);
            if (isRowBlank(row)) continue;
            dataRows++;
            if (preview.size() < 5) {
                preview.add(row);
            }
        }
        return new SpreadsheetPreview(headers, preview, dataRows, isCsv(file) ? "CSV" : "Excel (.xlsx)");
    }

    /**
     * Sugere automaticamente o mapeamento de colunas com base no nome dos cabeçalhos.
     */
    public List<ColumnTarget> autoSuggestMappings(List<String> headers) {
        List<ColumnTarget> suggested = new ArrayList<>();
        boolean hasNome = false;
        boolean hasCpf = false;
        boolean hasSenha = false;
        boolean hasStatus = false;
        boolean hasTags = false;
        boolean hasObs = false;

        for (String h : headers) {
            String norm = TextNormalizer.normalize(h);
            if (!hasNome && (norm.contains("nome") || norm.contains("cliente") || norm.equals("name"))) {
                suggested.add(ColumnTarget.NOME);
                hasNome = true;
            } else if (!hasCpf && (norm.contains("cpf") || norm.equals("documento"))) {
                suggested.add(ColumnTarget.CPF);
                hasCpf = true;
            } else if (!hasSenha && (norm.contains("senha") || norm.contains("gov") || norm.contains("pass") || norm.contains("credencial"))) {
                suggested.add(ColumnTarget.SENHA_GOV);
                hasSenha = true;
            } else if (norm.contains("login") || norm.contains("usuario") || norm.contains("user")) {
                suggested.add(ColumnTarget.USUARIO_LOGIN);
            } else if (norm.contains("servico") || norm.contains("portal")) {
                suggested.add(ColumnTarget.SERVICO_CREDENCIAL);
            } else if (!hasTags && (norm.contains("tag") || norm.contains("area") || norm.contains("categoria") || norm.contains("etiqueta"))) {
                suggested.add(ColumnTarget.TAGS);
                hasTags = true;
            } else if (!hasStatus && (norm.contains("status") || norm.contains("situacao"))) {
                suggested.add(ColumnTarget.STATUS);
                hasStatus = true;
            } else if (!hasObs && (norm.contains("obs") || norm.contains("nota") || norm.contains("anotac"))) {
                suggested.add(ColumnTarget.OBSERVACOES);
                hasObs = true;
            } else {
                suggested.add(ColumnTarget.NOVA_COLUNA);
            }
        }
        return suggested;
    }

    /**
     * Converte todas as linhas da planilha (.xlsx ou .csv) em ClienteRecord de acordo com o mapeamento escolhido.
     */
    public ImportResult parseMappedSpreadsheet(File file,
                                               List<ColumnTarget> mappings,
                                               ClienteService clienteService) throws Exception {
        List<List<String>> allRows = readAllRows(file);
        if (allRows.size() <= 1) {
            return new ImportResult(Collections.emptyList(), 0, Collections.emptyList());
        }

        List<String> headers = allRows.get(0);
        int colCount = Math.max(headers.size(), mappings.size());

        Map<Integer, String> customColKeysByIndex = new HashMap<>();
        List<String> createdCustomCols = new ArrayList<>();

        for (int c = 0; c < mappings.size(); c++) {
            if (mappings.get(c) == ColumnTarget.NOVA_COLUNA) {
                String colTitle = (c < headers.size() && headers.get(c) != null && !headers.get(c).isBlank())
                        ? headers.get(c).trim()
                        : "Campo " + (c + 1);
                if (clienteService != null) {
                    ColunaDinamica dyn = clienteService.criarColunaDinamica(
                            colTitle, ColunaDinamica.TIPO_TEXTO, Collections.emptyList(), true, true, true);
                    customColKeysByIndex.put(c, dyn.getChaveJson());
                    createdCustomCols.add(dyn.getTituloExibicao());
                } else {
                    String fallbackKey = "col_" + TextNormalizer.normalize(colTitle).replaceAll("[^a-z0-9]+", "_");
                    customColKeysByIndex.put(c, fallbackKey);
                    createdCustomCols.add(colTitle);
                }
            }
        }

        List<ClienteRecord> result = new ArrayList<>();
        int skipped = 0;

        for (int r = 1; r < allRows.size(); r++) {
            List<String> row = padRow(allRows.get(r), colCount);
            if (isRowBlank(row)) {
                continue;
            }

            ClienteRecord rec = new ClienteRecord();
            rec.setStatus(ClienteRecord.STATUS_ATIVO);
            rec.setCriadoEm(LocalDateTime.now());

            String servicoCred = CredencialCliente.SERVICO_GOV_BR;
            String loginCred = "";
            String senhaCred = "";

            for (int c = 0; c < mappings.size(); c++) {
                ColumnTarget target = mappings.get(c);
                String val = c < row.size() ? row.get(c).trim() : "";
                if (val.isEmpty() || target == null || target == ColumnTarget.IGNORAR) {
                    continue;
                }

                switch (target) {
                    case NOME -> rec.setNome(val);
                    case CPF -> rec.setCpfFormatado(CpfValidator.formatCpf(val));
                    case SENHA_GOV -> senhaCred = val;
                    case USUARIO_LOGIN -> loginCred = val;
                    case SERVICO_CREDENCIAL -> servicoCred = val;
                    case STATUS -> rec.setStatus(parseStatus(val));
                    case OBSERVACOES -> rec.setCustomFieldValue(ClienteService.DEFAULT_OBSERVACOES_KEY, val);
                    case TAGS -> {
                        String[] parts = val.split("[,;|]");
                        for (String part : parts) {
                            String tn = part.trim();
                            if (!tn.isEmpty()) {
                                String color = TAG_PALETTE[Math.abs(tn.toLowerCase().hashCode()) % TAG_PALETTE.length];
                                rec.getTags().add(new TagCliente(tn, color));
                            }
                        }
                    }
                    case NOVA_COLUNA -> {
                        String key = customColKeysByIndex.get(c);
                        if (key != null) {
                            rec.setCustomFieldValue(key, val);
                        }
                    }
                    default -> {
                    }
                }
            }

            if (rec.getNome().isBlank() && rec.getCpfNumeros().isBlank()) {
                skipped++;
                continue;
            }
            if (rec.getNome().isBlank()) {
                rec.setNome("Cliente " + rec.getCpfFormatado());
            }

            if (!senhaCred.isBlank() || !loginCred.isBlank()) {
                rec.getCredenciais().add(new CredencialCliente(servicoCred, loginCred, senhaCred, ""));
            }

            result.add(rec);
        }

        return new ImportResult(result, skipped, createdCustomCols);
    }

    private String parseStatus(String raw) {
        String norm = TextNormalizer.normalize(raw);
        if (norm.contains("pend") || norm.contains("aguard") || norm.contains("laranja")) {
            return ClienteRecord.STATUS_PENDENTE;
        }
        if (norm.contains("arquiv") || norm.contains("inativ") || norm.contains("encerr")) {
            return ClienteRecord.STATUS_ARQUIVADO;
        }
        return ClienteRecord.STATUS_ATIVO;
    }

    private List<List<String>> readAllRows(File file) throws Exception {
        if (isCsv(file)) {
            return readCsvRows(file);
        }
        return readXlsxRows(file);
    }

    private boolean isCsv(File file) {
        return file.getName().toLowerCase().endsWith(".csv");
    }

    private List<List<String>> readXlsxRows(File file) throws Exception {
        List<List<String>> rows = new ArrayList<>();
        DataFormatter formatter = new DataFormatter();
        try (FileInputStream fis = new FileInputStream(file);
             Workbook wb = new XSSFWorkbook(fis)) {
            Sheet sheet = wb.getSheetAt(0);
            int firstRow = sheet.getFirstRowNum();
            int lastRow = sheet.getLastRowNum();
            for (int r = firstRow; r <= lastRow; r++) {
                Row row = sheet.getRow(r);
                if (row == null) continue;
                int lastCell = Math.max(0, row.getLastCellNum());
                List<String> values = new ArrayList<>(lastCell);
                for (int c = 0; c < lastCell; c++) {
                    Cell cell = row.getCell(c);
                    values.add(cell != null ? formatter.formatCellValue(cell).trim() : "");
                }
                rows.add(values);
            }
        }
        return rows;
    }

    private List<List<String>> readCsvRows(File file) throws Exception {
        List<String> lines = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (lines.isEmpty() && !line.isEmpty() && line.charAt(0) == '\uFEFF') {
                    line = line.substring(1);
                }
                if (!line.isBlank()) {
                    lines.add(line);
                }
            }
        }
        if (lines.isEmpty()) {
            return Collections.emptyList();
        }
        String headerLine = lines.get(0);
        char delimiter = countChar(headerLine, ';') >= countChar(headerLine, ',') ? ';' : ',';

        List<List<String>> rows = new ArrayList<>();
        for (String line : lines) {
            rows.add(splitCsvLine(line, delimiter));
        }
        return rows;
    }

    private int countChar(String s, char ch) {
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == ch) count++;
        }
        return count;
    }

    private List<String> splitCsvLine(String line, char delimiter) {
        List<String> result = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if (ch == delimiter && !inQuotes) {
                result.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        result.add(cur.toString().trim());
        return result;
    }

    private List<String> padRow(List<String> row, int minSize) {
        List<String> copy = new ArrayList<>(row);
        while (copy.size() < minSize) {
            copy.add("");
        }
        return copy;
    }

    private boolean isRowBlank(List<String> row) {
        for (String s : row) {
            if (s != null && !s.isBlank()) return false;
        }
        return true;
    }

    /**
     * Exporta a lista de clientes (completa ou filtrada) para uma planilha Excel (.xlsx) estilizada.
     */
    public void exportToExcel(List<ClienteRecord> records, List<ColunaDinamica> customColumns, File targetFile) throws Exception {
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Clientes AgendaAdv");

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

            Font boldFont = wb.createFont();
            boldFont.setBold(true);

            CellStyle ativoStyle = wb.createCellStyle();
            ativoStyle.setFillForegroundColor(IndexedColors.LIGHT_GREEN.getIndex());
            ativoStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            ativoStyle.setAlignment(HorizontalAlignment.CENTER);
            ativoStyle.setFont(boldFont);

            CellStyle pendenteStyle = wb.createCellStyle();
            pendenteStyle.setFillForegroundColor(IndexedColors.LIGHT_ORANGE.getIndex());
            pendenteStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            pendenteStyle.setAlignment(HorizontalAlignment.CENTER);
            pendenteStyle.setFont(boldFont);

            CellStyle arquivadoStyle = wb.createCellStyle();
            arquivadoStyle.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            arquivadoStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            arquivadoStyle.setAlignment(HorizontalAlignment.CENTER);
            arquivadoStyle.setFont(boldFont);

            CellStyle defaultStyle = wb.createCellStyle();
            defaultStyle.setVerticalAlignment(VerticalAlignment.CENTER);

            CellStyle centerStyle = wb.createCellStyle();
            centerStyle.setAlignment(HorizontalAlignment.CENTER);
            centerStyle.setVerticalAlignment(VerticalAlignment.CENTER);

            List<String> headers = new ArrayList<>();
            headers.add("Nome");
            headers.add("CPF");
            headers.add("Status");
            headers.add("Tags");
            headers.add("Credenciais");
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

                Cell cStatus = row.createCell(2);
                cStatus.setCellValue(rec.getStatusLabel());
                cStatus.setCellStyle(rec.isAtivo() ? ativoStyle : (rec.isPendente() ? pendenteStyle : arquivadoStyle));

                Cell cTags = row.createCell(3);
                cTags.setCellValue(rec.getTagsResumo());
                cTags.setCellStyle(defaultStyle);

                String credsText = rec.getCredenciais().stream()
                        .map(cr -> cr.getServico()
                                + (cr.getUsuarioLogin().isBlank() ? "" : " [" + cr.getUsuarioLogin() + "]")
                                + ": " + cr.getSenha())
                        .collect(Collectors.joining(" | "));
                Cell cCreds = row.createCell(4);
                cCreds.setCellValue(credsText);
                cCreds.setCellStyle(defaultStyle);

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

            int[] baseWidths = {34, 18, 16, 26, 44, 22, 22};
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
