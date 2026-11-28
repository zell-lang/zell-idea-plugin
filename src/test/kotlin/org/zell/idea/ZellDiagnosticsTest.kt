package org.zell.idea

import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.lang.annotation.HighlightSeverity
import junit.framework.TestCase
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DiagnosticTag
import org.zell.idea.lsp.ZellDiagnosticsSupport

class ZellDiagnosticsTest : TestCase() {
    fun testUnusedErrorKeepsErrorHighlighting() {
        val diagnostic = Diagnostic().apply {
            severity = DiagnosticSeverity.Error
            tags = listOf(DiagnosticTag.Unnecessary)
        }
        val support = ZellDiagnosticsSupport()
        assertEquals(HighlightSeverity.ERROR, support.getHighlightSeverity(diagnostic))
        assertNull(support.getSpecialHighlightType(diagnostic))
    }

    fun testUnusedWarningKeepsUnusedCodeHighlighting() {
        val diagnostic = Diagnostic().apply {
            severity = DiagnosticSeverity.Warning
            tags = listOf(DiagnosticTag.Unnecessary)
        }
        assertEquals(ProblemHighlightType.LIKE_UNUSED_SYMBOL, ZellDiagnosticsSupport().getSpecialHighlightType(diagnostic))
    }
}
