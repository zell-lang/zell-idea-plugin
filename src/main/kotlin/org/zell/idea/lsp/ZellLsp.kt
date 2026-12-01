package org.zell.idea.lsp

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspServer
import com.intellij.platform.lsp.api.LspServerManager
import com.intellij.platform.lsp.api.LspServerState
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.ImplementationParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.TypeHierarchyPrepareParams
import org.eclipse.lsp4j.TypeHierarchySubtypesParams
import org.eclipse.lsp4j.TypeHierarchySupertypesParams
import org.eclipse.lsp4j.services.LanguageServer
import java.util.concurrent.CompletableFuture

private val LOG = logger<ZellLsp>()

/**
 * The requests the platform's LSP client does not make: `textDocument/implementation` (the 2026.1 client has no feature
 * class for it) and the type hierarchy of a declaration. They go to zell-lsp through the public client of the platform,
 * and every one of them is made off the EDT with a timeout: a server that is starting, busy or gone must leave the
 * editor as it was, never block it.
 */
internal object ZellLsp {
    /** Long enough for a server on a cold cache, short enough to keep a hover and the gutter responsive. */
    const val TIMEOUT_MS = 800

    /** The one server of the project that is up; null while it starts, restarts or is missing. */
    fun server(project: Project): LspServer? =
        LspServerManager.getInstance(project)
            .getServersForProvider(ZellLspServerSupportProvider::class.java)
            .firstOrNull { it.state == LspServerState.Running }

    fun definition(project: Project, file: VirtualFile, position: Position, timeoutMs: Int = TIMEOUT_MS): List<ZellTarget> =
        request(project, timeoutMs) { server, languageServer ->
            languageServer.textDocumentService.definition(DefinitionParams(server.getDocumentIdentifier(file), position))
        }?.let { ZellTargets.of(it) }.orEmpty()

    fun implementation(project: Project, file: VirtualFile, position: Position, timeoutMs: Int = TIMEOUT_MS): List<ZellTarget> =
        request(project, timeoutMs) { server, languageServer ->
            languageServer.textDocumentService.implementation(ImplementationParams(server.getDocumentIdentifier(file), position))
        }?.let { ZellTargets.of(it) }.orEmpty()

    /** The hierarchy item of the declaration at [position]: what `subtypes` and `supertypes` are asked about. */
    fun prepareTypeHierarchy(project: Project, file: VirtualFile, position: Position, timeoutMs: Int = TIMEOUT_MS): TypeHierarchyItem? =
        request(project, timeoutMs) { server, languageServer ->
            languageServer.textDocumentService.prepareTypeHierarchy(
                TypeHierarchyPrepareParams(server.getDocumentIdentifier(file), position),
            )
        }?.firstOrNull()

    /** The types satisfying an interface and the interfaces inheriting all of its methods. */
    fun subtypes(project: Project, item: TypeHierarchyItem, timeoutMs: Int = TIMEOUT_MS): List<TypeHierarchyItem> =
        request(project, timeoutMs) { _, languageServer ->
            languageServer.textDocumentService.typeHierarchySubtypes(TypeHierarchySubtypesParams(item))
        }.orEmpty()

    /** The interfaces a struct satisfies and the structs it embeds. */
    fun supertypes(project: Project, item: TypeHierarchyItem, timeoutMs: Int = TIMEOUT_MS): List<TypeHierarchyItem> =
        request(project, timeoutMs) { _, languageServer ->
            languageServer.textDocumentService.typeHierarchySupertypes(TypeHierarchySupertypesParams(item))
        }.orEmpty()

    /**
     * The answer, or nothing: a timed-out or failed request is a missing feature of the moment, not an error of the
     * editor. The caller is a background thread: the platform's client refuses a request that would block the UI, and
     * it is right to.
     */
    private fun <T> request(project: Project, timeoutMs: Int, call: (LspServer, LanguageServer) -> CompletableFuture<T>): T? {
        if (ApplicationManager.getApplication().isDispatchThread) {
            LOG.info("zell-lsp request refused: the EDT")
            return null
        }
        val server = server(project) ?: return null
        return runCatching { server.sendRequestSync(timeoutMs) { languageServer -> call(server, languageServer) } }
            .onFailure { LOG.info("zell-lsp: ${it.javaClass.simpleName}: ${it.message}") }
            .getOrNull()
    }
}
