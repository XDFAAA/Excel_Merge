package local.excelmerge;

import org.apache.poi.common.usermodel.HyperlinkType;
import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

final class WorkbookWriter {
    private static final SpreadsheetVersion LIMITS = SpreadsheetVersion.EXCEL2007;
    private static final int WIDTH_SAMPLE_ROWS = 500;
    private static final int MIN_COL_WIDTH = 10;
    private static final int MAX_COL_WIDTH = 58;
    private static final int PROGRESS_STEP = 500;
    private static final int STYLED_ROW_LIMIT = 50_000;
    private static final long LARGE_INT_FORMAT_THRESHOLD = 10_000_000_000L; // 11+ digits: prevent scientific notation
    private static final DateTimeFormatter EXPORT_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    static final LocalDate MIN_EXCEL_DATE = LocalDate.of(1900, 1, 1);

    private WorkbookWriter() {}

    record ExcelNumber(double value, boolean integer, long integerValue) {
        ExcelNumber(double value) {
            this(value, false, 0L);
        }
    }

    record OverflowNumber(String text) {}

    record ExcelDate(LocalDate value) {}

    record ExcelDateTime(LocalDateTime value, boolean hasMillis) {}

    record Sheet(String name, List<String> headers, List<Object[]> rows, String query,
                 String sourceLabel, String resultTitle) {
        Sheet(String name, List<String> headers, List<Object[]> rows, String query) {
            this(name, headers, rows, query, "", name);
        }
    }

    @FunctionalInterface
    interface Progress {
        void checkCanceled();

        default void update(double fraction, String message) {}
    }

    @FunctionalInterface
    interface SheetSupplier {
        Sheet get(int index) throws IOException;
    }

    private record QueryEntry(String sheetName, String sourceLabel, String resultTitle, int rowCount, String query) {}

    static void write(Path destination, List<Sheet> sheets, boolean includeQuery, boolean replace,
                      Progress progress) throws IOException {
        long totalRows = 0;
        for (Sheet sheet : sheets) {
            totalRows += Math.max(1, sheet.rows().size());
        }
        writeStreaming(destination, sheets.size(), totalRows, includeQuery, replace, sheets::get, progress);
    }

