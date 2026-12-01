package org.zell.idea.lsp

import com.intellij.codeInsight.navigation.PsiTargetNavigator
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import org.eclipse.lsp4j.Position

/**
 * The one execution of "go to implementation" behind the action and the intention: the request is made in the background
 * with a timeout, and the answer is opened in the editor — through a chooser when there are several targets, directly
 * when there is one, with a message when there is none. Neither the action nor the intention may block the EDT with a
 * server request, and both must behave the same, so the logic lives here once.
 */
internal object ZellImplementationNavigation {
    fun navigate(project: Project, editor: Editor, file: VirtualFile, offset: Int, title: String) {
        ProgressManager.getInstance().run(object : Task.Backgroundable(project, title, false) {
            private var targets: Array<PsiElement> = emptyArray()
            private var missing: String? = null

            override fun run(indicator: ProgressIndicator) {
                if (ZellLsp.server(project) == null) {
                    missing = "The Zell language server is not running"
                    return
                }
                // The document and the offset are read under a read action: the EDT has let go of them by now. A caret on
                // the `interface` keyword or on a method's `func` still asks about the name, which is what the server knows.
                val position = ReadAction.compute<Position?, RuntimeException> {
                    val document = FileDocumentManager.getInstance().getDocument(file) ?: return@compute null
                    val psiFile = PsiManager.getInstance(project).findFile(file)
                    val nameOffset = ZellDeclarations.at(psiFile?.findElementAt(offset))?.nameOffset ?: offset
                    ZellPsiTargets.positionAt(document, nameOffset)
                } ?: return
                targets = ZellPsiTargets.elements(project, ZellLsp.implementation(project, file, position))
                if (targets.isEmpty()) missing = "No implementations found"
            }

            override fun onSuccess() {
                if (targets.isEmpty()) {
                    missing?.let { Messages.showInfoMessage(project, it, title) }
                    return
                }
                // One target opens at once; several open a popup with the same renderer the platform uses for its own
                // ambiguous navigation.
                PsiTargetNavigator(targets.toList()).navigate(editor, title)
            }
        })
    }
}
