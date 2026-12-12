package local.excelmerge;

import com.intellij.icons.AllIcons;
import com.intellij.ui.CheckboxTree;
import com.intellij.ui.CheckboxTreeBase;
import com.intellij.ui.CheckboxTreeListener;
import com.intellij.ui.CheckedTreeNode;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

final class ScopeFilterPanel extends JPanel {
    private final List<ResultTabs.Scope> allScopes;
    private final Map<String, Integer> sourceCounts;
    private final Map<String, Integer> visibleSourceCounts = new HashMap<>();
    private final Map<ResultTabs.Scope, Integer> scopeCounts;
    private final @Nullable ResultTabs.Scope focusScope;
    private final Consumer<Set<ResultTabs.Scope>> filterChanged;
    private final Set<ResultTabs.Scope> checkedScopes = new HashSet<>();
    private final CheckedTreeNode root = new CheckedTreeNode();
    private final CheckboxTree tree;
    private final SearchTextField searchField = new SearchTextField(false);
    private boolean rebuilding;
    private boolean refreshPending;

    ScopeFilterPanel(List<ResultTabs.Result> results, @Nullable ResultTabs.Scope focusScope,
                     Consumer<Set<ResultTabs.Scope>> filterChanged) {
        super(new BorderLayout(0, JBUI.scale(6)));
        this.sourceCounts = countBySource(results);
        this.scopeCounts = countByScope(results);
        this.allScopes = sortDistinctScopes(results.stream().map(ResultTabs.Result::scope).toList());
        this.focusScope = focusScope != null && this.allScopes.contains(focusScope) ? focusScope : null;
        this.filterChanged = filterChanged;

        this.root.setChecked(false);
        this.tree = new CheckboxTree(new ScopeRenderer(), root, CheckboxTreeBase.CheckPolicy.PROPAGATE_EVERYTHING_POLICY);
        this.tree.setRootVisible(false);
        this.tree.setShowsRootHandles(true);
        this.tree.getAccessibleContext().setAccessibleName("数据源与对话");
        this.tree.addCheckboxTreeListener(new CheckboxTreeListener() {
            @Override
            public void nodeStateChanged(CheckedTreeNode node) {
                if (rebuilding) {
                    return;
                }
                syncCheckedScopesFromVisibleTree();
                scheduleNotify();
            }
        });

        rebuildTree("", true);

        var title = new JLabel("显示的数据源 / 对话");
        title.setLabelFor(tree);

        var expandAll = createIconButton(AllIcons.Actions.Expandall, "展开全部");
        expandAll.addActionListener(event -> expandAllRows());
        var collapseAll = createIconButton(AllIcons.Actions.Collapseall, "折叠全部");
        collapseAll.addActionListener(event -> collapseAllRows());
        var treeTools = new JPanel(new FlowLayout(FlowLayout.TRAILING, JBUI.scale(2), 0));
        treeTools.add(expandAll);
        treeTools.add(collapseAll);

        var titleBar = new JPanel(new BorderLayout(JBUI.scale(4), 0));
        titleBar.add(title, BorderLayout.WEST);
        titleBar.add(treeTools, BorderLayout.EAST);

        searchField.getTextEditor().getEmptyText().setText("筛选数据源 / 对话");
        searchField.addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent event) {
                rebuildTree(searchField.getText(), false);
            }
        });

        var header = new JPanel(new BorderLayout(0, JBUI.scale(4)));
        header.add(titleBar, BorderLayout.NORTH);
        header.add(searchField, BorderLayout.SOUTH);

        var showAll = new JButton("全显示");
        showAll.addActionListener(event -> {
            checkedScopes.addAll(allScopes);
            rebuildTree(searchField.getText(), false);
            scheduleNotify();
        });
        var hideAll = new JButton("全部隐藏");
        hideAll.addActionListener(event -> {
            checkedScopes.clear();
            rebuildTree(searchField.getText(), false);
            scheduleNotify();
        });
        var actions = new JPanel(new FlowLayout(FlowLayout.LEADING, JBUI.scale(4), 0));
        actions.add(showAll);
        actions.add(hideAll);

        var footer = new JPanel(new BorderLayout(0, JBUI.scale(4)));
        footer.add(actions, BorderLayout.NORTH);
        if (this.focusScope != null) {
            var focusOnly = new JButton("仅当前对话");
            focusOnly.setToolTipText("只显示并勾选当前焦点所在对话：" + this.focusScope.displayLabel());
            focusOnly.addActionListener(event -> selectOnlyScope(this.focusScope));
            var focusBar = new JPanel(new FlowLayout(FlowLayout.LEADING, JBUI.scale(4), 0));
            focusBar.add(focusOnly);
            footer.add(focusBar, BorderLayout.SOUTH);
        }

        add(header, BorderLayout.NORTH);
        add(new JBScrollPane(tree), BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);
        setMinimumSize(JBUI.size(200, 140));
    }

    static List<ResultTabs.Scope> sortDistinctScopes(List<ResultTabs.Scope> scopes) {
        return scopes.stream()
                .distinct()
                .sorted(ResultTabs.SCOPE_COMPARATOR)
                .toList();
    }

    static List<ResultTabs.Scope> filterScopes(List<ResultTabs.Scope> sortedScopes, @Nullable String query) {
        String normalized = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return sortedScopes;
        }
        return sortedScopes.stream()
                .filter(scope -> scope.sourceName().toLowerCase(Locale.ROOT).contains(normalized)
                        || scope.consoleName().toLowerCase(Locale.ROOT).contains(normalized))
                .toList();
    }

    private static Map<String, Integer> countBySource(List<ResultTabs.Result> results) {
        var counts = new HashMap<String, Integer>();
        for (var result : results) {
            counts.merge(result.scope().sourceId(), 1, Integer::sum);
        }
        return counts;
    }

    private static Map<ResultTabs.Scope, Integer> countByScope(List<ResultTabs.Result> results) {
        var counts = new HashMap<ResultTabs.Scope, Integer>();
        for (var result : results) {
            counts.merge(result.scope(), 1, Integer::sum);
        }
        return counts;
    }

    private static JButton createIconButton(javax.swing.Icon icon, String tooltip) {
        var button = new JButton(icon);
        button.setToolTipText(tooltip);
        button.setFocusable(false);
        button.setMargin(JBUI.insets(2));
        button.setPreferredSize(JBUI.size(24, 24));
        return button;
    }

    private void selectOnlyScope(ResultTabs.Scope target) {
        checkedScopes.clear();
        checkedScopes.add(target);
        if (!searchField.getText().isEmpty()) {
            searchField.setText("");
        } else {
            rebuildTree("", true);
        }
        highlightScope(target);
        scheduleNotify();
    }

    private void rebuildTree(String filterText, boolean highlightFocus) {
        rebuilding = true;
        try {
            root.removeAllChildren();
            visibleSourceCounts.clear();
            var filtered = filterScopes(allScopes, filterText);
            var sources = new LinkedHashMap<String, CheckedTreeNode>();
            for (var scope : filtered) {
                visibleSourceCounts.merge(scope.sourceId(), scopeCounts.getOrDefault(scope, 0), Integer::sum);
                var source = sources.computeIfAbsent(scope.sourceId(), id -> {
                    var node = new CheckedTreeNode(new SourceNode(scope.sourceId(), scope.sourceName()));
                    node.setChecked(false);
                    root.add(node);
                    return node;
                });
                var leaf = new CheckedTreeNode(scope);
                leaf.setChecked(checkedScopes.contains(scope));
                source.add(leaf);
            }
            for (var source : sources.values()) {
                boolean allChecked = source.getChildCount() > 0;
                for (int i = 0; i < source.getChildCount(); i++) {
                    if (source.getChildAt(i) instanceof CheckedTreeNode child && !child.isChecked()) {
                        allChecked = false;
                        break;
                    }
                }
                source.setChecked(allChecked);
            }
            boolean rootChecked = !sources.isEmpty() && sources.values().stream().allMatch(CheckedTreeNode::isChecked);
            root.setChecked(rootChecked);
            if (tree.getModel() instanceof DefaultTreeModel model) {
                model.reload(root);
            }
            expandAllRows();
            if (highlightFocus && focusScope != null) {
                highlightScope(focusScope);
            }
        } finally {
            rebuilding = false;
        }
    }

    private void highlightScope(ResultTabs.Scope target) {
        Enumeration<?> nodes = root.depthFirstEnumeration();
        while (nodes.hasMoreElements()) {
            if (nodes.nextElement() instanceof CheckedTreeNode node
                    && target.equals(node.getUserObject())) {
                TreePath path = new TreePath(node.getPath());
                tree.setSelectionPath(path);
                tree.scrollPathToVisible(path);
                break;
            }
        }
    }

    private void expandAllRows() {
        for (int row = 0; row < tree.getRowCount(); row++) {
            tree.expandRow(row);
        }
    }

    private void collapseAllRows() {
        for (int row = tree.getRowCount() - 1; row >= 0; row--) {
            tree.collapseRow(row);
        }
    }

    private void syncCheckedScopesFromVisibleTree() {
        Enumeration<?> nodes = root.depthFirstEnumeration();
        while (nodes.hasMoreElements()) {
            if (nodes.nextElement() instanceof CheckedTreeNode node
                    && node.getUserObject() instanceof ResultTabs.Scope scope) {
                if (node.isChecked()) {
                    checkedScopes.add(scope);
                } else {
                    checkedScopes.remove(scope);
                }
            }
        }
    }

    private void scheduleNotify() {
        if (refreshPending) {
            return;
        }
        refreshPending = true;
        SwingUtilities.invokeLater(() -> {
            refreshPending = false;
            filterChanged.accept(Set.copyOf(checkedScopes));
        });
    }

    private record SourceNode(String sourceId, String sourceName) {}

    private final class ScopeRenderer extends CheckboxTree.CheckboxTreeCellRenderer {
        @Override
        public void customizeRenderer(JTree tree, Object value, boolean selected, boolean expanded,
                                      boolean leaf, int row, boolean focused) {
            if (value instanceof CheckedTreeNode node) {
                Object item = node.getUserObject();
                if (item instanceof ResultTabs.Scope scope) {
                    getTextRenderer().append(scope.consoleName(), SimpleTextAttributes.REGULAR_ATTRIBUTES);
                    int count = scopeCounts.getOrDefault(scope, 0);
                    getTextRenderer().append(" (" + count + ")", SimpleTextAttributes.GRAYED_ATTRIBUTES);
                    if (scope.equals(focusScope)) {
                        getTextRenderer().append(" · 当前", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES);
                    }
                } else if (item instanceof SourceNode source) {
                    getTextRenderer().append(source.sourceName(), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
                    int total = sourceCounts.getOrDefault(source.sourceId(), 0);
                    int visible = visibleSourceCounts.getOrDefault(source.sourceId(), total);
                    String badge = visible != total ? " (" + visible + "/" + total + ")" : " (" + total + ")";
                    getTextRenderer().append(badge, SimpleTextAttributes.GRAYED_ATTRIBUTES);
                }
            }
        }
    }
}
