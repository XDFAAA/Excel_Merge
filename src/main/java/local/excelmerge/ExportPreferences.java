package local.excelmerge;

import com.intellij.ide.util.PropertiesComponent;

import java.nio.file.Path;

final class ExportPreferences {
    static final String LAST_DIRECTORY = "local.excelmerge.lastDirectory";
    static final String ONLY_NON_EMPTY = "local.excelmerge.onlyNonEmpty";
    static final String INCLUDE_QUERY = "local.excelmerge.includeQuery";
    static final String USE_RESULT_TITLE_AS_SHEET_NAME = "local.excelmerge.useResultTitleAsSheetName";
    static final String REVEAL_AFTER_EXPORT = "local.excelmerge.revealAfterExport";
    static final String DIALOG_DIMENSION_KEY = "local.excelmerge.ExportDialog";
    static final String SPLITTER_PROPORTION_KEY = "local.excelmerge.ExportDialog.splitter";

    private ExportPreferences() {}

    static String lastDirectory() {
        return PropertiesComponent.getInstance().getValue(LAST_DIRECTORY);
    }

    static void setLastDirectory(Path directory) {
        if (directory != null) {
            PropertiesComponent.getInstance().setValue(LAST_DIRECTORY, directory.toString());
        }
    }

    static boolean onlyNonEmpty() {
        return PropertiesComponent.getInstance().getBoolean(ONLY_NON_EMPTY, false);
    }

    static void setOnlyNonEmpty(boolean value) {
        PropertiesComponent.getInstance().setValue(ONLY_NON_EMPTY, value, false);
    }

    static boolean includeQuery() {
        return PropertiesComponent.getInstance().getBoolean(INCLUDE_QUERY, false);
    }

    static void setIncludeQuery(boolean value) {
        PropertiesComponent.getInstance().setValue(INCLUDE_QUERY, value, false);
    }

    static boolean useResultTitleAsSheetName() {
        return PropertiesComponent.getInstance().getBoolean(USE_RESULT_TITLE_AS_SHEET_NAME, false);
    }

    static void setUseResultTitleAsSheetName(boolean value) {
        PropertiesComponent.getInstance().setValue(USE_RESULT_TITLE_AS_SHEET_NAME, value, false);
    }

    static boolean revealAfterExport() {
        return PropertiesComponent.getInstance().getBoolean(REVEAL_AFTER_EXPORT, true);
    }

    static void setRevealAfterExport(boolean value) {
        PropertiesComponent.getInstance().setValue(REVEAL_AFTER_EXPORT, value, true);
    }
}
