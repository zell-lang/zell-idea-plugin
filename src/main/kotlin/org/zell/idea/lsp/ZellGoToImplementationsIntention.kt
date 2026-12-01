package org.zell.idea.lsp

import com.intellij.codeInsight.intention.impl.BaseIntentionAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile
import org.zell.idea.lang.ZellFileType
import org.zell.idea.psi.ZellInterfaceDecl

/**
 * Alt+Enter on an interface or on its method: "Go to Implementations".
 *
 * zell-lsp answers an interface with no code actions at all, so the quick fix is built here, on the PSI: what it offers
 * is what [ZellGotoImplementationAction] does, and an intention is the way the IDE tells the user that a navigation
 * exists at the caret. The name of the interface or of the method is requested, never the caret: the server looks the
 * symbol up by the name the caret is on.
 */
class ZellGoToImplementationsIntention : BaseIntentionAction() {
    override fun getText(): String = TEXT

    override fun getFamilyName(): String = TEXT

    override fun startInWriteAction(): Boolean = false

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean =
        target(file, editor) != null

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val target = target(file, editor) ?: return
        val virtualFile = file?.virtualFile ?: return
        ZellImplementationNavigation.navigate(project, editor ?: return, virtualFile, target.nameOffset, TEXT)
    }

    /** The interface the caret is on, with the offset of its name (or of the method's name): what the server is asked about. */
    private fun target(file: PsiFile?, editor: Editor?): ZellDeclarations.Declaration? {
        if (file == null || editor == null || file.fileType != ZellFileType) return null
        val declaration = ZellDeclarations.at(file.findElementAt(editor.caretModel.offset)) ?: return null
        // A struct has no implementations; only an interface and its methods do.
        return declaration.takeIf { it.declaration is ZellInterfaceDecl }
    }

    private companion object {
        const val TEXT = "Go to Implementations"
    }
}
