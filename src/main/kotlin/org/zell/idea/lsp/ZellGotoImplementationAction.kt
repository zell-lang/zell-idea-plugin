package org.zell.idea.lsp

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.project.DumbAware
import org.zell.idea.lang.ZellFileType

/**
 * Go to Implementation (Ctrl+Alt+B) of a Zell interface, of its method or of a type: `textDocument/implementation`,
 * which the platform's LSP client does not make.
 *
 * The platform's own Go to Implementation answers from `DefinitionsScopedSearch` executors and a PSI reference search;
 * Zell has neither (the plugin has no resolve), and the server is the only place that knows which structs satisfy an
 * interface. The caret position is asked about, so the action works from the declaration, from a method and from a use
 * of the name alike. [ZellImplementationNavigation] makes the request off the EDT and shows one target directly and
 * several in a chooser.
 */
class ZellGotoImplementationAction : AnAction(), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val file = e.getData(CommonDataKeys.PSI_FILE)?.virtualFile?.takeIf(::isZellFile) ?: return
        ZellImplementationNavigation.navigate(project, editor, file, editor.caretModel.offset, TITLE)
    }

    override fun update(e: AnActionEvent) {
        // The virtual file, not the PSI one: the update runs on the background thread and PSI needs a read action.
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        e.presentation.isEnabledAndVisible = e.project != null && file?.let(::isZellFile) == true
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    private companion object {
        const val TITLE = "Go to Implementation"
    }
}
