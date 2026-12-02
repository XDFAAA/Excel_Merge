package local.excelmerge;

import org.apache.poi.ss.util.WorkbookUtil;

import java.util.Locale;
import java.util.Set;

final class SheetNameRules {
    static final int MAX_LENGTH = 31;
    static final String DEFAULT_NAME = "查询结果";
    static final String QUERY_SHEET = "Query";
    private static final String RESERVED_HISTORY = "History";

    private SheetNameRules() {}

    record Resolution(String effectiveName, boolean adjusted) {}

    static String sanitize(String requested) {
        String trimmed = requested == null ? "" : requested.strip();
        if (trimmed.isEmpty()) {
            return DEFAULT_NAME;
        }
        String safe = WorkbookUtil.createSafeSheetName(trimmed);
        String cleaned = stripSpacesAndApostrophes(truncate(safe, MAX_LENGTH));
        return cleaned.isEmpty() ? DEFAULT_NAME : cleaned;
    }

    static String resolveUnique(String requested, Set<String> usedLowerNames) {
        String base = sanitize(requested);
        String candidate = base;
        for (int number = 2;
             candidate.equalsIgnoreCase(RESERVED_HISTORY) || !usedLowerNames.add(candidate.toLowerCase(Locale.ROOT));
             number++) {
            String suffix = " (" + number + ")";
            int maxPrefix = Math.max(1, MAX_LENGTH - suffix.length());
            String prefix = stripSpacesAndApostrophes(truncate(base, maxPrefix));
            if (prefix.isEmpty()) {
                prefix = stripSpacesAndApostrophes(truncate(DEFAULT_NAME, maxPrefix));
            }
            candidate = prefix + suffix;
        }
        WorkbookUtil.validateSheetName(candidate);
        return candidate;
    }

    static Resolution resolveDetailed(String requested, Set<String> usedLowerNames) {
        String raw = requested == null ? "" : requested.strip();
        String effective = resolveUnique(raw, usedLowerNames);
        boolean adjusted = !raw.isEmpty() && !effective.equals(raw);
        return new Resolution(effective, adjusted);
    }

    static String quoteReference(String sheetName) {
        return "'" + sheetName.replace("'", "''") + "'";
    }

    static String truncate(String text, int length) {
        int end = Math.min(text.length(), length);
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    private static String stripSpacesAndApostrophes(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isEdgeTrimChar(text.charAt(start))) {
            start++;
        }
        while (end > start && isEdgeTrimChar(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(start, end);
    }

    private static boolean isEdgeTrimChar(char ch) {
        return Character.isWhitespace(ch) || ch == '\'';
    }
}