    static void writeStreaming(Path destination, int sheetCount, long estimatedTotalRows, boolean includeQuery,
                               boolean replace, SheetSupplier supplier, Progress progress) throws IOException {
        Path temporary = Files.createTempFile(destination.getParent(), ".excel-merge-", ".part");
        long totalRows = Math.max(1L, estimatedTotalRows);
        long processedRows = 0;
        try {
            try (var workbook = new SXSSFWorkbook(100)) {
                workbook.setCompressTempFiles(true);
                var styles = new Styles(workbook);
                var usedNames = new HashSet<String>();
                var queries = new ArrayList<QueryEntry>(sheetCount);
                if (includeQuery) {
                    usedNames.add(SheetNameRules.QUERY_SHEET.toLowerCase(Locale.ROOT));
                }
                for (int index = 0; index < sheetCount; index++) {
                    progress.checkCanceled();
                    Sheet data = supplier.get(index);
                    progress.checkCanceled();
                    String name = SheetNameRules.resolveUnique(data.name(), usedNames);
                    String statusPrefix = "正在写入工作表 (" + (index + 1) + "/" + sheetCount + ")：" + name;
                    progress.update(Math.min(0.94, (double) processedRows / totalRows * 0.94), statusPrefix);
                    processedRows = appendDataSheet(workbook, styles, name, data, progress, processedRows, totalRows, statusPrefix);
                    if (includeQuery) {
                        queries.add(new QueryEntry(name, data.sourceLabel(), data.resultTitle(), data.rows().size(), data.query()));
                    }
                }
                if (includeQuery) {
                    progress.checkCanceled();
                    progress.update(0.95, "正在写入 Query 摘要页...");
                    appendQuerySheet(workbook, styles, queries, progress);
                }
                progress.checkCanceled();
                progress.update(0.98, "正在保存工作簿文件...");
                try (var output = Files.newOutputStream(temporary)) {
                    workbook.write(output);
                }
            }
            progress.checkCanceled();
            if (replace) {
                try {
                    Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException exception) {
                    Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
                }
            } else {
                Files.move(temporary, destination);
            }
            progress.update(1.0, "导出完成");
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static List<String> normalizeHeaders(List<String> rawHeaders) {
        var normalized = new ArrayList<String>(rawHeaders.size());
        var usedLower = new HashSet<String>();
        for (int i = 0; i < rawHeaders.size(); i++) {
            String raw = rawHeaders.get(i);
            String base = (raw == null || raw.isBlank()) ? ("Column_" + (i + 1)) : raw.strip();
            String candidate = base;
            for (int n = 2; !usedLower.add(candidate.toLowerCase(Locale.ROOT)); n++) {
                candidate = base + " (" + n + ")";
            }
            normalized.add(candidate);
        }
        return normalized;
    }

    private static boolean[] detectForceTextColumns(int colCount, List<Object[]> rows) {
        boolean[] forceText = new boolean[colCount];
        for (Object[] values : rows) {
            int limit = Math.min(colCount, values.length);
            for (int c = 0; c < limit; c++) {
                if (forceText[c]) {
                    continue;
                }
                Object val = values[c];
                if (val instanceof OverflowNumber) {
                    forceText[c] = true;
                } else if (val instanceof Number number && !canUseExcelNumber(number)) {
                    double numeric = number.doubleValue();
                    if (Double.isFinite(numeric)) {
                        forceText[c] = true;
                    }
                }
            }
        }
        return forceText;
    }

    private static long appendDataSheet(SXSSFWorkbook workbook, Styles styles, String name, Sheet data,
                                        Progress progress, long processedRows, long totalRows, String statusPrefix) {
        int colCount = data.headers().size();
        int rowCount = data.rows().size();
        if (rowCount >= LIMITS.getMaxRows() || colCount > LIMITS.getMaxColumns()) {
            throw new IllegalArgumentException(name + " 超出 Excel 工作表的行数或列数上限");
        }
        var headers = normalizeHeaders(data.headers());
        boolean[] forceTextCols = detectForceTextColumns(colCount, data.rows());
        boolean useStyledGrid = rowCount <= STYLED_ROW_LIMIT;

        var sheet = workbook.createSheet(name);
        sheet.setDefaultRowHeightInPoints(18f);
        sheet.createFreezePane(0, 1);
        int[] colWidths = new int[colCount];
        var header = sheet.createRow(0);
        header.setHeightInPoints(26f);
        for (int i = 0; i < colCount; i++) {
            String headerText = headers.get(i);
            var cell = header.createCell(i);
            writeCellText(cell, headerText, name);
            cell.setCellStyle(styles.headerStyle);
            // Extra +5 chars so AutoFilter dropdown arrow never covers header text.
            colWidths[i] = Math.max(colWidths[i], estimateVisualWidth(headerText) + 5);
        }
        int rowNumber = 1;
        for (Object[] values : data.rows()) {
            if ((rowNumber & 63) == 1) {
                progress.checkCanceled();
            }
            var row = sheet.createRow(rowNumber);
            boolean zebra = useStyledGrid && (rowNumber % 2 == 0);
            boolean sampleWidth = rowNumber <= WIDTH_SAMPLE_ROWS;
            int limit = Math.min(colCount, values.length);
            for (int i = 0; i < colCount; i++) {
                Object val = i < limit ? values[i] : null;
                if (val != null) {
                    var cell = row.createCell(i);
                    int displayWidth = writeDataCell(cell, val, name, forceTextCols[i], zebra, styles);
                    if (sampleWidth) {
                        colWidths[i] = Math.max(colWidths[i], displayWidth + 2);
                    }
                } else if (useStyledGrid) {
                    var cell = row.createCell(i);
                    cell.setCellStyle(zebra ? styles.zebraStyle : styles.dataStyle);
                }
            }
            rowNumber++;
            processedRows++;
            if (rowNumber % PROGRESS_STEP == 0 && totalRows > 0) {
                progress.update(Math.min(0.94, (double) processedRows / totalRows * 0.94),
                        statusPrefix + " (" + (rowNumber - 1) + "/" + rowCount + " 行)");
            }
        }
        if (rowCount == 0) {
            processedRows++;
        }
        for (int i = 0; i < colCount; i++) {
            int widthChars = Math.max(MIN_COL_WIDTH, Math.min(MAX_COL_WIDTH, (int) Math.ceil(colWidths[i] * 1.1)));
            sheet.setColumnWidth(i, widthChars * 256);
        }
        if (colCount > 0) {
            sheet.setAutoFilter(new CellRangeAddress(0, Math.max(0, rowCount), 0, colCount - 1));
        }
        return processedRows;
    }

    private static void appendQuerySheet(SXSSFWorkbook workbook, Styles styles, List<QueryEntry> entries,
                                         Progress progress) {
        var headers = List.of("Sheet", "数据源 / 对话", "查询结果", "数据行数", "SQL");
        var sheet = workbook.createSheet(SheetNameRules.QUERY_SHEET);
        sheet.createFreezePane(0, 1);
        var headerRow = sheet.createRow(0);
        headerRow.setHeightInPoints(24f);
        for (int i = 0; i < headers.size(); i++) {
            var cell = headerRow.createCell(i);
            cell.setCellValue(headers.get(i));
            cell.setCellStyle(styles.headerStyle);
        }
        var creationHelper = workbook.getCreationHelper();
        int rowNumber = 1;
        for (QueryEntry entry : entries) {
            progress.checkCanceled();
            List<String> chunks = splitQueryChunks(entry.query());
            for (int part = 0; part < chunks.size(); part++) {
                if (rowNumber >= LIMITS.getMaxRows() - 1) {
                    throw new IllegalArgumentException(SheetNameRules.QUERY_SHEET + " 超出 Excel 工作表的行数上限");
                }
                var row = sheet.createRow(rowNumber++);
                String sqlChunk = chunks.get(part);
                row.setHeightInPoints(estimateQueryRowHeight(sqlChunk));

                var nameCell = row.createCell(0);
                if (part == 0) {
                    nameCell.setCellValue(entry.sheetName());
                    var link = creationHelper.createHyperlink(HyperlinkType.DOCUMENT);
                    link.setAddress(SheetNameRules.quoteReference(entry.sheetName()) + "!A1");
                    nameCell.setHyperlink(link);
                    nameCell.setCellStyle(styles.hyperlinkStyle);

                    var sourceCell = row.createCell(1);
                    sourceCell.setCellValue(entry.sourceLabel() != null ? entry.sourceLabel() : "");
                    sourceCell.setCellStyle(styles.summaryCellStyle);

                    var titleCell = row.createCell(2);
                    titleCell.setCellValue(entry.resultTitle() != null ? entry.resultTitle() : "");
                    titleCell.setCellStyle(styles.summaryCellStyle);

                    var countCell = row.createCell(3);
                    countCell.setCellValue(entry.rowCount());
                    countCell.setCellStyle(styles.summaryCountStyle);
                } else {
                    nameCell.setCellValue(entry.sheetName() + " (续 " + (part + 1) + ")");
                    nameCell.setCellStyle(styles.summaryCellStyle);

                    var sourceCell = row.createCell(1);
                    sourceCell.setCellValue(entry.sourceLabel() != null ? entry.sourceLabel() : "");
                    sourceCell.setCellStyle(styles.summaryCellStyle);

                    var titleCell = row.createCell(2);
                    titleCell.setCellValue(entry.resultTitle() != null ? entry.resultTitle() : "");
                    titleCell.setCellStyle(styles.summaryCellStyle);
                }
                var sqlCell = row.createCell(4);
                sqlCell.setCellValue(sqlChunk);
                sqlCell.setCellStyle(styles.queryWrapStyle);
            }
        }
        int lastDataRow = rowNumber - 1;
        // Total row sits below AutoFilter range so filtering/sorting won't mix it with data rows.
        var totalRow = sheet.createRow(rowNumber);
        totalRow.setHeightInPoints(22f);
        var totalLabel = totalRow.createCell(0);
        totalLabel.setCellValue("合计 (" + entries.size() + " 个工作表)");
        totalLabel.setCellStyle(styles.totalStyle);
        totalRow.createCell(1).setCellStyle(styles.totalStyle);
        totalRow.createCell(2).setCellStyle(styles.totalStyle);
        var totalCount = totalRow.createCell(3);
        if (lastDataRow >= 1) {
            totalCount.setCellFormula("SUBTOTAL(9,D2:D" + (lastDataRow + 1) + ")");
        } else {
            totalCount.setCellValue(0);
        }
        totalCount.setCellStyle(styles.totalCountStyle);
        var exportTimeCell = totalRow.createCell(4);
        exportTimeCell.setCellValue("导出时间：" + LocalDateTime.now().format(EXPORT_TIME_FORMAT));
        exportTimeCell.setCellStyle(styles.totalStyle);

        int[] widths = {27, 33, 31, 16, 106};
        for (int i = 0; i < widths.length; i++) {
            sheet.setColumnWidth(i, widths[i] * 256);
        }
        sheet.setAutoFilter(new CellRangeAddress(0, Math.max(0, lastDataRow), 0, headers.size() - 1));
    }

    private static float estimateQueryRowHeight(String sql) {
        if (sql == null || sql.isEmpty()) {
            return 20f;
        }
        int wrappedLines = 0;
        int currentLineWidth = 0;
        int charsPerLine = 88;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (ch == '\n') {
                wrappedLines += Math.max(1, (currentLineWidth + charsPerLine - 1) / charsPerLine);
                currentLineWidth = 0;
            } else if (ch != '\r') {
                currentLineWidth += ch > 0x7F ? 2 : 1;
            }
        }
        wrappedLines += Math.max(1, (currentLineWidth + charsPerLine - 1) / charsPerLine);
        return Math.max(20f, Math.min(120f, wrappedLines * 17f + 6f));
    }

    static List<String> splitQueryChunks(String query) {
        if (query == null || query.isBlank()) {
            return List.of("无法确认此结果对应的 SQL");
        }
        var chunks = new ArrayList<String>();
        int start = 0;
        while (start < query.length()) {
            int end = start + Math.min(LIMITS.getMaxTextLength(), query.length() - start);
            if (end < query.length() && Character.isSurrogatePair(query.charAt(end - 1), query.charAt(end))) {
                end--;
            }
            chunks.add(query.substring(start, end));
            start = end;
        }
        return chunks;
    }

    static int estimateVisualWidth(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int maxLine = 0;
        int current = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\n' || ch == '\r') {
                if (current > maxLine) {
                    maxLine = current;
                }
                current = 0;
            } else {
                current += ch > 0x7F ? 2 : 1;
            }
        }
        return Math.max(maxLine, current);
    }

    private static int writeDataCell(Cell cell, Object value, String sheet, boolean forceText,
                                     boolean zebra, Styles styles) {
        if (value instanceof OverflowNumber overflow) {
            writeCellText(cell, overflow.text(), sheet);
            cell.setCellStyle(zebra ? styles.zebraStyle : styles.dataStyle);
            return estimateVisualWidth(overflow.text());
        }
        if (value instanceof ExcelDate excelDate) {
            cell.setCellValue(excelDate.value());
            cell.setCellStyle(zebra ? styles.dateZebraStyle : styles.dateStyle);
            return 10;
        }
        if (value instanceof ExcelDateTime excelDateTime) {
            cell.setCellValue(excelDateTime.value());
            if (excelDateTime.hasMillis()) {
                cell.setCellStyle(zebra ? styles.dateTimeMillisZebraStyle : styles.dateTimeMillisStyle);
                return 23;
            }
            cell.setCellStyle(zebra ? styles.dateTimeZebraStyle : styles.dateTimeStyle);
            return 19;
        }
        if (value instanceof Boolean bool) {
            cell.setCellValue(bool);
            cell.setCellStyle(zebra ? styles.zebraStyle : styles.dataStyle);
            return 5;
        }
        if (value instanceof ExcelNumber verified) {
            if (forceText) {
                String text = verified.integer() ? Long.toString(verified.integerValue()) : formatDoublePlain(verified.value());
                writeCellText(cell, text, sheet);
                cell.setCellStyle(zebra ? styles.zebraStyle : styles.dataStyle);
                return text.length();
            }
            cell.setCellValue(verified.value());
            boolean largeInt = verified.integer() && Math.abs(verified.integerValue()) >= LARGE_INT_FORMAT_THRESHOLD;
            if (largeInt) {
                cell.setCellStyle(zebra ? styles.intNoSciZebraStyle : styles.intNoSciStyle);
                return Long.toString(verified.integerValue()).length();
            }
            cell.setCellStyle(zebra ? styles.zebraStyle : styles.dataStyle);
            return verified.integer() ? Long.toString(verified.integerValue()).length() : formatDoublePlain(verified.value()).length();
        }
        if (value instanceof Number number) {
            if (forceText || !canUseExcelNumber(number)) {
                String text = number instanceof BigDecimal decimal ? decimal.toPlainString() : number.toString();
                writeCellText(cell, text, sheet);
                cell.setCellStyle(zebra ? styles.zebraStyle : styles.dataStyle);
                return text.length();
            }
            double numericValue = number instanceof Float f ? Double.parseDouble(Float.toString(f)) : number.doubleValue();
            cell.setCellValue(numericValue);
            boolean largeInt = isLargeInteger(number);
            cell.setCellStyle(largeInt
                    ? (zebra ? styles.intNoSciZebraStyle : styles.intNoSciStyle)
                    : (zebra ? styles.zebraStyle : styles.dataStyle));
            String display = number instanceof BigDecimal decimal ? decimal.stripTrailingZeros().toPlainString()
                    : (number instanceof Double || number instanceof Float ? formatDoublePlain(numericValue) : number.toString());
            return display.length();
        }
        String text = value.toString();
        writeCellText(cell, text, sheet);
        cell.setCellStyle(zebra ? styles.zebraStyle : styles.dataStyle);
        return estimateVisualWidth(text);
    }

    private static void writeCellText(Cell cell, String text, String sheet) {
        if (text.length() > LIMITS.getMaxTextLength()) {
            throw new IllegalArgumentException(sheet + " · " + cell.getAddress().formatAsString() + " 超出 Excel 单元格长度上限");
        }
        cell.setCellValue(text);
    }

    private static boolean isLargeInteger(Number number) {
        if (number instanceof Long v) {
            return Math.abs(v) >= LARGE_INT_FORMAT_THRESHOLD;
        }
        if (number instanceof BigDecimal decimal) {
            var stripped = decimal.stripTrailingZeros();
            return stripped.scale() <= 0 && stripped.abs().compareTo(BigDecimal.valueOf(LARGE_INT_FORMAT_THRESHOLD)) >= 0;
        }
        return false;
    }

    private static String formatDoublePlain(double value) {
        if (!Double.isFinite(value)) {
            return Double.toString(value);
        }
        try {
            return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
        } catch (NumberFormatException ignored) {
            return Double.toString(value);
        }
    }

    static boolean canUseExcelNumber(Number number) {
        if (number instanceof Byte || number instanceof Short || number instanceof Integer) {
            return true;
        }
        if (number instanceof Long value) {
            return value != Long.MIN_VALUE && Math.abs(value) < 1_000_000_000_000_000L;
        }
        if (number instanceof Float f) {
            return Float.isFinite(f) && (f == 0f || Math.abs(f) >= Double.MIN_NORMAL);
        }
        if (number instanceof Double d) {
            return Double.isFinite(d) && (d == 0d || Math.abs(d) >= Double.MIN_NORMAL);
        }
        double numeric = number.doubleValue();
        if (!Double.isFinite(numeric)) {
            return false;
        }
        try {
            var decimal = new BigDecimal(number.toString()).stripTrailingZeros();
            return decimal.precision() <= 15 && (numeric == 0 ? decimal.signum() == 0 : Math.abs(numeric) >= Double.MIN_NORMAL);
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    private static final class Styles {
        private static final String FONT_NAME = "微软雅黑";
        private static final byte[] HEADER_BG = new byte[]{(byte) 0xE8, (byte) 0xEE, (byte) 0xF5};
        private static final byte[] ZEBRA_BG = new byte[]{(byte) 0xF8, (byte) 0xFA, (byte) 0xFC};
        private static final byte[] TOTAL_BG = new byte[]{(byte) 0xF2, (byte) 0xF4, (byte) 0xF7};
        private static final byte[] GRID_BORDER = new byte[]{(byte) 0xD9, (byte) 0xE1, (byte) 0xEC};

        final CellStyle headerStyle;
        final CellStyle dataStyle;
        final CellStyle zebraStyle;
        final CellStyle intNoSciStyle;
        final CellStyle intNoSciZebraStyle;
        final CellStyle dateStyle;
        final CellStyle dateZebraStyle;
        final CellStyle dateTimeStyle;
        final CellStyle dateTimeZebraStyle;
        final CellStyle dateTimeMillisStyle;
        final CellStyle dateTimeMillisZebraStyle;
        final CellStyle summaryCellStyle;
        final CellStyle summaryCountStyle;
        final CellStyle queryWrapStyle;
        final CellStyle hyperlinkStyle;
        final CellStyle totalStyle;
        final CellStyle totalCountStyle;

        Styles(SXSSFWorkbook workbook) {
            var dataFormat = workbook.createDataFormat();
            short intFmt = dataFormat.getFormat("0");
            short countFmt = dataFormat.getFormat("#,##0");
            short dateFmt = dataFormat.getFormat("yyyy-mm-dd");
            short dateTimeFmt = dataFormat.getFormat("yyyy-mm-dd hh:mm:ss");
            short dateTimeMillisFmt = dataFormat.getFormat("yyyy-mm-dd hh:mm:ss.000");

            Font baseFont = createFont(workbook, false, null);
            Font boldFont = createFont(workbook, true, null);
            Font linkFont = createFont(workbook, false, IndexedColors.BLUE);
            linkFont.setUnderline(Font.U_SINGLE);

            headerStyle = createStyled(workbook, boldFont, HEADER_BG, VerticalAlignment.CENTER);
            headerStyle.setBorderBottom(BorderStyle.MEDIUM);
            headerStyle.setBottomBorderColor(IndexedColors.GREY_40_PERCENT.getIndex());

            dataStyle = createStyled(workbook, baseFont, null, VerticalAlignment.CENTER);
            zebraStyle = createStyled(workbook, baseFont, ZEBRA_BG, VerticalAlignment.CENTER);

            intNoSciStyle = cloneWithFormat(workbook, dataStyle, intFmt);
            intNoSciZebraStyle = cloneWithFormat(workbook, zebraStyle, intFmt);

            dateStyle = cloneWithFormat(workbook, dataStyle, dateFmt);
            dateZebraStyle = cloneWithFormat(workbook, zebraStyle, dateFmt);

            dateTimeStyle = cloneWithFormat(workbook, dataStyle, dateTimeFmt);
            dateTimeZebraStyle = cloneWithFormat(workbook, zebraStyle, dateTimeFmt);

            dateTimeMillisStyle = cloneWithFormat(workbook, dataStyle, dateTimeMillisFmt);
            dateTimeMillisZebraStyle = cloneWithFormat(workbook, zebraStyle, dateTimeMillisFmt);

            summaryCellStyle = createStyled(workbook, baseFont, null, VerticalAlignment.TOP);
            summaryCountStyle = cloneWithFormat(workbook, summaryCellStyle, countFmt);

            queryWrapStyle = createStyled(workbook, baseFont, null, VerticalAlignment.TOP);
            queryWrapStyle.setWrapText(true);

            hyperlinkStyle = createStyled(workbook, linkFont, null, VerticalAlignment.TOP);

            totalStyle = createStyled(workbook, boldFont, TOTAL_BG, VerticalAlignment.CENTER);
            totalStyle.setBorderTop(BorderStyle.THIN);
            totalStyle.setTopBorderColor(IndexedColors.GREY_40_PERCENT.getIndex());
            totalCountStyle = cloneWithFormat(workbook, totalStyle, countFmt);
        }

        private static Font createFont(SXSSFWorkbook workbook, boolean bold, IndexedColors color) {
            Font font = workbook.createFont();
            font.setFontName(FONT_NAME);
            font.setFontHeightInPoints((short) 11);
            font.setBold(bold);
            if (color != null) {
                font.setColor(color.getIndex());
            }
            return font;
        }

        private static CellStyle createStyled(SXSSFWorkbook workbook, Font font, byte[] rgbFill, VerticalAlignment vAlign) {
            CellStyle style = workbook.createCellStyle();
            style.setFont(font);
            style.setVerticalAlignment(vAlign);
            if (style instanceof XSSFCellStyle xssfStyle) {
                if (rgbFill != null) {
                    xssfStyle.setFillForegroundColor(new XSSFColor(rgbFill, null));
                    xssfStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
                }
                var borderColor = new XSSFColor(GRID_BORDER, null);
                xssfStyle.setBorderTop(BorderStyle.THIN);
                xssfStyle.setBorderBottom(BorderStyle.THIN);
                xssfStyle.setBorderLeft(BorderStyle.THIN);
                xssfStyle.setBorderRight(BorderStyle.THIN);
                xssfStyle.setTopBorderColor(borderColor);
                xssfStyle.setBottomBorderColor(borderColor);
                xssfStyle.setLeftBorderColor(borderColor);
                xssfStyle.setRightBorderColor(borderColor);
            }
            return style;
        }

        private static CellStyle cloneWithFormat(SXSSFWorkbook workbook, CellStyle template, short formatIndex) {
            CellStyle copy = workbook.createCellStyle();
            copy.cloneStyleFrom(template);
            copy.setDataFormat(formatIndex);
            return copy;
        }
    }
}
