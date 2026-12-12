package local.excelmerge;

import com.intellij.database.datagrid.DataGrid;
import com.intellij.database.editor.DataGridContainer;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.content.Content;

import javax.swing.JLabel;
import javax.swing.JPanel;
import java.lang.reflect.Proxy;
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
        var scopeB = new ResultTabs.Scope("ds2", "Analytics", "c2", "console_2");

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

        test("ResultsModel preserves hidden selected rows on export and numbering when filtered by keyword search", () -> {
            var e1 = new ExportDialog.RowEntry(null, scopeA, "orders", null, 5, true);
            var e2 = new ExportDialog.RowEntry(null, scopeB, "users", null, 12, true);
            var model = new ExportDialog.ResultsModel(List.of(e1, e2), false, false);

            model.setSearchQuery("users");
            assertEquals(1, model.getRowCount(), "keyword matches users");
            assertEquals(1, model.selectedCount(), "1 visible selected");
            assertEquals(1, model.hiddenSelectedCount(), "orders hidden by search");
            assertEquals(2, model.totalSelectedCount(), "2 total selected including hidden");
            assertTrue(model.hasSelection(), "hasSelection includes hidden selected rows");
            assertEquals("2", model.getValueAt(0, 4), "visible row keeps true global sheet number 2");
            var exported = model.selectedResults();
            assertEquals(2, exported.size(), "selectedResults exports both hidden and visible checked rows");
            assertEquals("1", exported.get(0).name(), "first exported sheet name");
            assertEquals("2", exported.get(1).name(), "second exported sheet name");

            model.setSearchQuery("no_match_keyword");
            assertEquals(0, model.getRowCount(), "0 visible rows");
            assertTrue(model.hasSelection(), "export remains enabled when hidden rows are selected");
            assertEquals(2, model.selectedResults().size(), "all checked rows still exported");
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

        test("ScopeFilterPanel.sortDistinctScopes sorts sources and consoles naturally", () -> {
            var s10 = new ResultTabs.Scope("ds1", "db_10", "c1", "console_1");
            var s2c10 = new ResultTabs.Scope("ds2", "db_2", "c10", "console_10");
            var s2c2 = new ResultTabs.Scope("ds2", "db_2", "c2", "console_2");
            var s2c1 = new ResultTabs.Scope("ds2", "db_2", "c1", "console_1");

            var sorted = ScopeFilterPanel.sortDistinctScopes(List.of(s10, s2c10, s2c2, s2c1, s2c2));
            assertEquals(List.of(s2c1, s2c2, s2c10, s10), sorted, "natural order across sources and consoles");

            var filtered = ScopeFilterPanel.filterScopes(sorted, "console_10");
            assertEquals(List.of(s2c10), filtered, "filter by console name");
            assertEquals(List.of(s10), ScopeFilterPanel.filterScopes(sorted, "DB_10"), "filter by source name case-insensitively");
        });

        test("ResultsModel supports switching between sequence and result-title sheet naming", () -> {
            var e1 = new ExportDialog.RowEntry(null, scopeA, "orders", null, 5, true);
            var e2 = new ExportDialog.RowEntry(null, scopeA, "orders", null, 8, true);
            var model = new ExportDialog.ResultsModel(List.of(e1, e2), false, false);

            assertEquals("1", model.getValueAt(0, 4), "default sequence 1");
            assertEquals("2", model.getValueAt(1, 4), "default sequence 2");

            model.setUseResultTitleAsSheetName(true);
            assertEquals("orders", model.getValueAt(0, 4), "uses result title for row 0");
            assertEquals("orders", model.getValueAt(1, 4), "uses result title for row 1");
            assertTrue(((String) model.getValueAt(1, 5)).contains("orders (2)"), "duplicate title preview shown");

            model.setValueAt("自定义表", 0, 4);
            model.setUseResultTitleAsSheetName(false);
            assertEquals("自定义表", model.getValueAt(0, 4), "manual edit preserved when toggling mode");
            assertEquals("2", model.getValueAt(1, 4), "auto row reverts to sequence");
        });

        test("ResultsModel supports multi-row move and drag-drop moveTo", () -> {
            var e1 = new ExportDialog.RowEntry(null, scopeA, "r1", null, 1, true);
            var e2 = new ExportDialog.RowEntry(null, scopeA, "r2", null, 2, true);
            var e3 = new ExportDialog.RowEntry(null, scopeA, "r3", null, 3, true);
            var e4 = new ExportDialog.RowEntry(null, scopeA, "r4", null, 4, true);
            var model = new ExportDialog.ResultsModel(List.of(e1, e2, e3, e4), false, false);

            assertTrue(model.canMove(new int[]{1, 2}, -1), "can move middle rows up");
            int[] movedUp = model.move(new int[]{1, 2}, -1);
            assertEquals(0, movedUp[0], "first moved index");
            assertEquals(1, movedUp[1], "second moved index");
            assertEquals("r2", model.getValueAt(0, 2), "r2 moved to 0");
            assertEquals("r3", model.getValueAt(1, 2), "r3 moved to 1");
            assertEquals("r1", model.getValueAt(2, 2), "r1 shifted to 2");

            int[] dropped = model.moveTo(new int[]{0, 1}, 4);
            assertEquals(2, dropped[0], "dropped block starts at 2");
            assertEquals(3, dropped[1], "dropped block ends at 3");
            assertEquals("r1", model.getValueAt(0, 2), "r1 at 0");
            assertEquals("r4", model.getValueAt(1, 2), "r4 at 1");
            assertEquals("r2", model.getValueAt(2, 2), "r2 at 2");
            assertEquals("r3", model.getValueAt(3, 2), "r3 at 3");
        });

        test("ExportDialog.suggestFileName derives clean filename from single scope", () -> {
            var sqlScope = new ResultTabs.Scope("ds1", "ProdDB", "c1", "月度核对:2026.sql");
            assertEquals("月度核对_2026_20261210_113000.xlsx",
                    ExportDialog.suggestFileName(Set.of(sqlScope), "20261210_113000"),
                    "strips .sql and sanitizes illegal chars");
            assertEquals("console_2_20261210_113000.xlsx",
                    ExportDialog.suggestFileName(Set.of(scopeB), "20261210_113000"),
                    "single console scope uses console name");
            assertEquals("查询结果_20261210_113000.xlsx",
                    ExportDialog.suggestFileName(Set.of(scopeA, scopeB), "20261210_113000"),
                    "multiple scopes fall back to default prefix");
        });

        test("ExportDialog.isReservedWindowsFileName rejects Windows device names", () -> {
            assertTrue(ExportDialog.isReservedWindowsFileName("CON"), "CON");
            assertTrue(ExportDialog.isReservedWindowsFileName("nul.xlsx"), "nul.xlsx");
            assertTrue(ExportDialog.isReservedWindowsFileName("COM1.xlsx"), "COM1.xlsx");
            assertTrue(ExportDialog.isReservedWindowsFileName("lpt9"), "lpt9");
            assertFalse(ExportDialog.isReservedWindowsFileName("console_1.xlsx"), "console_1.xlsx allowed");
            assertFalse(ExportDialog.isReservedWindowsFileName("report.xlsx"), "report.xlsx allowed");
        });

        test("ResultTabs.gridFromComponents locates wrapped DataGrid from preferred child or root container", () -> {
            DataGrid stubGrid = (DataGrid) Proxy.newProxyInstance(
                    DataGrid.class.getClassLoader(),
                    new Class<?>[]{DataGrid.class},
                    (proxy, method, args) -> null);

            final class GridContainerPanel extends JPanel implements DataGridContainer {
                @Override
                public DataGrid getDataGrid() {
                    return stubGrid;
                }
            }

            var outer = new JPanel();
            var inner = new JPanel();
            var gridPanel = new GridContainerPanel();
            var focusChild = new JLabel("cell");
            gridPanel.add(focusChild);
            inner.add(gridPanel);
            outer.add(inner);

            assertEquals(stubGrid, ResultTabs.gridFromComponents(focusChild, null),
                    "finds grid by walking up from preferred focusable component");
            assertEquals(stubGrid, ResultTabs.gridFromComponents(null, outer),
                    "finds grid by traversing wrapped content component hierarchy");

            var logPanel = new JPanel();
            var logText = new JLabel("output");
            logPanel.add(logText);
            assertEquals(null, ResultTabs.gridFromComponents(logText, logPanel),
                    "returns null for non-grid content tabs such as Output logs");
        });

        test("ResultTabs.isConsoleHookup excludes null and non-console table/view hookups", () -> {
            assertFalse(ResultTabs.isConsoleHookup(null), "null hookup excluded");
            assertFalse(ResultTabs.isConsoleHookup("table-hookup"), "non-console hookup excluded");
        });

        test("ResultTabs.isContentAlive keeps detached but undisposed Content from DataGrip 2026.3 Output tool window", () -> {
            Content detached = (Content) Proxy.newProxyInstance(
                    Content.class.getClassLoader(),
                    new Class<?>[]{Content.class},
                    (proxy, method, args) -> {
                        if ("isValid".equals(method.getName())) {
                            return false;
                        }
                        if ("hashCode".equals(method.getName())) {
                            return System.identityHashCode(proxy);
                        }
                        if ("equals".equals(method.getName())) {
                            return proxy == args[0];
                        }
                        if ("toString".equals(method.getName())) {
                            return "DetachedContentStub";
                        }
                        return null;
                    });
            assertFalse(ResultTabs.isContentAlive(null), "null content is not alive");
            assertTrue(ResultTabs.isContentAlive(detached), "detached undisposed content stays alive");
            Disposer.dispose(detached);
            assertFalse(ResultTabs.isContentAlive(detached), "disposed content is excluded");
        });
    }
}
