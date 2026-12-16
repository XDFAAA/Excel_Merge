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
import com.intellij.database.run.ReservedCellValue;
import com.intellij.database.run.session.LogView;
import com.intellij.database.run.ui.DataAccessType;
import com.intellij.database.run.ui.grid.GridMainPanel;
import com.intellij.database.settings.DataGridSettings;
import com.intellij.execution.ui.RunnerLayoutUi;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.content.Content;

import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.text.Collator;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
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
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

final class ResultTabs {
    private static final int SNAPSHOT_CHUNK_ROWS = 2_000;
    private static final String LOB_INFO_CLASS_NAME = "com.intellij.database.remote.jdbc.LobInfo";
    private static final Map<Class<?>, Optional<Method>> LOB_TRUNCATED_CACHE = new ConcurrentHashMap<>();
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
                addView(project, views.getClientViewIfAny(client), client, results);
            }
            addView(project, views.getViewIfAny(session), null, results);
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

    static Scope currentOutputScope(Project project) {
        if (project == null || OUTPUT_TOOL_WINDOW_BRIDGE == null) {
            return null;
        }
        DatabaseSessionClientWithFile client = OUTPUT_TOOL_WINDOW_BRIDGE.currentClient(project);
        if (client instanceof JdbcConsole console) {
            return scopeForConsole(console);
        }
        return null;
    }

    private static final OutputToolWindowBridge OUTPUT_TOOL_WINDOW_BRIDGE = OutputToolWindowBridge.resolve();

    private static void addView(Project project, LogView<?> view, DatabaseSessionClientWithFile client, Map<String, Result> results) {
        if (view == null || !view.isValid()) {
            return;
        }
        RunnerLayoutUi layout = view.getUi();
        if (layout != null && !layout.isDisposed()) {
            for (Content content : layout.getContents()) {
                addContent(content, client, results);
            }
        }
        if (OUTPUT_TOOL_WINDOW_BRIDGE != null) {
            for (Content content : OUTPUT_TOOL_WINDOW_BRIDGE.resultContents(project, view)) {
                addContent(content, client, results);
            }
        }
    }

    private record OutputToolWindowBridge(Method isEnabled, Method getInstance,
                                          Method resultContents, Method getCurrentClient) {
        private static final Content[] EMPTY = new Content[0];

        static OutputToolWindowBridge resolve() {
            try {
                Class<?> cls = Class.forName("com.intellij.database.view.output.DatabaseOutputToolWindowService");
                return new OutputToolWindowBridge(
                        cls.getMethod("isEnabled"),
                        cls.getMethod("getInstance", Project.class),
                        cls.getMethod("resultContents", LogView.class),
                        cls.getMethod("getCurrentClient"));
            } catch (ReflectiveOperationException ignored) {
                // Pre-2026.3 DataGrip builds without unified DatabaseOutputToolWindowService.
                return null;
            }
        }

        Content[] resultContents(Project project, LogView<?> view) {
            try {
                if (!Boolean.TRUE.equals(isEnabled.invoke(null))) {
                    return EMPTY;
                }
                Object service = getInstance.invoke(null, project);
                if (service != null && resultContents.invoke(service, view) instanceof Content[] contents) {
                    return contents;
                }
            } catch (ReflectiveOperationException ignored) {
                // Ignore if service is unavailable.
            }
            return EMPTY;
        }

        DatabaseSessionClientWithFile currentClient(Project project) {
            try {
                if (!Boolean.TRUE.equals(isEnabled.invoke(null))) {
                    return null;
                }
                Object service = getInstance.invoke(null, project);
                if (service != null && getCurrentClient.invoke(service) instanceof DatabaseSessionClientWithFile client) {
                    return client;
                }
            } catch (ReflectiveOperationException ignored) {
                // Ignore if service is unavailable.
            }
            return null;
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

    @SuppressWarnings("deprecation")
    private static boolean isDisposed(Disposable disposable) {
        // DataGrid and Content are owned by DataGrip and do not expose their own isDisposed() predicate.
        return Disposer.isDisposed(disposable);
    }

    static boolean isContentAlive(Content content) {
        // DataGrip 2026.3's DatabaseOutputToolWindowService detaches inactive consoles' result tabs
        // via ContentManager.removeContent(content, false), which makes content.isValid() false
        // while keeping the Content and its DataGrid alive until actually closed/disposed.
        return content != null && !isDisposed(content);
    }

    private static void addContent(Content content, DatabaseSessionClientWithFile client, Map<String, Result> results) {
        if (isContentAlive(content)) {
            addGrid(gridFromContent(content), content.getDisplayName(), client, results);
        }
    }

    private static void addGrid(DataGrid grid, String title, DatabaseSessionClientWithFile client, Map<String, Result> results) {
        if (grid == null || isDisposed(grid) || !isConsoleHookup(grid.getDataHookup())) {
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
            if (isDisposed(grid)) {
                return 0;
            }
            return grid.getDataModel(DataAccessType.DATABASE_DATA).getRowCount();
        }

        int exportRows() {
            if (isDisposed(grid)) {
                return 0;
            }
            return grid.getVisibleRowsCount();
        }

        String problem() {
            if (isDisposed(grid)) {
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

        private record SnapshotPlan(List<ModelIndex<GridColumn>> columns, List<ModelIndex<GridRow>> rows,
                                    List<GridColumn> descriptors, List<String> headers,
                                    int initialModelRowCount, ObjectFormatter formatter,
                                    ZoneId temporalZone, QueryRef queryRef) {}

        Snapshot snapshotChunked(String sheetName, boolean includeQuery, int expectedRows,
                                 Consumer<Runnable> edtRunner, Runnable checkCanceled) {
            var planRef = new AtomicReference<SnapshotPlan>();
            var failure = new AtomicReference<RuntimeException>();
            edtRunner.accept(() -> {
                try {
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
                    if (rows.size() != expectedRows) {
                        throw new IllegalArgumentException(title + " 的行数已变化，请重新打开导出窗口");
                    }
                    var descriptors = columns.stream().map(model::getColumn).toList();
                    var headers = descriptors.stream().map(GridColumn::getName).toList();
                    QueryRef queryRef = null;
                    if (includeQuery && grid.getDataHookup() instanceof ConsoleGridDataHookUp hookup) {
                        queryRef = new QueryRef(hookup.getQueryText(), hookup.getSubQueryIndex(), hookup.getSession(), null);
                    }
                    planRef.set(new SnapshotPlan(columns, rows, descriptors, headers,
                            model.getRowCount(), grid.getObjectFormatter(), effectiveZone(grid), queryRef));
                } catch (RuntimeException exception) {
                    failure.set(exception);
                }
            });
            if (failure.get() != null) {
                throw failure.get();
            }

            var plan = planRef.get();
            var cells = new ArrayList<Object[]>(plan.rows().size());
            for (int start = 0; start < plan.rows().size(); start += SNAPSHOT_CHUNK_ROWS) {
                checkCanceled.run();
                int chunkStart = start;
                int chunkEnd = Math.min(plan.rows().size(), start + SNAPSHOT_CHUNK_ROWS);
                edtRunner.accept(() -> {
                    try {
                        if (isDisposed(grid)) {
                            throw new IllegalArgumentException(title + "：结果标签页已关闭");
                        }
                        var model = grid.getDataModel(DataAccessType.DATABASE_DATA);
                        if (model.getRowCount() != plan.initialModelRowCount() || grid.getVisibleRowsCount() != expectedRows) {
                            throw new IllegalArgumentException(title + " 的行数已变化，请重新打开导出窗口");
                        }
                        int colCount = plan.columns().size();
                        for (int r = chunkStart; r < chunkEnd; r++) {
                            ModelIndex<GridRow> row = plan.rows().get(r);
                            var values = new Object[colCount];
                            for (int column = 0; column < colCount; column++) {
                                try {
                                    values[column] = cellValue(model.getValueAt(row, plan.columns().get(column)),
                                            plan.descriptors().get(column), plan.formatter(), plan.temporalZone());
                                } catch (IllegalArgumentException exception) {
                                    throw new IllegalArgumentException(
                                            sheetName + " · 第 " + (r + 1) + " 行 · " + plan.headers().get(column)
                                                    + "：" + exception.getMessage(), exception);
                                }
                            }
                            cells.add(values);
                        }
                    } catch (RuntimeException exception) {
                        failure.set(exception);
                    }
                });
                if (failure.get() != null) {
                    throw failure.get();
                }
            }
            return new Snapshot(sheetName, plan.headers(), cells, scope.displayLabel(), title, plan.queryRef());
        }
    }

    static ZoneId effectiveZone(DataGrid grid) {
        DataGridSettings settings = grid == null ? null : grid.getUserData(DatabaseDataKeys.DATA_GRID_SETTINGS_KEY);
        ZoneId configured = settings == null ? null : settings.getEffectiveZoneId();
        return configured != null ? configured : ZoneOffset.UTC;
    }

    static Object normalizeTemporal(Object value) {
        return normalizeTemporal(value, ZoneOffset.UTC);
    }

    static Object normalizeTemporal(Object value, ZoneId zone) {
        if (value instanceof LocalDate date && !date.isBefore(WorkbookWriter.MIN_EXCEL_DATE)) {
            return new WorkbookWriter.ExcelDate(date);
        }
        if (value instanceof java.sql.Date sqlDate) {
            LocalDate date = Instant.ofEpochMilli(sqlDate.getTime()).atZone(zone).toLocalDate();
            if (!date.isBefore(WorkbookWriter.MIN_EXCEL_DATE)) {
                return new WorkbookWriter.ExcelDate(date);
            }
            return null;
        }
        if (value instanceof LocalDateTime dateTime) {
            return toExcelDateTime(dateTime);
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return toExcelDateTime(LocalDateTime.ofInstant(timestamp.toInstant(), zone));
        }
        if (value instanceof java.util.Date utilDate && !(value instanceof java.sql.Time)) {
            return toExcelDateTime(LocalDateTime.ofInstant(Instant.ofEpochMilli(utilDate.getTime()), zone));
        }
        if (value instanceof OffsetDateTime offsetDateTime) {
            return toExcelDateTime(offsetDateTime.atZoneSameInstant(zone).toLocalDateTime());
        }
        if (value instanceof ZonedDateTime zonedDateTime) {
            return toExcelDateTime(zonedDateTime.withZoneSameInstant(zone).toLocalDateTime());
        }
        if (value instanceof Instant instant) {
            return toExcelDateTime(LocalDateTime.ofInstant(instant, zone));
        }
        return null;
    }

    private static Object toExcelDateTime(LocalDateTime dateTime) {
        if (dateTime.toLocalDate().isBefore(WorkbookWriter.MIN_EXCEL_DATE)) {
            return null;
        }
        return new WorkbookWriter.ExcelDateTime(dateTime, dateTime.getNano() != 0);
    }

    static boolean isTruncatedLob(Object value) {
        if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean) {
            return false;
        }
        Optional<Method> method = LOB_TRUNCATED_CACHE.computeIfAbsent(value.getClass(), ResultTabs::findLobTruncatedMethod);
        if (method.isEmpty()) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(method.get().invoke(value));
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    private static Optional<Method> findLobTruncatedMethod(Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (LOB_INFO_CLASS_NAME.equals(current.getName())) {
                try {
                    return Optional.of(current.getMethod("isTruncated"));
                } catch (NoSuchMethodException ignored) {
                    return Optional.empty();
                }
            }
        }
        return Optional.empty();
    }

    static Object cellValue(Object value, GridColumn column, ObjectFormatter formatter) {
        return cellValue(value, column, formatter, ZoneOffset.UTC);
    }

    static Object cellValue(Object value, GridColumn column, ObjectFormatter formatter, ZoneId zone) {
        if (value == null || value == ReservedCellValue.UNSET || value == ReservedCellValue.NULL) {
            return null;
        }
        if (value instanceof java.sql.Blob || value instanceof java.sql.Clob || isTruncatedLob(value)) {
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
        if (value instanceof Float f) {
            if (WorkbookWriter.canUseExcelNumber(f)) {
                return new WorkbookWriter.ExcelNumber(Double.parseDouble(Float.toString(f)));
            }
            return formatter.objectToString(value, column, XLSX_FORMAT);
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
        Object temporal = value instanceof java.sql.Date
                ? normalizeTemporal(value, ZoneOffset.UTC)
                : normalizeTemporal(value, zone);
        if (temporal != null) {
            return temporal;
        }
        return formatter.objectToString(value, column, XLSX_FORMAT);
    }
}
