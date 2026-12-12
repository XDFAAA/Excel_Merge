package local.excelmerge;

import com.intellij.database.datagrid.DataGrid;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.JBSplitter;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.AbstractAction;
import javax.swing.DropMode;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSeparator;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.TransferHandler;
import javax.swing.event.DocumentEvent;
import javax.swing.filechooser.FileSystemView;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

final class ExportDialog extends DialogWrapper {
    private static final Pattern WINDOWS_RESERVED_NAME =
            Pattern.compile("^(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\\..*)?$");
    private final Project project;
    private final ResultsModel model;
    private final JBTable table;
    private final ScopeFilterPanel scopeFilter;
    private final SearchTextField searchField = new SearchTextField(false);
    private final JLabel resultCount = new JLabel();
    private final JButton moveUpButton = new JButton("上移", AllIcons.Actions.MoveUp);
    private final JButton moveDownButton = new JButton("下移", AllIcons.Actions.MoveDown);
    private final TextFieldWithBrowseButton output = new TextFieldWithBrowseButton();
    private final JBCheckBox onlyNonEmptyBox = new JBCheckBox("只导出有数据的查询");
    private final JBCheckBox querySheetBox = new JBCheckBox("将查询输出到单独的工作表");
    private final JBCheckBox useResultTitleBox = new JBCheckBox("用查询结果名作为 Sheet 名");
    private final JBCheckBox revealAfterExportBox = new JBCheckBox("导出后在文件夹中显示");
    private final String initialTimestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
    private boolean userEditedOutputPath;
    private boolean updatingOutputProgrammatically;
    private Path destination;
    private boolean replaceExisting;

    ExportDialog(Project project, List<ResultTabs.Result> results,
                 @Nullable DataGrid focused, @Nullable ResultTabs.Scope activeScope) {
        super(project, false);
        this.project = project;
        boolean initialOnlyNonEmpty = ExportPreferences.onlyNonEmpty();
        boolean initialIncludeQuery = ExportPreferences.includeQuery();
        boolean initialUseResultTitle = ExportPreferences.useResultTitleAsSheetName();
        boolean initialReveal = ExportPreferences.revealAfterExport();
        onlyNonEmptyBox.setSelected(initialOnlyNonEmpty);
        querySheetBox.setSelected(initialIncludeQuery);
        useResultTitleBox.setSelected(initialUseResultTitle);
        revealAfterExportBox.setSelected(initialReveal);

        ResultTabs.Scope focusScope = resolveFocusScope(results, focused, activeScope);
        var entries = results.stream().map(result -> RowEntry.from(result, false)).toList();
        // Default: all data sources and consoles start hidden until checked on the left tree.
        this.model = new ResultsModel(entries, Set.of(), initialOnlyNonEmpty, initialIncludeQuery, initialUseResultTitle);
        this.table = new JBTable(model);
        this.scopeFilter = new ScopeFilterPanel(results, focusScope, this::onVisibleScopesChanged);
        addUiListeners();
        setTitle("导出查询结果到 Excel");
        setOKButtonText("保存 Excel");
        init();
        updateSelectionState();
    }

    private static @Nullable ResultTabs.Scope resolveFocusScope(List<ResultTabs.Result> results,
                                                                @Nullable DataGrid focused,
                                                                @Nullable ResultTabs.Scope activeScope) {
        if (focused != null) {
            for (var result : results) {
                if (result.grid() == focused) {
                    return result.scope();
                }
            }
        }
        return activeScope;
    }

    private void onVisibleScopesChanged(Set<ResultTabs.Scope> scopes) {
        model.setVisibleScopes(scopes);
        if (!userEditedOutputPath) {
            updateSuggestedOutputFileName(scopes);
        }
    }

    private void updateSuggestedOutputFileName(Set<ResultTabs.Scope> scopes) {
        String suggested = suggestFileName(scopes, initialTimestamp);
        Path currentDir;
        try {
            Path current = Path.of(output.getText().strip());
            currentDir = current.getParent() != null ? current.getParent() : resolveInitialDirectory();
        } catch (InvalidPathException exception) {
            currentDir = resolveInitialDirectory();
        }
        setOutputTextProgrammatically(currentDir.resolve(suggested).toString());
    }

    private void setOutputTextProgrammatically(String text) {
        updatingOutputProgrammatically = true;
        try {
            output.setText(text);
        } finally {
            updatingOutputProgrammatically = false;
        }
    }

