package local.excelmerge;

import com.intellij.database.DatabaseDataKeys;
import com.intellij.database.console.JdbcConsole;
import com.intellij.database.console.JdbcConsoleProvider;
import com.intellij.database.console.client.DatabaseSessionClientWithFile;
import com.intellij.database.console.session.DatabaseSession;
import com.intellij.database.console.session.DatabaseSessionManager;
import com.intellij.database.console.session.DatabaseSessionViewService;
import com.intellij.database.console.session.SessionsUtil;
import com.intellij.database.datagrid.ConsoleGridDataHookUp;
import com.intellij.database.datagrid.DataGrid;
import com.intellij.database.datagrid.GridColumn;
import com.intellij.database.datagrid.GridRow;
import com.intellij.database.datagrid.ModelIndex;
import com.intellij.database.editor.DataGridContainer;
import com.intellij.database.extractors.DatabaseObjectFormatterConfig;
import com.intellij.database.extractors.ObjectFormatter;
import com.intellij.database.extractors.ObjectFormatterMode;
import com.intellij.database.remote.jdbc.LobInfo;
import com.intellij.database.run.ReservedCellValue;
import com.intellij.database.run.session.LogView;
import com.intellij.database.run.ui.DataAccessType;
import com.intellij.database.run.ui.grid.GridMainPanel;
import com.intellij.execution.ui.RunnerLayoutUi;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.content.Content;

import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.text.Collator;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

final class ResultTabs {
    private static final DatabaseObjectFormatterConfig XLSX_FORMAT =
            new DatabaseObjectFormatterConfig(ObjectFormatterMode.DEFAULT);
    private static final ThreadLocal<Collator> NATURAL_COLLATOR = ThreadLocal.withInitial(() -> {
        Collator collator = Collator.getInstance(Locale.CHINA);
        collator.setStrength(Collator.SECONDARY);
        return collator;
    });

    static final Comparator<Scope> SCOPE_COMPARATOR = (a, b) -> {
        if (a == b) {
            return 0;
        }
        int bySourceName = compareNatural(a.sourceName(), b.sourceName());
        if (bySourceName != 0) {
            return bySourceName;
        }
        int bySourceId = a.sourceId().compareTo(b.sourceId());
        if (bySourceId != 0) {
            return bySourceId;
        }
        int byTableGroup = Boolean.compare(a.isTableGroup(), b.isTableGroup());
        if (byTableGroup != 0) {
            return byTableGroup;
        }
        int byConsoleName = compareNatural(a.consoleName(), b.consoleName());
        if (byConsoleName != 0) {
            return byConsoleName;
        }
        return a.consoleId().compareTo(b.consoleId());
    };

    private ResultTabs() {}

    static List<Result> find(Project project, DataGrid focused) {
        Map<String, Result> results = new LinkedHashMap<>();
        Set<JdbcConsole> visitedConsoles = Collections.newSetFromMap(new IdentityHashMap<>());
        for (JdbcConsole console : JdbcConsole.getActiveConsoles(project)) {
            addConsole(console, visitedConsoles, results);
        }
        var editorManager = FileEditorManager.getInstance(project);
        for (var openFile : editorManager.getOpenFiles()) {
            addConsole(JdbcConsoleProvider.getValidConsole(project, openFile), visitedConsoles, results);
        }
        var views = DatabaseSessionViewService.getInstance();
        for (var session : DatabaseSessionManager.getSessions(project)) {
            for (DatabaseSessionClientWithFile client : session.getClientsWithFile()) {
                if (client instanceof JdbcConsole console) {
                    addConsole(console, visitedConsoles, results);
                }
                addView(views.getClientViewIfAny(client), client, results);
            }
            addView(views.getViewIfAny(session), null, results);
        }
        for (var editor : editorManager.getAllEditors()) {
            var grid = editor instanceof DataGridContainer container
                    ? container.getDataGrid() : editor.getUserData(DatabaseDataKeys.GRID_KEY);
            var file = editor.getFile();
            String title = file != null && !file.getName().isBlank() ? file.getName() : editor.getName();
            addGrid(grid, title, null, results);
        }
        addGrid(focused, null, null, results);
        var sorted = new ArrayList<>(results.values());
        sorted.sort(Comparator.comparing(Result::scope, SCOPE_COMPARATOR));
        return List.copyOf(sorted);
    }

