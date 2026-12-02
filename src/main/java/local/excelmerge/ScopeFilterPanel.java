package local.excelmerge;

import com.intellij.ui.CheckboxTree;
import com.intellij.ui.CheckboxTreeBase;
import com.intellij.ui.CheckboxTreeListener;
import com.intellij.ui.CheckedTreeNode;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

final class ScopeFilterPanel extends JPanel {
    private boolean refreshPending;

    ScopeFilterPanel(List<ResultTabs.Result> results, Consumer<Set<ResultTabs.Scope>> filterChanged) {
        super(new BorderLayout(0, JBUI.scale(6)));
        var root = buildTree(results);
        var tree = new CheckboxTree(new ScopeRenderer(), root, CheckboxTreeBase.CheckPolicy.PROPAGATE_EVERYTHING_POLICY);
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.getAccessibleContext().setAccessibleName("数据源与对话");
        for (int row = 0; row < tree.getRowCount(); row++) {
            tree.expandRow(row);
        }
        tree.addCheckboxTreeListener(new CheckboxTreeListener() {
            @Override
            public void nodeStateChanged(CheckedTreeNode node) {
                if (refreshPending) {
                    return;
                }
                refreshPending = true;
                SwingUtilities.invokeLater(() -> {
                    refreshPending = false;
                    filterChanged.accept(Set.of(tree.getCheckedNodes(ResultTabs.Scope.class, null)));
                });
            }
        });

        var showAll = new JButton("全显示");
        showAll.addActionListener(event -> tree.setNodeState(root, true));
        var hideAll = new JButton("全部隐藏");
        hideAll.addActionListener(event -> tree.setNodeState(root, false));
        var actions = new JPanel(new FlowLayout(FlowLayout.LEADING, JBUI.scale(4), 0));
        actions.add(showAll);
        actions.add(hideAll);

        var title = new JLabel("显示的数据源 / 对话");
        title.setLabelFor(tree);
        add(title, BorderLayout.NORTH);
        add(new JBScrollPane(tree), BorderLayout.CENTER);
        add(actions, BorderLayout.SOUTH);
        setMinimumSize(JBUI.size(185, 120));
    }

    private static CheckedTreeNode buildTree(List<ResultTabs.Result> results) {
        var root = new CheckedTreeNode();
        root.setChecked(false);
        var sources = new LinkedHashMap<String, CheckedTreeNode>();
        for (var scope : results.stream().map(ResultTabs.Result::scope).distinct().toList()) {
            var source = sources.computeIfAbsent(scope.sourceId(), id -> {
                var node = new CheckedTreeNode(scope.sourceName());
                node.setChecked(false);
                root.add(node);
                return node;
            });
            var leaf = new CheckedTreeNode(scope);
            leaf.setChecked(false);
            source.add(leaf);
        }
        return root;
    }

    private static final class ScopeRenderer extends CheckboxTree.CheckboxTreeCellRenderer {
        @Override
        public void customizeRenderer(JTree tree, Object value, boolean selected, boolean expanded,
                                      boolean leaf, int row, boolean focused) {
            if (value instanceof CheckedTreeNode node) {
                Object item = node.getUserObject();
                if (item instanceof ResultTabs.Scope scope) {
                    var attrs = scope.consoleId().startsWith("tables:")
                            ? SimpleTextAttributes.REGULAR_ITALIC_ATTRIBUTES
                            : SimpleTextAttributes.REGULAR_ATTRIBUTES;
                    getTextRenderer().append(scope.consoleName(), attrs);
                } else if (item instanceof String source) {
                    getTextRenderer().append(source, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
                }
            }
        }
    }
}