    static String suggestFileName(Set<ResultTabs.Scope> visibleScopes, String timestamp) {
        String base = "查询结果";
        if (visibleScopes != null && visibleScopes.size() == 1) {
            var scope = visibleScopes.iterator().next();
            String candidate = scope.consoleName();
            if (candidate != null) {
                String stripped = candidate.strip();
                if (stripped.toLowerCase(Locale.ROOT).endsWith(".sql") && stripped.length() > 4) {
                    stripped = stripped.substring(0, stripped.length() - 4).strip();
                }
                String cleaned = sanitizeFileNameBase(stripped);
                if (!cleaned.isEmpty()) {
                    base = cleaned;
                }
            }
        }
        return base + "_" + timestamp + ".xlsx";
    }

    private static String sanitizeFileNameBase(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        var builder = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch < 32 || "<>:\"/\\|?*".indexOf(ch) >= 0) {
                builder.append('_');
            } else {
                builder.append(ch);
            }
        }
        String result = builder.toString().strip();
        while (result.endsWith(".") || result.endsWith(" ")) {
            result = result.substring(0, result.length() - 1);
        }
        if (result.length() > 60) {
            result = result.substring(0, 60).strip();
        }
        return result;
    }

    private void addUiListeners() {
        table.putClientProperty("terminateEditOnFocusLost", true);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.setDragEnabled(true);
        table.setDropMode(DropMode.INSERT_ROWS);
        table.setTransferHandler(new RowReorderTransferHandler());
        table.getEmptyText().setText("请在左侧勾选要导出的数据源或对话");
        table.getColumnModel().getColumn(0).setMaxWidth(JBUI.scale(58));
        table.getColumnModel().getColumn(1).setPreferredWidth(JBUI.scale(166));
        table.getColumnModel().getColumn(2).setPreferredWidth(JBUI.scale(200));
        table.getColumnModel().getColumn(3).setMaxWidth(JBUI.scale(82));
        table.getColumnModel().getColumn(4).setPreferredWidth(JBUI.scale(96));
        table.getColumnModel().getColumn(5).setPreferredWidth(JBUI.scale(170));
        model.addTableModelListener(event -> updateSelectionState());
        table.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) {
                updateMoveButtons();
            }
        });

        moveUpButton.setToolTipText("将选中行上移 (Alt+Up)，支持多选与拖拽排序");
        moveDownButton.setToolTipText("将选中行下移 (Alt+Down)，支持多选与拖拽排序");
        moveUpButton.addActionListener(event -> moveSelectedRows(-1));
        moveDownButton.addActionListener(event -> moveSelectedRows(1));

        var inputMap = table.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        var actionMap = table.getActionMap();
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, InputEvent.ALT_DOWN_MASK), "moveRowUp");
        actionMap.put("moveRowUp", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                moveSelectedRows(-1);
            }
        });
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, InputEvent.ALT_DOWN_MASK), "moveRowDown");
        actionMap.put("moveRowDown", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                moveSelectedRows(1);
            }
        });
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0), "toggleRowSelection");
        actionMap.put("toggleRowSelection", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (table.isEditing()) {
                    return;
                }
                int[] selected = table.getSelectedRows();
                if (selected.length == 0) {
                    return;
                }
                boolean anyUnchecked = false;
                for (int row : selected) {
                    if (model.isCellEditable(row, 0) && !Boolean.TRUE.equals(model.getValueAt(row, 0))) {
                        anyUnchecked = true;
                        break;
                    }
                }
                for (int row : selected) {
                    if (model.isCellEditable(row, 0)) {
                        model.setValueAt(anyUnchecked, row, 0);
                    }
                }
                restoreRowSelection(selected);
            }
        });

        searchField.getTextEditor().getEmptyText().setText("筛选结果 / 数据源 / Sheet 名");
        searchField.setMinimumSize(JBUI.size(240, 28));
        searchField.setPreferredSize(JBUI.size(260, 28));
        searchField.addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent event) {
                model.setSearchQuery(searchField.getText());
            }
        });

        onlyNonEmptyBox.addActionListener(event -> model.setOnlyNonEmpty(onlyNonEmptyBox.isSelected()));
        querySheetBox.addActionListener(event -> model.setIncludeQuery(querySheetBox.isSelected()));
        useResultTitleBox.addActionListener(event -> model.setUseResultTitleAsSheetName(useResultTitleBox.isSelected()));

        Path defaultDirectory = resolveInitialDirectory();
        String defaultName = suggestFileName(Set.of(), initialTimestamp);
        setOutputTextProgrammatically(defaultDirectory.resolve(defaultName).toString());
        output.getTextField().getDocument().addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent event) {
                if (!updatingOutputProgrammatically) {
                    userEditedOutputPath = true;
                }
            }
        });
        Path fallbackDirectory = FileSystemView.getFileSystemView().getDefaultDirectory().toPath();
        output.addActionListener(event -> chooseDestination(fallbackDirectory, defaultName));
        installFileNameSelection(output.getTextField());
    }

    private static void installFileNameSelection(JTextField field) {
        final boolean[] pressedWhileUnfocused = {false};
        field.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                pressedWhileUnfocused[0] = !field.isFocusOwner();
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                if (pressedWhileUnfocused[0]) {
                    pressedWhileUnfocused[0] = false;
                    // Only select filename stem if the user clicked rather than dragging a custom selection.
                    if (field.getSelectionStart() == field.getSelectionEnd()) {
                        selectFileNameStem(field);
                    }
                }
            }
        });
        field.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                if (e.isTemporary()) {
                    return;
                }
                SwingUtilities.invokeLater(() -> {
                    if (!pressedWhileUnfocused[0] && field.isFocusOwner()) {
                        selectFileNameStem(field);
                    }
                });
            }
        });
    }

    private static void selectFileNameStem(JTextField field) {
        int[] range = fileNameSelectionRange(field.getText());
        if (range != null) {
            field.select(range[0], range[1]);
        }
    }

    static int @Nullable [] fileNameSelectionRange(@Nullable String pathText) {
        if (pathText == null || pathText.isEmpty()) {
            return null;
        }
        int lastSep = Math.max(pathText.lastIndexOf('\\'), pathText.lastIndexOf('/'));
        int start = lastSep + 1;
        if (start >= pathText.length()) {
            return null;
        }
        int end = pathText.length();
        String fileName = pathText.substring(start);
        if (fileName.toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
            end -= 5;
        } else {
            int lastDot = fileName.lastIndexOf('.');
            if (lastDot > 0) {
                end = start + lastDot;
            }
        }
        return new int[]{start, Math.max(start, end)};
    }

    private static Path resolveInitialDirectory() {
        Path fallback = FileSystemView.getFileSystemView().getDefaultDirectory().toPath();
        String lastDirectory = ExportPreferences.lastDirectory();
        if (lastDirectory == null || lastDirectory.isBlank()) {
            return fallback;
        }
        try {
            Path remembered = Path.of(lastDirectory.strip());
            if (!remembered.isAbsolute()) {
                return fallback;
            }
            // Avoid blocking EDT on unreachable UNC network shares; verify on save instead.
            if (isNetworkPath(lastDirectory)) {
                return remembered;
            }
            if (Files.isDirectory(remembered)) {
                return remembered;
            }
        } catch (InvalidPathException ignored) {
            return fallback;
        }
        return fallback;
    }

    private static boolean isNetworkPath(String rawPath) {
        String trimmed = rawPath.strip();
        return trimmed.startsWith("\\\\") || trimmed.startsWith("//");
    }

    private void moveSelectedRows(int delta) {
        if (table.isEditing() && !table.getCellEditor().stopCellEditing()) {
            return;
        }
        int[] selected = table.getSelectedRows();
        if (selected.length == 0) {
            return;
        }
        int[] targets = model.move(selected, delta);
        restoreRowSelection(targets);
        if (targets.length > 0) {
            int anchor = delta < 0 ? targets[0] : targets[targets.length - 1];
            if (anchor >= 0 && anchor < table.getRowCount()) {
                table.scrollRectToVisible(table.getCellRect(anchor, 0, true));
            }
        }
        updateMoveButtons();
    }

    private void restoreRowSelection(int[] rows) {
        table.clearSelection();
        for (int row : rows) {
            if (row >= 0 && row < table.getRowCount()) {
                table.addRowSelectionInterval(row, row);
            }
        }
    }

    private void updateMoveButtons() {
        int[] selected = table.getSelectedRows();
        moveUpButton.setEnabled(model.canMove(selected, -1));
        moveDownButton.setEnabled(model.canMove(selected, 1));
    }

    private void updateSelectionState() {
        int visibleSelected = model.selectedCount();
        int hidden = model.hiddenSelectedCount();
        int totalSelected = visibleSelected + hidden;
        String summary = "显示 " + model.getRowCount() + " 条，已选 " + totalSelected + " 条";
        if (hidden > 0) {
            summary += "（其中 " + hidden + " 条被筛选隐藏）";
        }
        resultCount.setText(summary);
        setOKActionEnabled(model.hasSelection());
        updateMoveButtons();
    }

    @Override
    protected @Nullable String getDimensionServiceKey() {
        return ExportPreferences.DIALOG_DIMENSION_KEY;
    }

    @Override
    protected JComponent createCenterPanel() {
        var selectAll = new JButton("全选可导出");
        selectAll.addActionListener(event -> model.setSelected(true));
        var clear = new JButton("清空选择");
        clear.addActionListener(event -> model.setSelected(false));
        var commands = new JPanel(new FlowLayout(FlowLayout.LEADING, JBUI.scale(6), 0));
        commands.add(selectAll);
        commands.add(clear);
        commands.add(moveUpButton);
        commands.add(moveDownButton);

        var rightBar = new JPanel(new FlowLayout(FlowLayout.TRAILING, JBUI.scale(8), 0));
        rightBar.add(searchField);
        rightBar.add(resultCount);

        var resultToolbar = new JPanel(new BorderLayout(JBUI.scale(8), 0));
        resultToolbar.add(commands, BorderLayout.WEST);
        resultToolbar.add(rightBar, BorderLayout.EAST);

        var results = new JPanel(new BorderLayout(0, JBUI.scale(6)));
        results.add(resultToolbar, BorderLayout.NORTH);
        results.add(new JBScrollPane(table), BorderLayout.CENTER);
        results.setMinimumSize(JBUI.size(560, 145));

        var split = new JBSplitter(false, 0.23f, 0.18f, 0.42f);
        split.setAndLoadSplitterProportionKey(ExportPreferences.SPLITTER_PROPORTION_KEY);
        split.setHonorComponentsMinimumSize(true);
        split.setFirstComponent(scopeFilter);
        split.setSecondComponent(results);
        split.setPreferredSize(JBUI.size(1080, 420));

        var options = new JPanel(new FlowLayout(FlowLayout.LEADING, JBUI.scale(10), 0));
        options.add(onlyNonEmptyBox);
        options.add(querySheetBox);
        options.add(useResultTitleBox);
        options.add(revealAfterExportBox);

        var location = new JPanel(new BorderLayout(JBUI.scale(8), 0));
        var label = new JLabel("保存到");
        label.setLabelFor(output.getTextField());
        location.add(label, BorderLayout.WEST);
        location.add(output, BorderLayout.CENTER);

        var footer = new JPanel(new BorderLayout(0, JBUI.scale(8)));
        footer.add(new JSeparator(), BorderLayout.NORTH);
        footer.add(options, BorderLayout.CENTER);
        footer.add(location, BorderLayout.SOUTH);

        var panel = new JPanel(new BorderLayout(0, JBUI.scale(10)));
        panel.add(split, BorderLayout.CENTER);
        panel.add(footer, BorderLayout.SOUTH);
        return panel;
    }

    @Override
    public @Nullable JComponent getPreferredFocusedComponent() {
        return scopeFilter;
    }

    static boolean isReservedWindowsFileName(@Nullable String fileName) {
        if (fileName == null) {
            return false;
        }
        String trimmed = fileName.strip();
        return !trimmed.isEmpty() && WINDOWS_RESERVED_NAME.matcher(trimmed).matches();
    }

    @Override
    protected @Nullable ValidationInfo doValidate() {
        if (!model.hasSelection()) {
            return new ValidationInfo("请选择要导出的查询结果", table);
        }
        try {
            Path path = outputPath();
            if (isReservedWindowsFileName(path.getFileName().toString())) {
                return new ValidationInfo("文件名不能使用 Windows 系统保留名称（如 CON、NUL、COM1）", output.getTextField());
            }
            if (path.getParent() == null || !Files.isDirectory(path.getParent()) || Files.isDirectory(path)) {
                return new ValidationInfo("请选择有效的 Excel 文件位置（父目录须已存在）", output.getTextField());
            }
        } catch (InvalidPathException exception) {
            return new ValidationInfo("请输入有效的文件路径", output.getTextField());
        }
        return null;
    }

    @Override
    protected void doOKAction() {
        if (table.isEditing() && !table.getCellEditor().stopCellEditing()) {
            return;
        }
        if (doValidate() != null) {
            super.doOKAction();
            return;
        }
        destination = outputPath();
        replaceExisting = Files.exists(destination);
        if (replaceExisting && Messages.showYesNoDialog(project,
                "文件 " + destination.getFileName() + " 已经存在。是否覆盖？",
                "覆盖 Excel 文件", "覆盖", "返回", Messages.getQuestionIcon()) != Messages.YES) {
            return;
        }
        super.doOKAction();
    }

    private void chooseDestination(Path fallbackDirectory, String defaultName) {
        Path current;
        try {
            current = outputPath();
        } catch (InvalidPathException exception) {
            current = fallbackDirectory.resolve(defaultName);
        }
        Path parent = current.getParent();
        Path directory = parent != null && Files.isDirectory(parent) ? parent : fallbackDirectory;
        var chooser = FileChooserFactory.getInstance().createSaveFileDialog(
                new FileSaverDescriptor("保存 Excel", "选择导出位置", "xlsx"), getWindow());
        var file = chooser.save(directory, current.getFileName().toString());
        if (file != null) {
            output.setText(file.getFile().getAbsolutePath());
        }
    }

    private Path outputPath() {
        String text = output.getText().strip();
        if (text.isEmpty()) {
            throw new InvalidPathException(text, "Missing output path");
        }
        Path path = Path.of(text);
        if (!path.isAbsolute() || path.getFileName() == null) {
            throw new InvalidPathException(text, "Output path must be an absolute file path");
        }
        if (!path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
            path = path.resolveSibling(path.getFileName() + ".xlsx");
        }
        return path.normalize();
    }

    Path destination() {
        return destination;
    }

    boolean replaceExisting() {
        return replaceExisting;
    }

    boolean includeQuery() {
        return querySheetBox.isSelected();
    }

    boolean useResultTitleAsSheetName() {
        return useResultTitleBox.isSelected();
    }

    boolean onlyNonEmpty() {
        return onlyNonEmptyBox.isSelected();
    }

    boolean revealAfterExport() {
        return revealAfterExportBox.isSelected();
    }

    List<Selection> selectedResults() {
        return model.selectedResults();
    }

    record Selection(ResultTabs.Result result, String name, int expectedRows) {}

    record RowEntry(@Nullable ResultTabs.Result result, ResultTabs.Scope scope, String title,
                    @Nullable String problem, int rowCount, boolean initiallySelected) {
        static RowEntry from(ResultTabs.Result result, boolean selected) {
            String problem = result.problem();
            int count = problem == null ? result.exportRows() : result.loadedRows();
            return new RowEntry(result, result.scope(), result.title(), problem, count, selected);
        }
    }

    static final class ResultsModel extends AbstractTableModel {
        private static final String[] HEADERS = {"导出", "数据源 / 对话", "查询结果", "数据行数", "Sheet 名", "状态"};
        private final List<ResultRow> allRows;
        private List<ResultRow> rows;
        private Set<ResultTabs.Scope> visibleScopes;
        private String searchQuery = "";
        private boolean onlyNonEmpty;
        private boolean includeQuery;
        private boolean useResultTitleAsSheetName;

        ResultsModel(List<RowEntry> entries, boolean onlyNonEmpty, boolean includeQuery) {
            this(entries, allScopesOf(entries), onlyNonEmpty, includeQuery, false);
        }

        ResultsModel(List<RowEntry> entries, Set<ResultTabs.Scope> initialScopes,
                     boolean onlyNonEmpty, boolean includeQuery) {
            this(entries, initialScopes, onlyNonEmpty, includeQuery, false);
        }

        ResultsModel(List<RowEntry> entries, Set<ResultTabs.Scope> initialScopes,
                     boolean onlyNonEmpty, boolean includeQuery, boolean useResultTitleAsSheetName) {
            this.onlyNonEmpty = onlyNonEmpty;
            this.includeQuery = includeQuery;
            this.useResultTitleAsSheetName = useResultTitleAsSheetName;
            this.visibleScopes = Set.copyOf(initialScopes);
            this.allRows = new ArrayList<>(entries.size());
            for (var entry : entries) {
                this.allRows.add(new ResultRow(entry));
            }
            this.rows = filterVisibleRows();
            recomputeResolutions();
        }

        private static Set<ResultTabs.Scope> allScopesOf(List<RowEntry> entries) {
            var scopes = new HashSet<ResultTabs.Scope>();
            for (var entry : entries) {
                scopes.add(entry.scope());
            }
            return scopes;
        }

        boolean hasSelection() {
            return allRows.stream().anyMatch(this::isIncluded);
        }

        int selectedCount() {
            return (int) rows.stream().filter(this::isIncluded).count();
        }

        int totalSelectedCount() {
            return (int) allRows.stream().filter(this::isIncluded).count();
        }

        int hiddenSelectedCount() {
            var visibleSet = new HashSet<>(rows);
            int hidden = 0;
            for (var row : allRows) {
                if (isIncluded(row) && !visibleSet.contains(row)) {
                    hidden++;
                }
            }
            return hidden;
        }

        void setVisibleScopes(Set<ResultTabs.Scope> scopes) {
            var updated = Set.copyOf(scopes);
            if (updated.equals(visibleScopes)) {
                return;
            }
            for (var row : allRows) {
                boolean wasVisible = visibleScopes.contains(row.entry.scope());
                boolean nowVisible = updated.contains(row.entry.scope());
                if (!wasVisible && nowVisible) {
                    // Automatically select eligible results when their data source / console is checked.
                    row.selected = isEligible(row);
                } else if (wasVisible && !nowVisible) {
                    row.selected = false;
                }
            }
            visibleScopes = updated;
            rebuildVisibleRows();
        }

        void setSearchQuery(String query) {
            String normalized = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
            if (!searchQuery.equals(normalized)) {
                searchQuery = normalized;
                rebuildVisibleRows();
            }
        }

        void setOnlyNonEmpty(boolean onlyNonEmpty) {
            if (this.onlyNonEmpty != onlyNonEmpty) {
                this.onlyNonEmpty = onlyNonEmpty;
                recomputeResolutions();
                fireTableDataChanged();
            }
        }

        void setIncludeQuery(boolean includeQuery) {
            if (this.includeQuery != includeQuery) {
                this.includeQuery = includeQuery;
                recomputeResolutions();
                fireTableDataChanged();
            }
        }

        void setUseResultTitleAsSheetName(boolean useResultTitleAsSheetName) {
            if (this.useResultTitleAsSheetName != useResultTitleAsSheetName) {
                this.useResultTitleAsSheetName = useResultTitleAsSheetName;
                recomputeResolutions();
                fireTableDataChanged();
            }
        }

        void setSelected(boolean selected) {
            for (var row : rows) {
                row.selected = selected && isEligible(row);
            }
            recomputeResolutions();
            fireTableDataChanged();
        }

        boolean canMove(int visibleIndex, int delta) {
            int target = visibleIndex + delta;
            return visibleIndex >= 0 && visibleIndex < rows.size() && target >= 0 && target < rows.size();
        }

        boolean canMove(int[] visibleIndices, int delta) {
            if (visibleIndices == null || visibleIndices.length == 0 || delta == 0) {
                return false;
            }
            int[] sorted = visibleIndices.clone();
            Arrays.sort(sorted);
            if (sorted[0] < 0 || sorted[sorted.length - 1] >= rows.size()) {
                return false;
            }
            return delta < 0 ? sorted[0] + delta >= 0 : sorted[sorted.length - 1] + delta < rows.size();
        }

        int move(int visibleIndex, int delta) {
            int[] moved = move(new int[]{visibleIndex}, delta);
            return moved.length == 1 ? moved[0] : visibleIndex;
        }

        int[] move(int[] visibleIndices, int delta) {
            if (!canMove(visibleIndices, delta)) {
                return visibleIndices == null ? new int[0] : visibleIndices.clone();
            }
            int[] sorted = visibleIndices.clone();
            Arrays.sort(sorted);
            int[] updated = new int[sorted.length];
            if (delta < 0) {
                for (int i = 0; i < sorted.length; i++) {
                    int idx = sorted[i];
                    swapVisibleRows(idx, idx - 1);
                    updated[i] = idx - 1;
                }
            } else {
                for (int i = sorted.length - 1; i >= 0; i--) {
                    int idx = sorted[i];
                    swapVisibleRows(idx, idx + 1);
                    updated[i] = idx + 1;
                }
            }
            rebuildVisibleRows();
            return updated;
        }

        int[] moveTo(int[] visibleIndices, int insertVisibleIndex) {
            if (visibleIndices == null || visibleIndices.length == 0 || rows.isEmpty()) {
                return new int[0];
            }
            int[] sorted = Arrays.stream(visibleIndices)
                    .filter(i -> i >= 0 && i < rows.size())
                    .distinct()
                    .sorted()
                    .toArray();
            if (sorted.length == 0) {
                return new int[0];
            }
            int clampedInsert = Math.max(0, Math.min(rows.size(), insertVisibleIndex));
            var movingSet = new HashSet<ResultRow>();
            var movingList = new ArrayList<ResultRow>(sorted.length);
            int beforeCount = 0;
            for (int idx : sorted) {
                ResultRow row = rows.get(idx);
                movingSet.add(row);
                movingList.add(row);
                if (idx < clampedInsert) {
                    beforeCount++;
                }
            }
            var remainingVisible = new ArrayList<ResultRow>(rows.size() - sorted.length);
            for (var row : rows) {
                if (!movingSet.contains(row)) {
                    remainingVisible.add(row);
                }
            }
            int adjustedInsert = Math.max(0, Math.min(remainingVisible.size(), clampedInsert - beforeCount));
            var reorderedVisible = new ArrayList<ResultRow>(rows.size());
            reorderedVisible.addAll(remainingVisible.subList(0, adjustedInsert));
            reorderedVisible.addAll(movingList);
            reorderedVisible.addAll(remainingVisible.subList(adjustedInsert, remainingVisible.size()));

            // Place reordered visible rows back into their exact slots in allRows so hidden rows stay in place.
            var visibleSlotSet = new HashSet<>(rows);
            int nextVisible = 0;
            for (int i = 0; i < allRows.size(); i++) {
                if (visibleSlotSet.contains(allRows.get(i))) {
                    allRows.set(i, reorderedVisible.get(nextVisible++));
                }
            }
            rebuildVisibleRows();
            int[] newSelection = new int[movingList.size()];
            for (int i = 0; i < movingList.size(); i++) {
                newSelection[i] = adjustedInsert + i;
            }
            return newSelection;
        }

        private void swapVisibleRows(int firstVisible, int secondVisible) {
            var current = rows.get(firstVisible);
            var neighbor = rows.get(secondVisible);
            int currentAll = allRows.indexOf(current);
            int neighborAll = allRows.indexOf(neighbor);
            if (currentAll >= 0 && neighborAll >= 0) {
                allRows.set(currentAll, neighbor);
                allRows.set(neighborAll, current);
                rows.set(firstVisible, neighbor);
                rows.set(secondVisible, current);
            }
        }

        private List<ResultRow> filterVisibleRows() {
            var visible = new ArrayList<ResultRow>(allRows.size());
            for (var row : allRows) {
                if (!visibleScopes.contains(row.entry.scope())) {
                    continue;
                }
                if (!matchesSearch(row)) {
                    continue;
                }
                visible.add(row);
            }
            return visible;
        }

        private void rebuildVisibleRows() {
            rows = filterVisibleRows();
            recomputeResolutions();
            fireTableDataChanged();
        }

        private boolean matchesSearch(ResultRow row) {
            if (searchQuery.isEmpty()) {
                return true;
            }
            return row.entry.title().toLowerCase(Locale.ROOT).contains(searchQuery)
                    || row.entry.scope().displayLabel().toLowerCase(Locale.ROOT).contains(searchQuery)
                    || row.sheet.toLowerCase(Locale.ROOT).contains(searchQuery);
        }

        private String defaultSheetName(ResultRow row, int seq) {
            if (useResultTitleAsSheetName && row.entry.title() != null && !row.entry.title().isBlank()) {
                return row.entry.title().strip();
            }
            return Integer.toString(seq);
        }

        private void recomputeResolutions() {
            var usedNames = new HashSet<String>();
            if (includeQuery) {
                usedNames.add(SheetNameRules.QUERY_SHEET.toLowerCase(Locale.ROOT));
            }
            int seq = 0;
            for (var row : allRows) {
                if (isIncluded(row)) {
                    seq++;
                    row.autoSequence = seq;
                    String raw = row.sheet.isEmpty() ? defaultSheetName(row, seq) : row.sheet;
                    row.resolution = SheetNameRules.resolveDetailed(raw, usedNames);
                } else {
                    row.autoSequence = 0;
                    row.resolution = null;
                }
            }
        }

        private boolean isIncluded(ResultRow row) {
            return row.selected && isEligible(row);
        }

        private boolean isEligible(ResultRow row) {
            return row.entry.problem() == null && (!onlyNonEmpty || row.entry.rowCount() > 0);
        }

        List<Selection> selectedResults() {
            var selected = new ArrayList<Selection>();
            for (var row : allRows) {
                if (isIncluded(row)) {
                    String name = row.sheet.isEmpty() ? defaultSheetName(row, selected.size() + 1) : row.sheet;
                    selected.add(new Selection(row.entry.result(), name, row.entry.rowCount()));
                }
            }
            return selected;
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return HEADERS.length;
        }

        @Override
        public String getColumnName(int column) {
            return HEADERS[column];
        }

        @Override
        public Class<?> getColumnClass(int column) {
            return switch (column) {
                case 0 -> Boolean.class;
                case 3 -> Integer.class;
                default -> String.class;
            };
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return isEligible(rows.get(row)) && (column == 0 || column == 4);
        }

        @Override
        public Object getValueAt(int rowIndex, int column) {
            var row = rows.get(rowIndex);
            return switch (column) {
                case 0 -> isIncluded(row);
                case 1 -> row.entry.scope().displayLabel();
                case 2 -> row.entry.title();
                case 3 -> row.entry.rowCount();
                case 4 -> sheetDisplayName(rowIndex, row);
                case 5 -> statusText(row);
                default -> throw new IndexOutOfBoundsException(column);
            };
        }

        private String statusText(ResultRow row) {
            if (row.entry.problem() != null) {
                return row.entry.problem();
            }
            if (!isEligible(row)) {
                return "空结果，已跳过";
            }
            if (isIncluded(row) && row.resolution != null && row.resolution.adjusted()) {
                return "可导出（将保存为 \"" + row.resolution.effectiveName() + "\"）";
            }
            return "可导出";
        }

        private String sheetDisplayName(int rowIndex, ResultRow row) {
            if (!row.sheet.isEmpty() || !isIncluded(row)) {
                return row.sheet;
            }
            if (useResultTitleAsSheetName) {
                return defaultSheetName(row, 1);
            }
            return Integer.toString(row.autoSequence);
        }

        @Override
        public void setValueAt(Object value, int rowIndex, int column) {
            if (!isCellEditable(rowIndex, column)) {
                return;
            }
            var row = rows.get(rowIndex);
            if (column == 0) {
                row.selected = Boolean.TRUE.equals(value);
                recomputeResolutions();
                fireTableDataChanged();
            } else {
                String name = value == null ? "" : value.toString().strip();
                if (!name.equals(sheetDisplayName(rowIndex, row))) {
                    row.sheet = name;
                    if (!name.isEmpty() && !row.selected) {
                        row.selected = true;
                    }
                    recomputeResolutions();
                    fireTableDataChanged();
                }
            }
        }
    }

    private final class RowReorderTransferHandler extends TransferHandler {
        private final DataFlavor rowsFlavor = new DataFlavor(int[].class, "ExcelMergeRows");

        @Override
        public int getSourceActions(JComponent c) {
            return MOVE;
        }

        @Override
        protected @Nullable Transferable createTransferable(JComponent c) {
            if (table.isEditing() && !table.getCellEditor().stopCellEditing()) {
                return null;
            }
            int[] rows = table.getSelectedRows();
            if (rows.length == 0) {
                return null;
            }
            return new Transferable() {
                @Override
                public DataFlavor[] getTransferDataFlavors() {
                    return new DataFlavor[]{rowsFlavor};
                }

                @Override
                public boolean isDataFlavorSupported(DataFlavor flavor) {
                    return rowsFlavor.equals(flavor);
                }

                @Override
                public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
                    if (!rowsFlavor.equals(flavor)) {
                        throw new UnsupportedFlavorException(flavor);
                    }
                    return rows;
                }
            };
        }

        @Override
        public boolean canImport(TransferSupport support) {
            return support.isDrop() && support.isDataFlavorSupported(rowsFlavor);
        }

        @Override
        public boolean importData(TransferSupport support) {
            if (!canImport(support)) {
                return false;
            }
            try {
                int[] sourceRows = (int[]) support.getTransferable().getTransferData(rowsFlavor);
                var dropLocation = (JTable.DropLocation) support.getDropLocation();
                int[] newSelection = model.moveTo(sourceRows, dropLocation.getRow());
                restoreRowSelection(newSelection);
                updateMoveButtons();
                return newSelection.length > 0;
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    static final class ResultRow {
        final RowEntry entry;
        boolean selected;
        String sheet = "";
        int autoSequence;
        @Nullable SheetNameRules.Resolution resolution;

        ResultRow(RowEntry entry) {
            this.entry = entry;
            this.selected = entry.initiallySelected() && entry.problem() == null;
        }
    }
}