    private static void addConsole(JdbcConsole console, Set<JdbcConsole> visitedConsoles, Map<String, Result> results) {
        if (console == null || !console.isValid() || !visitedConsoles.add(console)) {
            return;
        }
        for (Content content : console.getContents()) {
            addContent(content, console, results);
        }
    }

    static int compareNatural(String left, String right) {
        String a = left == null ? "" : left;
        String b = right == null ? "" : right;
        if (a.equals(b)) {
            return 0;
        }
        Collator collator = NATURAL_COLLATOR.get();
        int ia = 0;
        int ib = 0;
        int lenA = a.length();
        int lenB = b.length();
        while (ia < lenA && ib < lenB) {
            boolean digitA = isAsciiDigit(a.charAt(ia));
            boolean digitB = isAsciiDigit(b.charAt(ib));
            if (digitA && digitB) {
                int endA = scanDigits(a, ia);
                int endB = scanDigits(b, ib);
                int cmp = compareUnsignedNumbers(a, ia, endA, b, ib, endB);
                if (cmp != 0) {
                    return cmp;
                }
                ia = endA;
                ib = endB;
            } else {
                int endA = digitA ? scanDigits(a, ia) : scanNonDigits(a, ia);
                int endB = digitB ? scanDigits(b, ib) : scanNonDigits(b, ib);
                int cmp = collator.compare(a.substring(ia, endA), b.substring(ib, endB));
                if (cmp != 0) {
                    return cmp;
                }
                ia = endA;
                ib = endB;
            }
        }
        if (ia != lenA || ib != lenB) {
            return Integer.compare(lenA - ia, lenB - ib);
        }
        return a.compareTo(b);
    }

    private static boolean isAsciiDigit(char ch) {
        return ch >= '0' && ch <= '9';
    }

