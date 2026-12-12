package local.excelmerge;

import com.intellij.database.DatabaseDataKeys;
import com.intellij.database.console.JdbcConsole;
import com.intellij.database.console.JdbcConsoleProvider;
import com.intellij.database.datagrid.GridUtil;
import com.intellij.ide.actions.RevealFileAction;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

import java.awt.Desktop;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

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
        ResultTabs.Scope activeScope = focused == null ? resolveActiveScope(project, event) : null;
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
        long estimatedTotalRows = selections.stream().mapToLong(s -> Math.max(1L, s.expectedRows())).sum();
        var exportedRows = new AtomicLong();
        new Task.Backgroundable(project, "正在生成 Excel", true) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                indicator.setIndeterminate(false);
                var app = ApplicationManager.getApplication();
                try {
                    WorkbookWriter.writeStreaming(path, sheetCount, estimatedTotalRows, includeQuery, replace,
                            index -> {
                                indicator.checkCanceled();
                                var selection = selections.get(index);
                                indicator.setText("正在读取查询结果 (" + (index + 1) + "/" + sheetCount + ")：" + selection.result().title());
                                var snapshot = selection.result().snapshotChunked(
                                        selection.name(),
                                        includeQuery,
                                        selection.expectedRows(),
                                        task -> app.invokeAndWait(task, ModalityState.any()),
                                        indicator::checkCanceled);
                                exportedRows.addAndGet(snapshot.rows().size());
                                if (includeQuery) {
                                    indicator.checkCanceled();
                                    indicator.setText("正在解析 SQL (" + (index + 1) + "/" + sheetCount + ")...");
                                }
                                return snapshot.toWorkbookSheet(includeQuery);
                            },
                            new WorkbookWriter.Progress() {
                                @Override
                                public void checkCanceled() {
                                    indicator.checkCanceled();
                                }

                                @Override
                                public void update(double fraction, String message) {
                                    indicator.setFraction(Math.min(1.0, Math.max(0.0, fraction)));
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

    private static ResultTabs.Scope resolveActiveScope(Project project, AnActionEvent event) {
        ResultTabs.Scope fromConsole = ResultTabs.scopeForConsole(JdbcConsole.findConsole(event));
        if (fromConsole != null) {
            return fromConsole;
        }
        VirtualFile eventFile = event.getData(CommonDataKeys.VIRTUAL_FILE);
        if (eventFile != null) {
            ResultTabs.Scope fromFile = ResultTabs.scopeForConsole(JdbcConsoleProvider.getValidConsole(project, eventFile));
            if (fromFile != null) {
                return fromFile;
            }
        }
        for (VirtualFile selectedFile : FileEditorManager.getInstance(project).getSelectedFiles()) {
            ResultTabs.Scope fromSelected = ResultTabs.scopeForConsole(JdbcConsoleProvider.getValidConsole(project, selectedFile));
            if (fromSelected != null) {
                return fromSelected;
            }
        }
        return ResultTabs.currentOutputScope(project);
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
