package local.excelmerge;

import org.apache.poi.ss.util.WorkbookUtil;

import java.util.HashSet;
import java.util.Set;

import static local.excelmerge.TestRunner.assertEquals;
import static local.excelmerge.TestRunner.assertFalse;
import static local.excelmerge.TestRunner.assertTrue;
import static local.excelmerge.TestRunner.test;

final class SheetNameRulesTest {
    static void runAll() {
        test("SheetNameRules.sanitize handles leading/trailing apostrophes exposed by illegal chars", () -> {
            String leading = SheetNameRules.sanitize("/ 'foo");
            WorkbookUtil.validateSheetName(leading);
            assertEquals("foo", leading, "leading apostrophe after slash should be stripped");

            String trailing = SheetNameRules.sanitize("foo'/");
            WorkbookUtil.validateSheetName(trailing);
            assertEquals("foo", trailing, "trailing apostrophe before slash should be stripped");

            String onlyBad = SheetNameRules.sanitize(" / ' ' ? ");
            WorkbookUtil.validateSheetName(onlyBad);
            assertEquals(SheetNameRules.DEFAULT_NAME, onlyBad, "empty sanitized name should fallback");
        });

        test("SheetNameRules.sanitize handles 31-char truncation with apostrophe and surrogate pair", () -> {
            String apostropheAt31 = "a".repeat(30) + "'b";
            String sanitized = SheetNameRules.sanitize(apostropheAt31);
            WorkbookUtil.validateSheetName(sanitized);
            assertEquals("a".repeat(30), sanitized, "31st-char apostrophe must not remain at end");

            String emoji = "\uD83D\uDE00";
            String withEmojiBoundary = "a".repeat(30) + emoji;
            String truncated = SheetNameRules.sanitize(withEmojiBoundary);
            WorkbookUtil.validateSheetName(truncated);
            assertEquals("a".repeat(30), truncated, "high surrogate must not be left dangling");
        });

        test("SheetNameRules.resolveUnique deduplicates duplicates, History, and Query", () -> {
            Set<String> used = new HashSet<>();
            used.add("query");

            assertEquals("Query (2)", SheetNameRules.resolveUnique("Query", used), "Query collision");
            assertEquals("History (2)", SheetNameRules.resolveUnique("History", used), "History reserved");
            assertEquals("Sales", SheetNameRules.resolveUnique("Sales", used), "first Sales");
            assertEquals("sales (2)", SheetNameRules.resolveUnique("sales", used), "case-insensitive duplicate");

            String longApostrophe = "a".repeat(26) + "'bcde";
            String first = SheetNameRules.resolveUnique(longApostrophe, used);
            String second = SheetNameRules.resolveUnique(longApostrophe, used);
            WorkbookUtil.validateSheetName(first);
            WorkbookUtil.validateSheetName(second);
            assertTrue(second.endsWith(" (2)") && second.length() <= 31, "dedup suffix stays within 31 chars");
        });

        test("SheetNameRules.resolveDetailed flags adjusted names accurately", () -> {
            Set<String> used = new HashSet<>();
            var clean = SheetNameRules.resolveDetailed("Orders", used);
            assertEquals("Orders", clean.effectiveName(), "clean effective name");
            assertFalse(clean.adjusted(), "clean name should not be marked adjusted");

            var duplicate = SheetNameRules.resolveDetailed("Orders", used);
            assertEquals("Orders (2)", duplicate.effectiveName(), "duplicate effective name");
            assertTrue(duplicate.adjusted(), "duplicate should be marked adjusted");
        });

        test("SheetNameRules.quoteReference escapes single quotes", () -> {
            assertEquals("'O''Brien'", SheetNameRules.quoteReference("O'Brien"), "single quote should double");
            assertEquals("'Sheet 1'", SheetNameRules.quoteReference("Sheet 1"), "normal sheet wrapped in quotes");
        });
    }
}