    private static int scanDigits(String text, int start) {
        int i = start;
        while (i < text.length() && isAsciiDigit(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int scanNonDigits(String text, int start) {
        int i = start;
        while (i < text.length() && !isAsciiDigit(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int compareUnsignedNumbers(String a, int startA, int endA, String b, int startB, int endB) {
        int nzA = startA;
        while (nzA < endA && a.charAt(nzA) == '0') {
            nzA++;
        }
        int nzB = startB;
        while (nzB < endB && b.charAt(nzB) == '0') {
            nzB++;
        }
        int sigLenA = endA - nzA;
        int sigLenB = endB - nzB;
        if (sigLenA != sigLenB) {
            return Integer.compare(sigLenA, sigLenB);
        }
        for (int i = 0; i < sigLenA; i++) {
            int cmp = Character.compare(a.charAt(nzA + i), b.charAt(nzB + i));
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    static Scope scopeForConsole(JdbcConsole console) {
        if (console == null) {
            return null;
        }
        var session = console.getSession();
        var dataSource = console.getDataSource();
        if (dataSource == null && session != null) {
            dataSource = session.getConnectionPoint().getDataSource();
        }
        String sessionKey = session != null ? "session:" + session.getId()
                : (dataSource != null ? "ds:" + dataSource.getUniqueId() : "console");
        String sessionName = session != null ? Objects.requireNonNullElse(session.getTitle(), "查询会话") : "查询会话";
        var file = console.getVirtualFile();
        return new Scope(
                dataSource == null ? sessionKey : dataSource.getUniqueId(),
                dataSource == null ? sessionName : dataSource.getName(),
                file == null ? sessionKey : file.getUrl(),
                file == null ? sessionName : SessionsUtil.getClientTitle(file));
    }

    private static void addView(LogView<?> view, DatabaseSessionClientWithFile client, Map<String, Result> results) {
        RunnerLayoutUi layout = view != null && view.isValid() ? view.getUi() : null;
        if (layout != null && !layout.isDisposed()) {
            for (Content content : layout.getContents()) {
                addContent(content, client, results);
            }
        }
    }

    private static final Method CONTENT_GRID_GETTER = resolveContentGridGetter();

    private static Method resolveContentGridGetter() {
        for (String className : List.of(
                "com.intellij.database.grid.impl.ScriptingClientDataConsumerImpl",
                "com.intellij.database.run.ScriptingClientDataConsumer")) {
            try {
                Class<?> cls = Class.forName(className);
                return cls.getMethod("getDataGrid", Content.class);
            } catch (ReflectiveOperationException ignored) {
                // Try next DataGrip version location.
            }
        }
        return null;
    }

    static DataGrid gridFromComponents(Component preferred, Component root) {
        for (Component current = preferred; current != null; current = current.getParent()) {
            DataGrid grid = directGrid(current);
            if (grid != null) {
                return grid;
            }
        }
        if (root == null) {
            return null;
        }
        var queue = new ArrayDeque<Component>();
        queue.add(root);
        while (!queue.isEmpty()) {
            Component current = queue.poll();
            DataGrid grid = directGrid(current);
            if (grid != null) {
                return grid;
            }
            if (current instanceof Container container) {
                for (Component child : container.getComponents()) {
                    if (child != null) {
                        queue.add(child);
                    }
                }
            }
        }
        return null;
    }

    private static DataGrid directGrid(Component component) {
        if (component instanceof GridMainPanel panel) {
            return panel.getGrid();
        }
        if (component instanceof DataGridContainer container) {
            return container.getDataGrid();
        }
        return null;
    }

    private static DataGrid gridFromContent(Content content) {
        DataGrid fromComponents = gridFromComponents(content.getPreferredFocusableComponent(), content.getComponent());
        if (fromComponents != null) {
            return fromComponents;
        }
        DataGrid fromUserData = content.getUserData(DatabaseDataKeys.GRID_KEY);
        if (fromUserData != null) {
            return fromUserData;
        }
        if (CONTENT_GRID_GETTER != null) {
            try {
                if (CONTENT_GRID_GETTER.invoke(null, content) instanceof DataGrid grid) {
                    return grid;
                }
            } catch (ReflectiveOperationException ignored) {
                // Ignore reflective fallback failures on modular DataGrip builds.
            }
        }
        return null;
    }

    static boolean isConsoleHookup(Object hookup) {
        return hookup instanceof ConsoleGridDataHookUp;
    }

    private static void addContent(Content content, DatabaseSessionClientWithFile client, Map<String, Result> results) {
        if (content.isValid()) {
            addGrid(gridFromContent(content), content.getDisplayName(), client, results);
        }
    }

    private static void addGrid(DataGrid grid, String title, DatabaseSessionClientWithFile client, Map<String, Result> results) {
        if (grid == null || Disposer.isDisposed(grid) || !isConsoleHookup(grid.getDataHookup())) {
            return;
        }
        var hookup = (ConsoleGridDataHookUp) grid.getDataHookup();
        var session = hookup.getSession();
        var dbDataSource = hookup.getDataSource();
        var localSource = session != null ? session.getConnectionPoint().getDataSource() : null;
        if (session == null && dbDataSource == null) {
            return;
        }
        String ownerId = session != null ? Long.toString(session.getId()) : dbDataSource.getUniqueId();
        String gridKey = ownerId + ":" + grid.getUniqueId();
        if (results.containsKey(gridKey)) {
            return;
        }
        var databaseTable = hookup.getDatabaseTable();
        if (title == null || title.isBlank()) {
            title = grid.getDisplayName();
        }
        if ((title == null || title.isBlank()) && databaseTable != null) {
            title = databaseTable.getName();
        }
        if (title == null || title.isBlank()) {
            title = "查询结果";
        }
        var sessionName = session != null ? Objects.requireNonNullElse(session.getTitle(), "查询会话") : "查询会话";
        if (client == null && session != null) {
            for (var candidate : session.getClientsWithFile()) {
                if (candidate instanceof JdbcConsole console && hookup.isChildOf(console)) {
                    client = candidate;
                    break;
                }
            }
        }
        String sessionKey = "session:" + ownerId;
        String sourceId = localSource != null ? localSource.getUniqueId()
                : (dbDataSource != null ? dbDataSource.getUniqueId() : sessionKey);
        String sourceName = localSource != null ? localSource.getName()
                : (dbDataSource != null ? dbDataSource.getName() : sessionName);

        var file = client == null ? null : client.getVirtualFile();
        String consoleId = file == null ? sessionKey : file.getUrl();
        String consoleName = file == null ? sessionName : SessionsUtil.getClientTitle(file);
        var scope = new Scope(sourceId, sourceName, consoleId, consoleName);
        results.put(gridKey, new Result(grid, scope, title));
    }

    record Scope(String sourceId, String sourceName, String consoleId, String consoleName) {
        boolean isTableGroup() {
            return consoleId.startsWith("tables:");
        }

        String displayLabel() {
            return sourceName.equals(consoleName) ? sourceName : sourceName + " / " + consoleName;
        }
    }

    record QueryRef(String sql, int subQueryIndex, DatabaseSession session, String fallbackText) {
        String resolve() {
            if (sql != null && !sql.isBlank() && session != null) {
                String resolved = ResultQuery.find(sql, subQueryIndex, session);
                if (resolved != null && !resolved.isBlank()) {
                    return resolved;
                }
            }
            return fallbackText;
        }
    }

    record Snapshot(String sheetName, List<String> headers, List<Object[]> rows,
                    String sourceLabel, String resultTitle, QueryRef queryRef) {
        WorkbookWriter.Sheet toWorkbookSheet(boolean includeQuery) {
            String query = includeQuery && queryRef != null ? queryRef.resolve() : null;
            return new WorkbookWriter.Sheet(sheetName, headers, rows, query, sourceLabel, resultTitle);
        }
    }

    record Result(DataGrid grid, Scope scope, String title) {
        int loadedRows() {
            if (Disposer.isDisposed(grid)) {
                return 0;
            }
            return grid.getDataModel(DataAccessType.DATABASE_DATA).getRowCount();
        }

        int exportRows() {
            if (Disposer.isDisposed(grid)) {
                return 0;
            }
            return grid.getVisibleRowsCount();
        }

        String problem() {
            if (Disposer.isDisposed(grid)) {
                return "结果标签页已关闭";
            }
            var hookup = grid.getDataHookup();
            var model = grid.getDataModel(DataAccessType.DATABASE_DATA);
            if (!grid.isReady() || hookup.getBusyCount() > 0 || model.isUpdatingNow()) {
                return "查询结果仍在加载";
            }
            if (grid.isEditing() || grid.getDataSupport().hasPendingChanges()) {
                return "结果有未提交的修改";
            }
            if (model.getColumnCount() == 0 || grid.getVisibleColumns().size() == 0) {
                return "没有可导出的可见列";
            }
            var page = hookup.getPageModel();
            if (!page.isFirstPage() || !page.isLastPage()
                    || (page.isTotalRowCountPrecise() && page.getTotalRowCount() > model.getRowCount())) {
                return "结果分页或尚未完整加载";
            }
            return null;
        }

        Snapshot snapshot(String sheetName, boolean includeQuery) {
            var problem = problem();
            if (problem != null) {
                throw new IllegalArgumentException(title + "：" + problem);
            }
            var model = grid.getDataModel(DataAccessType.DATABASE_DATA);
            var indexConverter = grid.getRawIndexConverter();
            var columnOrder = indexConverter.column2View();
            var rowOrder = indexConverter.row2View();
            var columns = Arrays.stream(grid.getVisibleColumns().asArray()).boxed()
                    .filter(index -> columnOrder.applyAsInt(index) >= 0)
                    .sorted(Comparator.comparingInt(columnOrder::applyAsInt))
                    .map(index -> ModelIndex.forColumn(model, index))
                    .toList();
            var rows = Arrays.stream(grid.getVisibleRows().asArray()).boxed()
                    .filter(index -> rowOrder.applyAsInt(index) >= 0)
                    .sorted(Comparator.comparingInt(rowOrder::applyAsInt))
                    .map(index -> ModelIndex.forRow(model, index))
                    .toList();
            var descriptors = columns.stream().map(model::getColumn).toList();
            var headers = descriptors.stream().map(GridColumn::getName).toList();
            var formatter = grid.getObjectFormatter();
            var cells = new ArrayList<Object[]>(rows.size());
            for (ModelIndex<GridRow> row : rows) {
                var values = new Object[columns.size()];
                for (int column = 0; column < columns.size(); column++) {
                    try {
                        values[column] = cellValue(model.getValueAt(row, columns.get(column)), descriptors.get(column), formatter);
                    } catch (IllegalArgumentException exception) {
                        throw new IllegalArgumentException(
                                sheetName + " · 第 " + (cells.size() + 1) + " 行 · " + headers.get(column)
                                        + "：" + exception.getMessage(), exception);
                    }
                }
                cells.add(values);
            }
            QueryRef queryRef = null;
            if (includeQuery && grid.getDataHookup() instanceof ConsoleGridDataHookUp hookup) {
                queryRef = new QueryRef(hookup.getQueryText(), hookup.getSubQueryIndex(), hookup.getSession(), null);
            }
            return new Snapshot(sheetName, headers, cells, scope.displayLabel(), title, queryRef);
        }
    }

    static Object normalizeTemporal(Object value) {
        if (value instanceof LocalDate date && !date.isBefore(WorkbookWriter.MIN_EXCEL_DATE)) {
            return new WorkbookWriter.ExcelDate(date);
        }
        if (value instanceof java.sql.Date sqlDate) {
            LocalDate date = sqlDate.toLocalDate();
            if (!date.isBefore(WorkbookWriter.MIN_EXCEL_DATE)) {
                return new WorkbookWriter.ExcelDate(date);
            }
            return null;
        }
        if (value instanceof LocalDateTime dateTime && !dateTime.toLocalDate().isBefore(WorkbookWriter.MIN_EXCEL_DATE)) {
            return new WorkbookWriter.ExcelDateTime(dateTime, dateTime.getNano() != 0);
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            LocalDateTime dateTime = timestamp.toLocalDateTime();
            if (!dateTime.toLocalDate().isBefore(WorkbookWriter.MIN_EXCEL_DATE)) {
                return new WorkbookWriter.ExcelDateTime(dateTime, dateTime.getNano() != 0);
            }
            return null;
        }
        return null;
    }

    private static Object cellValue(Object value, GridColumn column, ObjectFormatter formatter) {
        if (value == null || value == ReservedCellValue.UNSET || value == ReservedCellValue.NULL) {
            return null;
        }
        if ((value instanceof LobInfo<?> lob && lob.isTruncated())
                || value instanceof java.sql.Blob || value instanceof java.sql.Clob) {
            throw new IllegalArgumentException("大字段尚未完整加载");
        }
        if (value instanceof Boolean || value instanceof Byte || value instanceof Short || value instanceof Integer) {
            return value;
        }
        if (value instanceof Long numeric) {
            if (WorkbookWriter.canUseExcelNumber(numeric)) {
                return numeric;
            }
            return new WorkbookWriter.OverflowNumber(Long.toString(numeric));
        }
        if (value instanceof Number number) {
            if (WorkbookWriter.canUseExcelNumber(number)) {
                if (number instanceof BigDecimal decimal) {
                    var stripped = decimal.stripTrailingZeros();
                    if (stripped.scale() <= 0) {
                        return new WorkbookWriter.ExcelNumber(number.doubleValue(), true, stripped.longValueExact());
                    }
                }
                return new WorkbookWriter.ExcelNumber(number.doubleValue());
            }
            if (Double.isFinite(number.doubleValue())) {
                String plain = number instanceof BigDecimal decimal
                        ? decimal.toPlainString()
                        : formatter.objectToString(value, column, XLSX_FORMAT);
                return new WorkbookWriter.OverflowNumber(plain);
            }
            return formatter.objectToString(value, column, XLSX_FORMAT);
        }
        Object temporal = normalizeTemporal(value);
        if (temporal != null) {
            return temporal;
        }
        return formatter.objectToString(value, column, XLSX_FORMAT);
    }
}
