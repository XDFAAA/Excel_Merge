package local.excelmerge;

import com.intellij.database.DatabaseDataKeys;
import com.intellij.database.datagrid.DataGrid;
import com.intellij.database.extractors.ObjectFormatter;
import com.intellij.database.run.ReservedCellValue;
import com.intellij.database.settings.DataGridSettings;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Blob;
import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static local.excelmerge.TestRunner.assertEquals;
import static local.excelmerge.TestRunner.assertFalse;
import static local.excelmerge.TestRunner.assertThrows;
import static local.excelmerge.TestRunner.assertTrue;
import static local.excelmerge.TestRunner.test;

final class WorkbookWriterTest {
    static void runAll() {
        test("WorkbookWriter.canUseExcelNumber fast and slow paths", () -> {
            assertTrue(WorkbookWriter.canUseExcelNumber((byte) 12), "byte");
            assertTrue(WorkbookWriter.canUseExcelNumber((short) 32000), "short");
            assertTrue(WorkbookWriter.canUseExcelNumber(Integer.MAX_VALUE), "int");
            assertTrue(WorkbookWriter.canUseExcelNumber(999_999_999_999_999L), "15-digit long");
            assertTrue(WorkbookWriter.canUseExcelNumber(-999_999_999_999_999L), "negative 15-digit long");
            assertFalse(WorkbookWriter.canUseExcelNumber(1_000_000_000_000_000L), "16-digit long");
            assertFalse(WorkbookWriter.canUseExcelNumber(Long.MIN_VALUE), "Long.MIN_VALUE");
            assertFalse(WorkbookWriter.canUseExcelNumber(Double.NaN), "NaN");
            assertFalse(WorkbookWriter.canUseExcelNumber(Double.POSITIVE_INFINITY), "Infinity");
            assertFalse(WorkbookWriter.canUseExcelNumber(Double.MIN_VALUE), "subnormal double");
            assertTrue(WorkbookWriter.canUseExcelNumber(1.0 / 3.0), "repeating double stays numeric");
            assertTrue(WorkbookWriter.canUseExcelNumber(0.1 + 0.2), "IEEE double sum stays numeric");
            assertTrue(WorkbookWriter.canUseExcelNumber(0.1f), "normal float stays numeric");
            assertTrue(WorkbookWriter.canUseExcelNumber(0.0d), "zero double");
            assertTrue(WorkbookWriter.canUseExcelNumber(new BigDecimal("12345.67890")), "10-digit decimal");
            assertFalse(WorkbookWriter.canUseExcelNumber(new BigDecimal("1234567890123456")), "16-digit decimal");
            assertTrue(WorkbookWriter.canUseExcelNumber(new BigDecimal("0.00000000000000000000")), "zero decimal");
        });

        test("WorkbookWriter.normalizeHeaders fills blanks and deduplicates case-insensitively", () -> {
            var headers = WorkbookWriter.normalizeHeaders(List.of("id", " ", "ID", "name", "id (2)", "id"));
            assertEquals(List.of("id", "Column_2", "ID (2)", "name", "id (2) (2)", "id (3)"), headers, "normalized headers");
        });

        test("ResultTabs.normalizeTemporal converts >=1900 dates/timestamps/tz types and rejects pre-1900", () -> {
            ZoneId shanghai = ZoneId.of("Asia/Shanghai");
            var d = ResultTabs.normalizeTemporal(Date.valueOf(LocalDate.of(2026, 11, 27)), shanghai);
            assertTrue(d instanceof WorkbookWriter.ExcelDate ed && ed.value().equals(LocalDate.of(2026, 11, 27)), "sql.Date");

            var ts = ResultTabs.normalizeTemporal(Timestamp.valueOf(LocalDateTime.of(2026, 11, 27, 18, 30, 5)), shanghai);
            assertTrue(ts instanceof WorkbookWriter.ExcelDateTime dt && !dt.hasMillis(), "sql.Timestamp no millis");

            var tsMillis = ResultTabs.normalizeTemporal(LocalDateTime.of(2026, 11, 27, 18, 30, 5, 123_000_000), shanghai);
            assertTrue(tsMillis instanceof WorkbookWriter.ExcelDateTime dt && dt.hasMillis(), "LocalDateTime with millis");

            var odt = ResultTabs.normalizeTemporal(OffsetDateTime.of(2026, 12, 12, 7, 30, 0, 0, ZoneOffset.UTC), shanghai);
            assertTrue(odt instanceof WorkbookWriter.ExcelDateTime dt
                    && dt.value().equals(LocalDateTime.of(2026, 12, 12, 15, 30, 0)) && !dt.hasMillis(), "OffsetDateTime converted to target zone");

            var zdt = ResultTabs.normalizeTemporal(ZonedDateTime.of(2026, 12, 12, 7, 30, 0, 500_000_000, ZoneOffset.UTC), shanghai);
            assertTrue(zdt instanceof WorkbookWriter.ExcelDateTime dt
                    && dt.value().equals(LocalDateTime.of(2026, 12, 12, 15, 30, 0, 500_000_000)) && dt.hasMillis(), "ZonedDateTime with millis");

            var instant = ResultTabs.normalizeTemporal(Instant.parse("2026-12-12T07:30:00Z"), shanghai);
            assertTrue(instant instanceof WorkbookWriter.ExcelDateTime dt
                    && dt.value().equals(LocalDateTime.of(2026, 12, 12, 15, 30, 0)), "Instant converted to target zone");

            assertEquals(null, ResultTabs.normalizeTemporal(LocalDate.of(1899, 12, 31), shanghai), "pre-1900 LocalDate falls back to text");
            assertEquals(null, ResultTabs.normalizeTemporal(Instant.parse("1899-12-31T00:00:00Z"), ZoneOffset.UTC), "pre-1900 Instant falls back to text");
        });

        test("ResultTabs.cellValue handles Float/Double precision, BigDecimal overflow, reserved nulls, and LOBs", () -> {
            ObjectFormatter stubFormatter = (ObjectFormatter) Proxy.newProxyInstance(
                    ObjectFormatter.class.getClassLoader(),
                    new Class<?>[]{ObjectFormatter.class},
                    (proxy, method, args) -> args != null && args.length > 0 ? String.valueOf(args[0]) : "");

            assertEquals(null, ResultTabs.cellValue(ReservedCellValue.NULL, null, stubFormatter), "ReservedCellValue.NULL");
            assertEquals(null, ResultTabs.cellValue(ReservedCellValue.UNSET, null, stubFormatter), "ReservedCellValue.UNSET");

            Object f = ResultTabs.cellValue(0.1f, null, stubFormatter);
            assertTrue(f instanceof WorkbookWriter.ExcelNumber en && Double.compare(en.value(), 0.1d) == 0,
                    "Float 0.1f preserves exact 0.1 without binary widening noise: " + f);

            Object repeating = ResultTabs.cellValue(1.0 / 3.0, null, stubFormatter);
            assertTrue(repeating instanceof WorkbookWriter.ExcelNumber en && Double.compare(en.value(), 1.0 / 3.0) == 0,
                    "Double 1/3 stays ExcelNumber: " + repeating);

            Object bigLong = ResultTabs.cellValue(1_000_000_000_000_000L, null, stubFormatter);
            assertTrue(bigLong instanceof WorkbookWriter.OverflowNumber ov && ov.text().equals("1000000000000000"),
                    "16-digit Long becomes OverflowNumber");

            Object bigDec = ResultTabs.cellValue(new BigDecimal("1234567890123456"), null, stubFormatter);
            assertTrue(bigDec instanceof WorkbookWriter.OverflowNumber ov && ov.text().equals("1234567890123456"),
                    "16-digit BigDecimal becomes OverflowNumber");

            Blob stubBlob = (Blob) Proxy.newProxyInstance(
                    Blob.class.getClassLoader(),
                    new Class<?>[]{Blob.class},
                    (proxy, method, args) -> null);
            assertThrows(IllegalArgumentException.class,
                    () -> ResultTabs.cellValue(stubBlob, null, stubFormatter),
                    "Blob throws unloaded LOB error");
        });

        test("WorkbookWriter.estimateVisualWidth handles ASCII, CJK, and newlines", () -> {
            assertEquals(5, WorkbookWriter.estimateVisualWidth("hello"), "ASCII width");
            assertEquals(8, WorkbookWriter.estimateVisualWidth("中文测试"), "CJK double width");
            assertEquals(6, WorkbookWriter.estimateVisualWidth("ab\n中文ab\nc"), "multiline takes longest line");
        });

        test("WorkbookWriter.splitQueryChunks splits huge queries safely around surrogates", () -> {
            assertEquals(List.of("无法确认此结果对应的 SQL"), WorkbookWriter.splitQueryChunks("  "), "blank fallback");
            String emoji = "\uD83D\uDE00";
            String huge = "a".repeat(32766) + emoji + "tail";
            var chunks = WorkbookWriter.splitQueryChunks(huge);
            assertEquals(2, chunks.size(), "should split into 2 chunks");
            assertEquals(32766, chunks.get(0).length(), "must not split surrogate pair");
            assertEquals(emoji + "tail", chunks.get(1), "second chunk preserves full emoji + tail");
        });

        test("WorkbookWriter.write enforces column consistency, native dates, anti-sci int format, zebra, and Query totals", () -> {
            Path tempDir = Files.createTempDirectory("excel-merge-test-");
            Path output = tempDir.resolve("report.xlsx");
            try {
                List<Object[]> rows = new ArrayList<>();
                // Col 0: regular int
                // Col 1: mixed 10-digit long + 18-digit OverflowNumber -> entire column must become STRING
                // Col 2: 11-digit phone number (safe long) -> NUMERIC with "0" format (no sci notation)
                // Col 3: ExcelDate
                // Col 4: ExcelDateTime
                // Col 5: Boolean + null on even zebra row
                rows.add(new Object[]{
                        1,
                        1234567890L,
                        13800138000L,
                        new WorkbookWriter.ExcelDate(LocalDate.of(2026, 11, 27)),
                        new WorkbookWriter.ExcelDateTime(LocalDateTime.of(2026, 11, 27, 18, 0, 0), false),
                        true
                });
                rows.add(new Object[]{
                        2,
                        new WorkbookWriter.OverflowNumber("123456789012345678"),
                        999_999_999_999_999L,
                        new WorkbookWriter.ExcelDate(LocalDate.of(2026, 11, 28)),
                        new WorkbookWriter.ExcelDateTime(LocalDateTime.of(2026, 11, 28, 9, 15, 30, 250_000_000), true),
                        null
                });
                var sheet1 = new WorkbookWriter.Sheet("/ 'Orders",
                        List.of("ID", "混合单号", "手机号", "日期", "创建时间", "ID"),
                        rows, "SELECT *\nFROM orders\nWHERE status = 'OK'", "ProdDB / console_1", "orders_result");
                var sheet2 = new WorkbookWriter.Sheet("Query", List.of("Col"), List.<Object[]>of(),
                        "a".repeat(33000), "ProdDB / 表 / 视图", "config_table");

                var progressCalls = new AtomicInteger();
                WorkbookWriter.write(output, List.of(sheet1, sheet2), true, false, new WorkbookWriter.Progress() {
                    @Override
                    public void checkCanceled() {}

                    @Override
                    public void update(double fraction, String message) {
                        progressCalls.incrementAndGet();
                    }
                });

                assertTrue(Files.isRegularFile(output), "output file should exist");
                assertTrue(progressCalls.get() >= 3, "progress callback should be notified");

                try (var in = Files.newInputStream(output); var wb = new XSSFWorkbook(in)) {
                    assertEquals(3, wb.getNumberOfSheets(), "2 data sheets + 1 Query sheet");
                    var dataSheet = wb.getSheetAt(0);
                    assertEquals("Orders", dataSheet.getSheetName(), "sanitized sheet name without leading apostrophe");
                    assertEquals("Query (2)", wb.getSheetAt(1).getSheetName(), "Query collision resolved");
                    assertEquals("Query", wb.getSheetAt(2).getSheetName(), "Query summary at end");
                    for (var sheet : wb) {
                        for (var row : sheet) {
                            for (var cell : row) {
                                var font = wb.getFontAt(cell.getCellStyle().getFontIndex());
                                assertEquals(11, (int) font.getFontHeightInPoints(),
                                        sheet.getSheetName() + "!" + cell.getAddress() + " font size");
                            }
                        }
                    }

                    // Duplicate header deduplicated
                    assertEquals("ID (2)", dataSheet.getRow(0).getCell(5).getStringCellValue(), "duplicate header deduplicated");

                    // Header styling, font, height, auto-filter
                    var headerRow = dataSheet.getRow(0);
                    assertEquals(26f, headerRow.getHeightInPoints(), "header row height 26pt");
                    var headerCell = headerRow.getCell(0);
                    var headerFont = wb.getFontAt(headerCell.getCellStyle().getFontIndex());
                    assertTrue(headerFont.getBold(), "header bold");
                    assertEquals("微软雅黑", headerFont.getFontName(), "header font");
                    assertEquals((short) 11, headerFont.getFontHeightInPoints(), "font size 11pt");
                    assertEquals(FillPatternType.SOLID_FOREGROUND, headerCell.getCellStyle().getFillPattern(), "header fill");
                    assertTrue(dataSheet.getCTWorksheet().isSetAutoFilter(), "data sheet auto-filter enabled");

                    // Row 1 vs Row 2 checks
                    var row1 = dataSheet.getRow(1);
                    var row2 = dataSheet.getRow(2);
                    assertEquals(org.apache.poi.ss.usermodel.BorderStyle.THIN, row1.getCell(0).getCellStyle().getBorderRight(), "odd row has thin grid border");
                    assertEquals(org.apache.poi.ss.usermodel.BorderStyle.THIN, row2.getCell(0).getCellStyle().getBorderRight(), "even zebra row has thin grid border");
                    assertEquals(CellType.NUMERIC, row1.getCell(0).getCellType(), "int as numeric");
                    // Column 1 forced to STRING for BOTH row1 and row2 because row2 overflowed 15 digits
                    assertEquals(CellType.STRING, row1.getCell(1).getCellType(), "col 1 row 1 unified as STRING");
                    assertEquals("1234567890", row1.getCell(1).getStringCellValue(), "col 1 row 1 exact text");
                    assertEquals(CellType.STRING, row2.getCell(1).getCellType(), "col 1 row 2 STRING");
                    assertEquals("123456789012345678", row2.getCell(1).getStringCellValue(), "col 1 row 2 exact text");

                    // Column 2: 11-digit & 15-digit safe longs stay NUMERIC with "0" format (no sci notation)
                    assertEquals(CellType.NUMERIC, row1.getCell(2).getCellType(), "phone stays numeric");
                    assertEquals("0", row1.getCell(2).getCellStyle().getDataFormatString(), "phone uses non-sci integer format");
                    assertEquals("0", row2.getCell(2).getCellStyle().getDataFormatString(), "15-digit uses non-sci integer format");

                    // Column 3 & 4: native Excel dates & date-times
                    assertTrue(DateUtil.isCellDateFormatted(row1.getCell(3)), "date cell is native Excel date");
                    assertEquals("yyyy-mm-dd", row1.getCell(3).getCellStyle().getDataFormatString(), "date format");
                    assertEquals(LocalDateTime.of(2026, 11, 27, 0, 0), row1.getCell(3).getLocalDateTimeCellValue(), "date value");
                    assertTrue(DateUtil.isCellDateFormatted(row1.getCell(4)), "datetime cell is native Excel date");
                    assertEquals("yyyy-mm-dd hh:mm:ss", row1.getCell(4).getCellStyle().getDataFormatString(), "datetime format");
                    assertEquals("yyyy-mm-dd hh:mm:ss.000", row2.getCell(4).getCellStyle().getDataFormatString(), "datetime millis format");

                    // Zebra striping on even data row (row2), including null cell at col 5
                    assertEquals(FillPatternType.SOLID_FOREGROUND, row2.getCell(5).getCellStyle().getFillPattern(), "even row null cell has zebra fill");
                    assertEquals(CellType.BLANK, row2.getCell(5).getCellType(), "null cell remains blank");

                    // Query sheet summary, hyperlink, row height, SUBTOTAL total row outside AutoFilter
                    var querySheet = wb.getSheet("Query");
                    assertEquals(5, (int) querySheet.getRow(0).getLastCellNum(), "Query summary has 5 columns");
                    var linkCell = querySheet.getRow(1).getCell(0);
                    assertEquals("Orders", linkCell.getStringCellValue(), "Query row 1 sheet name");
                    assertEquals("'Orders'!A1", linkCell.getHyperlink().getAddress(), "Query hyperlink target");
                    assertTrue(querySheet.getRow(1).getHeightInPoints() > 30f, "multiline SQL row height expanded");
                    assertEquals("Query (2) (续 2)", querySheet.getRow(3).getCell(0).getStringCellValue(), "continuation row label");
                    assertEquals("ProdDB / 表 / 视图", querySheet.getRow(3).getCell(1).getStringCellValue(), "continuation row keeps source label");

                    // Total row at row index 4 (row 5 in Excel)
                    var totalRow = querySheet.getRow(4);
                    assertTrue(totalRow.getCell(0).getStringCellValue().contains("合计"), "total label");
                    assertEquals("SUBTOTAL(9,D2:D4)", totalRow.getCell(3).getCellFormula(), "SUBTOTAL formula excludes total row");
                    assertTrue(totalRow.getCell(4).getStringCellValue().startsWith("导出时间："), "export timestamp in total row");
                    assertEquals("A1:E4", querySheet.getCTWorksheet().getAutoFilter().getRef(), "AutoFilter excludes total row");
                }

                // Non-replace should fail when file exists
                assertThrows(FileAlreadyExistsException.class,
                        () -> WorkbookWriter.write(output, List.of(sheet1), false, false, () -> {}),
                        "non-replace should fail on existing file");
            } finally {
                Files.deleteIfExists(output);
                Files.deleteIfExists(tempDir);
            }
        });

        test("WorkbookWriter keeps Double repeating decimals and Float columns numeric", () -> {
            Path tempDir = Files.createTempDirectory("excel-merge-float-test-");
            Path output = tempDir.resolve("floats.xlsx");
            try {
                List<Object[]> rows = List.of(
                        new Object[]{1.0 / 3.0, 0.1f},
                        new Object[]{0.1 + 0.2, 12.5f},
                        new Object[]{42.5d, 0.0f}
                );
                var sheet = new WorkbookWriter.Sheet("Metrics", List.of("ratio", "rate"), rows, null);
                WorkbookWriter.write(output, List.of(sheet), false, true, () -> {});
                try (var in = Files.newInputStream(output); var wb = new XSSFWorkbook(in)) {
                    var s = wb.getSheet("Metrics");
                    assertEquals(CellType.NUMERIC, s.getRow(1).getCell(0).getCellType(), "1/3 stays NUMERIC");
                    assertEquals(CellType.NUMERIC, s.getRow(2).getCell(0).getCellType(), "0.1+0.2 stays NUMERIC");
                    assertEquals(CellType.NUMERIC, s.getRow(3).getCell(0).getCellType(), "42.5 stays NUMERIC");
                    assertEquals(CellType.NUMERIC, s.getRow(1).getCell(1).getCellType(), "0.1f stays NUMERIC");
                    assertEquals(0.1d, s.getRow(1).getCell(1).getNumericCellValue(), "0.1f written as clean 0.1");
                }
            } finally {
                Files.deleteIfExists(output);
                Files.deleteIfExists(tempDir);
            }
        });

        test("ResultTabs preserves DataGrip UTC timestamps without system timezone +8h shift", () -> {
            ObjectFormatter stubFormatter = (ObjectFormatter) Proxy.newProxyInstance(
                    ObjectFormatter.class.getClassLoader(),
                    new Class<?>[]{ObjectFormatter.class},
                    (proxy, method, args) -> args != null && args.length > 0 ? String.valueOf(args[0]) : "");

            // DataGrip reads 2026-12-14 18:31:38.000 via UTC Calendar -> Timestamp instant 2026-12-14T18:31:38Z
            Timestamp utcTimestamp = Timestamp.from(Instant.parse("2026-12-14T18:31:38Z"));
            Object normalized = ResultTabs.cellValue(utcTimestamp, null, stubFormatter);
            assertTrue(normalized instanceof WorkbookWriter.ExcelDateTime dt
                    && dt.value().equals(LocalDateTime.of(2026, 12, 14, 18, 31, 38))
                    && !dt.hasMillis(),
                    "UTC-encoded Timestamp must stay 2026-12-14 18:31:38, got: " + normalized);

            Timestamp utcTimestampMillis = Timestamp.from(Instant.parse("2026-12-14T18:31:38.456Z"));
            Object normalizedMillis = ResultTabs.cellValue(utcTimestampMillis, null, stubFormatter);
            assertTrue(normalizedMillis instanceof WorkbookWriter.ExcelDateTime dt
                    && dt.value().equals(LocalDateTime.of(2026, 12, 14, 18, 31, 38, 456_000_000))
                    && dt.hasMillis(),
                    "UTC-encoded Timestamp with millis must preserve .456 without zone shift");

            Instant utcInstant = Instant.parse("2026-12-14T18:31:38Z");
            Object normalizedInstant = ResultTabs.cellValue(utcInstant, null, stubFormatter);
            assertTrue(normalizedInstant instanceof WorkbookWriter.ExcelDateTime dt
                    && dt.value().equals(LocalDateTime.of(2026, 12, 14, 18, 31, 38)),
                    "Instant without custom zone must export in UTC, got: " + normalizedInstant);

            java.util.Date utilDate = new java.util.Date(Instant.parse("2026-12-14T18:31:38Z").toEpochMilli());
            Object normalizedUtilDate = ResultTabs.cellValue(utilDate, null, stubFormatter);
            assertTrue(normalizedUtilDate instanceof WorkbookWriter.ExcelDateTime dt
                    && dt.value().equals(LocalDateTime.of(2026, 12, 14, 18, 31, 38)),
                    "java.util.Date must export as ExcelDateTime in UTC, got: " + normalizedUtilDate);

            Time sqlTime = Time.valueOf("18:31:38");
            assertTrue(ResultTabs.cellValue(sqlTime, null, stubFormatter) instanceof String,
                    "java.sql.Time must stay formatted text rather than 1970-01-01 ExcelDateTime");

            Date utcSqlDate = new Date(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli());
            Object normalizedDate = ResultTabs.normalizeTemporal(utcSqlDate, ZoneOffset.UTC);
            assertTrue(normalizedDate instanceof WorkbookWriter.ExcelDate ed
                    && ed.value().equals(LocalDate.of(2026, 12, 14)),
                    "UTC-encoded sql.Date stays 2026-12-14");
            Object dateWithNegativeGridZone = ResultTabs.cellValue(utcSqlDate, null, stubFormatter, ZoneId.of("America/New_York"));
            assertTrue(dateWithNegativeGridZone instanceof WorkbookWriter.ExcelDate ed
                    && ed.value().equals(LocalDate.of(2026, 12, 14)),
                    "sql.Date keeps UTC calendar date even when DataGrid formatting zone is negative offset");

            Object tsWithConfiguredZone = ResultTabs.cellValue(utcTimestamp, null, stubFormatter, ZoneId.of("Asia/Shanghai"));
            assertTrue(tsWithConfiguredZone instanceof WorkbookWriter.ExcelDateTime dt
                    && dt.value().equals(LocalDateTime.of(2026, 12, 15, 2, 31, 38)),
                    "explicit DataGrid formatting zone shifts Timestamp consistently with DataGrid display");

            Timestamp preEpochMillis = Timestamp.from(Instant.parse("1960-05-01T12:34:56.789Z"));
            Object normalizedPreEpoch = ResultTabs.cellValue(preEpochMillis, null, stubFormatter);
            assertTrue(normalizedPreEpoch instanceof WorkbookWriter.ExcelDateTime dt
                    && dt.value().equals(LocalDateTime.of(1960, 5, 1, 12, 34, 56, 789_000_000))
                    && dt.hasMillis(),
                    "pre-1970 Timestamp preserves exact UTC time and millis");

            // End-to-end write & read back from .xlsx
            Path tempDir = Files.createTempDirectory("excel-merge-tz-test-");
            Path output = tempDir.resolve("tz.xlsx");
            try {
                var sheet = new WorkbookWriter.Sheet("Events", List.of("created_at"),
                        List.<Object[]>of(new Object[]{normalized}), null);
                WorkbookWriter.write(output, List.of(sheet), false, true, () -> {});
                try (var in = Files.newInputStream(output); var wb = new XSSFWorkbook(in)) {
                    var cell = wb.getSheet("Events").getRow(1).getCell(0);
                    assertEquals(LocalDateTime.of(2026, 12, 14, 18, 31, 38), cell.getLocalDateTimeCellValue(),
                            "exported xlsx cell value matches 2026-12-14 18:31:38");
                }
            } finally {
                Files.deleteIfExists(output);
                Files.deleteIfExists(tempDir);
            }
        });

        test("ResultTabs.effectiveZone defaults to UTC and honors DataGridSettings effectiveZoneId", () -> {
            DataGrid defaultGrid = (DataGrid) Proxy.newProxyInstance(
                    DataGrid.class.getClassLoader(),
                    new Class<?>[]{DataGrid.class},
                    (proxy, method, args) -> null);
            assertEquals(ZoneOffset.UTC, ResultTabs.effectiveZone(null), "null grid defaults to UTC");
            assertEquals(ZoneOffset.UTC, ResultTabs.effectiveZone(defaultGrid), "grid without settings defaults to UTC");

            ZoneId tokyo = ZoneId.of("Asia/Tokyo");
            DataGridSettings customSettings = (DataGridSettings) Proxy.newProxyInstance(
                    DataGridSettings.class.getClassLoader(),
                    new Class<?>[]{DataGridSettings.class},
                    (proxy, method, args) -> "getEffectiveZoneId".equals(method.getName()) ? tokyo : null);
            DataGrid configuredGrid = (DataGrid) Proxy.newProxyInstance(
                    DataGrid.class.getClassLoader(),
                    new Class<?>[]{DataGrid.class},
                    (proxy, method, args) -> "getUserData".equals(method.getName())
                            && args != null && args.length == 1
                            && args[0] == DatabaseDataKeys.DATA_GRID_SETTINGS_KEY ? customSettings : null);
            assertEquals(tokyo, ResultTabs.effectiveZone(configuredGrid), "honors configured DataGridSettings zone");
        });
    }
}
