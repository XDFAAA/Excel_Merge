package local.excelmerge;

import com.intellij.database.DatabaseDataKeys;
import com.intellij.database.console.JdbcConsole;
import com.intellij.database.datagrid.GridUtil;
import com.intellij.ide.actions.RevealFileAction;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import org.jetbrains.annotations.NotNull;

import java.awt.Desktop;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class ExportResultsAction extends DumbAwareAction {
    private static final Logger LOG = Logger.getInstance(ExportResultsAction.class);
    private static final String NOTIFICATION_GROUP_ID = "ExcelMerge.Notification";

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        event.getPresentation().setEnabled(event.getProject() != null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        var project = event.getProject();
        if (project == null) {
            return;
        }
        var focused = event.getData(DatabaseDataKeys.DATA_GRID_KEY);
        if (focused == null) {
            focused = GridUtil.getDataGrid(event.getDataContext());
        }
        ResultTabs.Scope activeScope = focused == null ? ResultTabs.scopeForConsole(JdbcConsole.findConsole(event)) : null;
        var results = ResultTabs.find(project, focused);
        if (results.isEmpty()) {
            Messages.showInfoMessage(project, "当前项目没有已打开的查询结果。请先在 DataGrip 的数据源对话或 SQL 脚本中执行查询。", "导出查询结果");
            return;
        }

        var dialog = new ExportDialog(project, results, focused, activeScope);
        if (!dialog.showAndGet()) {
            return;
        }
        boolean includeQuery = dialog.includeQuery();
        boolean onlyNonEmpty = dialog.onlyNonEmpty();
        boolean useResultTitle = dialog.useResultTitleAsSheetName();
        boolean revealAfterExport = dialog.revealAfterExport();
        ExportPreferences.setOnlyNonEmpty(onlyNonEmpty);
        ExportPreferences.setIncludeQuery(includeQuery);
        ExportPreferences.setUseResultTitleAsSheetName(useResultTitle);
        ExportPreferences.setRevealAfterExport(revealAfterExport);

        List<ExportDialog.Selection> selections = dialog.selectedResults();
        var path = dialog.destination();
        boolean replace = dialog.replaceExisting();
        int sheetCount = selections.size();
        var exportedRows = new AtomicLong();
        new Task.Backgroundable(project, "正在生成 Excel", true) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                indicator.setIndeterminate(false);
                double snapshotBudget = 0.25;
                double sqlBudget = includeQuery ? 0.10 : 0.0;
                var snapshots = new ArrayList<ResultTabs.Snapshot>(selections.size());
                long totalRows = 0;
                var app = ApplicationManager.getApplication();
                for (int i = 0; i < selections.size(); i++) {
                    indicator.checkCanceled();
                    var selection = selections.get(i);
                    indicator.setFraction(snapshotBudget * i / Math.max(1, selections.size()));
                    indicator.setText("正在读取查询结果 (" + (i + 1) + "/" + selections.size() + ")：" + selection.result().title());
                    var holder = new AtomicReference<ResultTabs.Snapshot>();
                    var failure = new AtomicReference<RuntimeException>();
                    app.invokeAndWait(() -> {
                        try {
                            var snapshot = selection.result().snapshot(selection.name(), includeQuery);
                            if (snapshot.rows().size() != selection.expectedRows()) {
                                throw new IllegalArgumentException(selection.result().title() + " 的行数已变化，请重新打开导出窗口");
                            }
                            holder.set(snapshot);
                        } catch (RuntimeException exception) {
                            failure.set(exception);
                        }
                    }, ModalityState.any());
                    if (failure.get() != null) {
                        throw failure.get();
                    }
                    var snapshot = holder.get();
                    snapshots.add(snapshot);
                    totalRows += snapshot.rows().size();
                }
                exportedRows.set(totalRows);

                var sheets = new ArrayList<WorkbookWriter.Sheet>(snapshots.size());
                for (int i = 0; i < snapshots.size(); i++) {
                    indicator.checkCanceled();
                    if (includeQuery) {
                        indicator.setFraction(snapshotBudget + sqlBudget * i / Math.max(1, snapshots.size()));
                        indicator.setText("正在解析 SQL (" + (i + 1) + "/" + snapshots.size() + ")...");
                    }
                    sheets.add(snapshots.get(i).toWorkbookSheet(includeQuery));
                }
                double writeOffset = snapshotBudget + sqlBudget;
                try {
                    WorkbookWriter.write(path, sheets, includeQuery, replace, new WorkbookWriter.Progress() {
                        @Override
                        public void checkCanceled() {
                            indicator.checkCanceled();
                        }

                        @Override
                        public void update(double fraction, String message) {
                            indicator.setFraction(Math.min(1.0, writeOffset + (1.0 - writeOffset) * fraction));
                            if (message != null) {
                                indicator.setText(message);
                            }
                        }
                    });
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
            }

            @Override
            public void onSuccess() {
                ExportPreferences.setLastDirectory(path.getParent());
                notifyExportSuccess(project, path, sheetCount, exportedRows.get());
                if (revealAfterExport) {
                    RevealFileAction.openFile(path);
                }
            }

            @Override
            public void onThrowable(@NotNull Throwable error) {
                Throwable cause = error instanceof UncheckedIOException ? error.getCause() : error;
                LOG.warn("Excel export failed", cause);
                String title = cause instanceof IllegalArgumentException ? "无法导出查询结果" : "无法保存 Excel";
                Messages.showErrorDialog(project, describeError(cause, path), title);
            }
        }.queue();
    }

    private static void notifyExportSuccess(Project project, Path path, int sheetCount, long rowCount) {
        var manager = NotificationGroupManager.getInstance();
        var group = manager != null ? manager.getNotificationGroup(NOTIFICATION_GROUP_ID) : null;
        if (group == null) {
            return;
        }
        String content = path.getFileName() + "（" + sheetCount + " 个工作表，共 " + rowCount + " 行）";
        group.createNotification("Excel 导出完成", content, NotificationType.INFORMATION)
                .addAction(NotificationAction.createSimple("打开文件", () -> openFile(path)))
                .addAction(NotificationAction.createSimple("在文件夹中显示", () -> RevealFileAction.openFile(path)))
                .notify(project);
    }

    private static void openFile(Path path) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(path.toFile());
                return;
            }
        } catch (IOException exception) {
            LOG.warn("Failed to open exported workbook via Desktop, falling back to RevealFileAction", exception);
        }
        RevealFileAction.openFile(path);
    }

    static String describeError(Throwable cause, Path path) {
        String fileName = path != null && path.getFileName() != null ? path.getFileName().toString() : "";
        if (cause instanceof AccessDeniedException) {
            return "无法写入文件 " + fileName + "。文件可能正被 Excel 或其他程序占用，或目标目录无写入权限。";
        }
        if (cause instanceof FileAlreadyExistsException) {
            return "目标文件 " + fileName + " 已存在且未选择覆盖，请更换文件名或重新确认覆盖。";
        }
        if (cause instanceof NoSuchFileException) {
            return "保存目录不存在，请重新选择有效的导出位置。";
        }
        if (cause instanceof FileSystemException fsException) {
            String reason = fsException.getReason();
            String msg = fsException.getMessage();
            String combined = ((reason != null ? reason : "") + " " + (msg != null ? msg : "")).toLowerCase();
            if (combined.contains("another process") || combined.contains("另一个程序正在使用")
                    || combined.contains("in use") || combined.contains("sharing violation")) {
                return "文件 " + fileName + " 正被其他程序（如 Excel）占用，请关闭后重试。";
            }
        }
        return cause != null && cause.getMessage() != null ? cause.getMessage() : String.valueOf(cause);
    }
}
