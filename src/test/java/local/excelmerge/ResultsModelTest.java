package local.excelmerge;

import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static local.excelmerge.TestRunner.assertEquals;
import static local.excelmerge.TestRunner.assertFalse;
import static local.excelmerge.TestRunner.assertTrue;
import static local.excelmerge.TestRunner.test;

final class ResultsModelTest {
    static void runAll() {
        var scopeA = new ResultTabs.Scope("ds1", "ProdDB", "c1", "console_1");
        var scopeB = new ResultTabs.Scope("ds2", "Analytics", "tables:ds2", "表 / 视图");

        test("ResultsModel starts hidden when initialized with empty scopes and auto-selects eligible rows when checked", () -> {
            var e1 = new ExportDialog.RowEntry(null, scopeA, "orders", null, 10, false);
            var e2 = new ExportDialog.RowEntry(null, scopeA, "empty_res", null, 0, false);
            var e3 = new ExportDialog.RowEntry(null, scopeA, "loading", "查询结果仍在加载", 0, false);
            var e4 = new ExportDialog.RowEntry(null, scopeB, "users", null, 25, false);

            var model = new ExportDialog.ResultsModel(List.of(e1, e2, e3, e4), Set.of(), true, false);
            assertEquals(0, model.getRowCount(), "starts with all scopes hidden");
            assertEquals(0, model.selectedCount(), "starts with 0 selected");

            // Checking scopeA auto-selects eligible rows (orders only, since onlyNonEmpty=true skips empty_res and loading has problem)
            model.setVisibleScopes(Set.of(scopeA));
            assertEquals(3, model.getRowCount(), "3 rows shown for scopeA");
            assertEquals(1, model.selectedCount(), "only eligible non-empty row auto-selected");
            assertEquals(Boolean.TRUE, model.getValueAt(0, 0), "orders auto-checked");
            assertEquals(Boolean.FALSE, model.getValueAt(1, 0), "empty skipped");
            assertEquals(Boolean.FALSE, model.getValueAt(2, 0), "problem row unchecked");

            // Manually uncheck orders, then check scopeB -> scopeB auto-checked, orders remains unchecked
            model.setValueAt(false, 0, 0);
            assertEquals(0, model.selectedCount(), "orders manually unchecked");
            model.setVisibleScopes(Set.of(scopeA, scopeB));
            assertEquals(1, model.selectedCount(), "scopeB auto-selected without re-checking manually unchecked orders");

            // Unchecking scopeB clears its selection cleanly (no hidden residual selection)
            model.setVisibleScopes(Set.of(scopeA));
            assertEquals(0, model.hiddenSelectedCount(), "unchecking scope clears selection");
        });

        test("ResultsModel move up/down updates export order and auto sheet numbering", () -> {
            var e1 = new ExportDialog.RowEntry(null, scopeA, "first", null, 5, true);
            var e2 = new ExportDialog.RowEntry(null, scopeA, "second", null, 8, true);
            var e3 = new ExportDialog.RowEntry(null, scopeB, "third", null, 0, false);
            var model = new ExportDialog.ResultsModel(List.of(e1, e2, e3), false, false);

            assertFalse(model.canMove(0, -1), "cannot move first row up");
            assertTrue(model.canMove(1, -1), "can move second row up");
            int newIndex = model.move(1, -1);
            assertEquals(0, newIndex, "moved row index");
            assertEquals("second", model.getValueAt(0, 2), "second is now first");
            assertEquals("first", model.getValueAt(1, 2), "first is now second");
            assertEquals("1", model.getValueAt(0, 4), "renumbered 1");
            assertEquals("2", model.getValueAt(1, 4), "renumbered 2");
        });

        test("ResultsModel tracks hidden selected count when filtered by keyword search", () -> {
            var e1 = new ExportDialog.RowEntry(null, scopeA, "orders", null, 5, true);
            var e2 = new ExportDialog.RowEntry(null, scopeB, "users", null, 12, true);
            var model = new ExportDialog.ResultsModel(List.of(e1, e2), false, false);

            model.setSearchQuery("users");
            assertEquals(1, model.getRowCount(), "keyword matches users");
            assertEquals(1, model.selectedCount(), "1 visible selected");
            assertEquals(1, model.hiddenSelectedCount(), "orders hidden by search");
        });

        test("ResultsModel editing sheet name auto-checks row and shows conflict/sanitization preview", () -> {
            var e1 = new ExportDialog.RowEntry(null, scopeA, "r1", null, 5, false);
            var e2 = new ExportDialog.RowEntry(null, scopeA, "r2", null, 6, true);
            var model = new ExportDialog.ResultsModel(List.of(e1, e2), false, true);

            assertEquals(Boolean.FALSE, model.getValueAt(0, 0), "row 0 initially unchecked");
            model.setValueAt("Query", 0, 4);
            assertEquals(Boolean.TRUE, model.getValueAt(0, 0), "editing sheet name auto-checks row");
            String status = (String) model.getValueAt(0, 5);
            assertTrue(status.contains("Query (2)"), "status warns about Query collision: " + status);

            model.setValueAt("/ 'bad", 1, 4);
            String status2 = (String) model.getValueAt(1, 5);
            assertTrue(status2.contains("bad"), "status shows sanitized sheet name: " + status2);
        });

        test("ExportDialog.fileNameSelectionRange selects filename stem cleanly", () -> {
            String winPath = "C:\\Users\\admin\\Documents\\查询结果_20261127_184729.xlsx";
            int[] r1 = ExportDialog.fileNameSelectionRange(winPath);
            assertEquals("查询结果_20261127_184729", winPath.substring(r1[0], r1[1]), "Windows .xlsx stem");

            String dotted = "D:/exports/my.report.v2.XLSX";
            int[] r2 = ExportDialog.fileNameSelectionRange(dotted);
            assertEquals("my.report.v2", dotted.substring(r2[0], r2[1]), "multi-dot stem preserves dots");

            String noExt = "C:\\Exports\\report";
            int[] r3 = ExportDialog.fileNameSelectionRange(noExt);
            assertEquals("report", noExt.substring(r3[0], r3[1]), "no extension selects full filename");

            assertEquals(null, ExportDialog.fileNameSelectionRange("C:\\Exports\\"), "trailing slash returns null");
            assertEquals(null, ExportDialog.fileNameSelectionRange(""), "empty returns null");
        });

        test("ExportResultsAction.describeError translates Windows IO exceptions cleanly", () -> {
            Path p = Path.of("C:\\Temp\\report.xlsx");
            assertTrue(ExportResultsAction.describeError(new AccessDeniedException(p.toString()), p).contains("Excel"),
                    "AccessDeniedException hint");
            assertTrue(ExportResultsAction.describeError(new FileAlreadyExistsException(p.toString()), p).contains("已存在"),
                    "FileAlreadyExistsException hint");
            assertTrue(ExportResultsAction.describeError(new NoSuchFileException(p.toString()), p).contains("不存在"),
                    "NoSuchFileException hint");
        });
    }
}
