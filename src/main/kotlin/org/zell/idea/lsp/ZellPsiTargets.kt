package org.zell.idea.lsp

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import org.eclipse.lsp4j.Position

/** The places of an LSP answer as PSI, and the offsets of a document as LSP positions: the two crossings of the wire. */
internal object ZellPsiTargets {
    /**
     * The PSI at each target, in the order the server gave it and without duplicates; empty when no target points into a
     * file of the project. Resolves files and PSI, so it takes a read action (and must stay off the EDT).
     */
    fun elements(project: Project, targets: List<ZellTarget>): Array<PsiElement> =
        ReadAction.compute<List<PsiElement>, RuntimeException> { targets.mapNotNull { psiAt(project, it) } }
            .distinct()
            .toTypedArray()

    /**
     * The element at the name a target points at. A position past the end of the file or of its line (a stale answer)
     * still gives the file rather than nothing: a target is better than a missing one.
     */
    fun psiAt(project: Project, target: ZellTarget): PsiElement? {
        val file = ZellUris.virtualFile(target.uri) ?: return null
        val psiFile = PsiManager.getInstance(project).findFile(file) ?: return null
        val document = PsiDocumentManager.getInstance(project).getDocument(psiFile) ?: return psiFile
        if (target.line !in 0 until document.lineCount) return psiFile
        val start = document.getLineStartOffset(target.line)
        val offset = (start + target.character).coerceAtMost(document.getLineEndOffset(target.line))
        return psiFile.findElementAt(offset) ?: psiFile
    }

    /** A 0-based LSP position of [offset]: UTF-16 code units on both sides, as LSP and Java count them. */
    fun positionAt(document: Document, offset: Int): Position? {
        if (document.textLength == 0) return null
        val safe = offset.coerceIn(0, document.textLength)
        val line = document.getLineNumber(safe)
        return Position(line, safe - document.getLineStartOffset(line))
    }
}
