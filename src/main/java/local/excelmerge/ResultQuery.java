package local.excelmerge;

import com.intellij.database.console.session.DatabaseSession;
import com.intellij.lang.Language;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiWhiteSpace;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.sql.dialects.EvaluationHelper;
import com.intellij.sql.dialects.SqlLanguageDialect;
import com.intellij.sql.psi.impl.SqlPsiElementFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class ResultQuery {
    private static final Logger LOG = Logger.getInstance(ResultQuery.class);
    private static final Set<String> RESULT_KEYWORDS = Set.of("SHOW", "EXPLAIN", "DESCRIBE", "DESC", "PRAGMA");
    private static final Set<String> AMBIGUOUS_CALL_KEYWORDS = Set.of("CALL", "EXEC", "EXECUTE");

    private ResultQuery() {}

    static String find(String sql, int index, DatabaseSession session) {
        if (sql == null || sql.isBlank() || session == null) {
            return null;
        }
        Language language = SqlLanguageDialect.EP.forDbms(session.getConnectionPoint().getDbms());
        if (language == null) {
            return null;
        }
        var evaluation = EvaluationHelper.EP.forLanguage(language);
        if (evaluation == null) {
            return null;
        }
        try {
            return ReadAction.computeBlocking(() -> select(sql, index, session.getProject(), language, evaluation));
        } catch (IndexNotReadyException exception) {
            return null;
        }
    }

    private static String select(String sql, int index, Project project, Language language, EvaluationHelper evaluation) {
        var statements = split(sql, project, language, evaluation);
        if (statements.size() == 1) {
            return forClipboard(statements.getFirst(), project, language, evaluation);
        }
        // The grid's subquery index is one-based among statements with a result set.
        if (index < 1) {
            return null;
        }
        var resultStatements = new ArrayList<PsiElement>();
        for (PsiElement statement : statements) {
            String text = statement.getText().strip();
            boolean isQueryExpr = evaluation.parseQueryResultSetExpression(project, language, text, null) != null;
            if (isQueryExpr) {
                resultStatements.add(statement);
                continue;
            }
            String leading = leadingKeyword(statement);
            if (AMBIGUOUS_CALL_KEYWORDS.contains(leading)) {
                LOG.info("Skipping SQL mapping for multi-statement batch containing procedure call (" + leading
                        + ") at subquery index " + index);
                return null;
            }
            if (RESULT_KEYWORDS.contains(leading)) {
                resultStatements.add(statement);
            }
        }
        if (index > resultStatements.size()) {
            return null;
        }
        return forClipboard(resultStatements.get(index - 1), project, language, evaluation);
    }

    private static String leadingKeyword(PsiElement statement) {
        for (PsiElement element : SyntaxTraverser.psiTraverser(statement).traverse()) {
            if (element.getFirstChild() != null || element instanceof PsiWhiteSpace) {
                continue;
            }
            String text = element.getText();
            if (text == null || text.isBlank()) {
                continue;
            }
            if (text.startsWith("--") || text.startsWith("/*") || text.startsWith("#")) {
                continue;
            }
            return text.toUpperCase(Locale.ROOT);
        }
        return "";
    }

    private static List<PsiElement> split(String sql, Project project, Language language, EvaluationHelper evaluation) {
        var file = SqlPsiElementFactory.createROFileFromText(sql, language, project, null);
        var parsed = SyntaxTraverser.psiTraverser(file);
        var api = parsed.api;
        return parsed.expand(evaluation.canContainStatements(api))
                .filter(evaluation.isStatement(api))
                .traverse().filter(statement -> !statement.getText().isBlank()).toList();
    }

    private static String forClipboard(PsiElement statement, Project project, Language language, EvaluationHelper evaluation) {
        String original = statement.getText();
        if (!hasCellSeparators(original) || PsiTreeUtil.hasErrorElements(statement)) {
            return original.strip();
        }
        var singleLine = new StringBuilder(original.length());
        int offset = statement.getTextRange().getStartOffset();
        int copied = 0;
        for (var whitespace : SyntaxTraverser.psiTraverser(statement).traverse().filter(PsiWhiteSpace.class)) {
            if (hasCellSeparators(whitespace.getText())) {
                var range = whitespace.getTextRange();
                singleLine.append(original, copied, range.getStartOffset() - offset).append(' ');
                copied = range.getEndOffset() - offset;
            }
        }
        if (copied == 0) {
            return original.strip();
        }
        String candidate = singleLine.append(original, copied, original.length()).toString().strip();
        var reparsed = split(candidate, project, language, evaluation);
        // A line break can terminate a comment or participate in the dialect's SQL syntax.
        if (reparsed.size() == 1 && sqlNodes(statement).equals(sqlNodes(reparsed.getFirst()))) {
            return candidate;
        }
        return original.strip();
    }

    private static boolean hasCellSeparators(String text) {
        return text.indexOf('\r') >= 0 || text.indexOf('\n') >= 0 || text.indexOf('\t') >= 0;
    }

    private static List<SqlNode> sqlNodes(PsiElement statement) {
        return SyntaxTraverser.psiTraverser(statement).traverse()
                .filter(element -> !(element instanceof PsiWhiteSpace))
                .map(element -> new SqlNode(element.getNode().getElementType(),
                        element.getFirstChild() == null ? element.getText() : null))
                .toList();
    }

    private record SqlNode(IElementType type, String text) {}
}
