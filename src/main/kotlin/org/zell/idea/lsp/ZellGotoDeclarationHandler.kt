package org.zell.idea.lsp

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import org.zell.idea.lang.ZellFileType
import java.util.concurrent.ConcurrentHashMap

private val LOG = logger<ZellGotoDeclarationHandler>()

/**
 * Ctrl+hover and Ctrl+click over a Zell identifier: the underline and the hand cursor of a navigable element.
 *
 * The platform's own LSP navigation ([com.intellij.platform.lsp.impl.features.navigation.LspImplicitReferenceProvider])
 * answers only while [com.intellij.codeInsight.navigation.actions.GotoDeclarationAction] is the current action, which is
 * the Ctrl+click path; the Ctrl+hover path asks the `gotoDeclarationHandler` extensions instead and got nothing for a
 * language of the server, so the hover stayed dead (seen live in 2026.1). This handler asks zell-lsp itself, which keeps
 * the answer exact: the server knows scopes, imports and overloads that a name index alone would confuse.
 *
 * An interface name or an interface method has no definition to go to — the declaration is the name itself — so when
 * `textDocument/definition` comes back empty the implementations take its place: the click reaches the types satisfying
 * the interface, as it does in Go. The platform client has no `textDocument/implementation`, so that request is made
 * here too ([ZellLsp]).
 *
 * The request is made off the EDT only: Ctrl+hover computes in the background, while Ctrl+click runs on the EDT and is
 * served by the platform's own server navigation, so nothing here blocks the UI. [CACHE] keeps the answer of a position
 * until the document changes, as the mouse reports the same offset many times; it also serves the click that follows a
 * hover.
 */
class ZellGotoDeclarationHandler : GotoDeclarationHandler {
    override fun getGotoDeclarationTargets(sourceElement: PsiElement?, offset: Int, editor: Editor?): Array<PsiElement>? {
        val element = sourceElement ?: return null
        val document = editor?.document ?: return null
        if (ApplicationManager.getApplication().isUnitTestMode) return null
        val file = element.containingFile?.virtualFile ?: return null
        if (file.fileType != ZellFileType) return null
        val project = element.project
        if (project.isDefault || project.isDisposed) return null

        val key = CacheKey(file, offset, document.modificationStamp)
        CACHE[key]?.let {
            val psi = toPsi(project, it)
            LOG.info("ZellGotoDeclaration ${file.name}@$offset ${element.node?.elementType}: cached ${it.size} -> ${psi?.size ?: 0}")
            return psi
        }
        if (ApplicationManager.getApplication().isDispatchThread) {
            LOG.info("ZellGotoDeclaration ${file.name}@$offset ${element.node?.elementType}: on EDT, no request")
            return null
        }

        val targets = request(project, file, document, offset) ?: return null
        if (CACHE.size > CACHE_LIMIT) CACHE.clear()
        CACHE[key] = targets
        val psi = toPsi(project, targets)
        LOG.info("ZellGotoDeclaration ${file.name}@$offset ${element.node?.elementType}: ${targets.size} targets -> ${psi?.size ?: 0} psi $targets")
        return psi
    }

    /**
     * The answer of the running server, or null when it is not there or does not answer in the timeout: the definition
     * when there is one, the implementations of an interface otherwise.
     */
    private fun request(project: Project, file: VirtualFile, document: Document, offset: Int): List<ZellTarget>? {
        if (ZellLsp.server(project) == null) return null
        val position = ZellPsiTargets.positionAt(document, offset) ?: return null
        val definition = ZellLsp.definition(project, file, position)
        val implementation = if (definition.isEmpty()) ZellLsp.implementation(project, file, position) else emptyList()
        return ZellTargets.definitionOrImplementation(definition, implementation)
    }

    /** The PSI at each target, in the order the server gave it, or null when nothing points into a file of the project. */
    private fun toPsi(project: Project, targets: List<ZellTarget>): Array<PsiElement>? =
        ZellPsiTargets.elements(project, targets).takeIf { it.isNotEmpty() }

    /** A position of a file at one state of its text: the answer is stale as soon as the text changes. */
    private data class CacheKey(val file: VirtualFile, val offset: Int, val stamp: Long)

    private companion object {
        const val CACHE_LIMIT = 512
        val CACHE = ConcurrentHashMap<CacheKey, List<ZellTarget>>()
    }
}
