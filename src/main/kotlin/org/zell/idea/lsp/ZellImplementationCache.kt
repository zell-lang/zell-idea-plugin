package org.zell.idea.lsp

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.SymbolKind
import org.zell.idea.psi.ZellInterfaceDecl
import org.zell.idea.psi.ZellNamedElement
import org.zell.idea.psi.ZellStructDecl
import org.zell.idea.psi.ZellTopLevelDecl
import java.util.concurrent.ConcurrentHashMap

/**
 * The other side of "implements" for the gutter of a file: "implements Shape" at a struct, "implemented by Circle,
 * Rect" at an interface.
 *
 * A line marker is asked about every leaf of every file the daemon walks, so it may never wait for the server: [info]
 * only hands out what is known, and when the text of the file changed since the last answer it schedules the
 * computation in the background and returns the stale map — a marker that never blinks away while the user types is
 * worth more than one that is a keystroke ahead. When the answers are in, the daemon of the file is restarted and the
 * markers appear.
 *
 * A declaration is keyed by its name, which is unique at the top level of a Zell file, and an entry is invalidated by
 * the modification stamp of the document: a PSI change of the file is a text change, and the stamp is what the daemon
 * and the LSP answers are pinned to.
 */
@Service(Service.Level.PROJECT)
class ZellImplementationCache(private val project: Project) {
    /** What the gutter says at a declaration, and where a click on the icon goes. */
    class Info(val tooltip: String, val targets: List<ZellTarget>)

    private class Entry(val stamp: Long, val info: Map<String, Info>)

    private class Declaration(val name: String, val interfaceSide: Boolean, val position: Position)

    /** By file URL; the declaration key is the name, [Declaration] explains why. */
    private val entries = ConcurrentHashMap<String, Entry>()

    /** The files a computation is running for: one at a time, whatever how often the daemon asks. */
    private val computing = ConcurrentHashMap.newKeySet<String>()

    /** What is known about the declarations of [file] at [stamp] (its document's modification stamp). */
    fun info(file: VirtualFile, stamp: Long): Map<String, Info> {
        val entry = entries[file.url]
        if (entry?.stamp != stamp && computing.add(file.url)) {
            ApplicationManager.getApplication().executeOnPooledThread { compute(file, stamp) }
        }
        return entry?.info.orEmpty()
    }

    /**
     * Both sides of the relation in one pass over the declarations of the file: `typeHierarchy/subtypes` of an
     * interface and `typeHierarchy/supertypes` of a struct (`textDocument/implementation` has the answer only from the
     * interface side, and its place in the gutter is taken by the hierarchy that names both ends).
     */
    private fun compute(file: VirtualFile, stamp: Long) {
        try {
            if (project.isDisposed || !file.isValid) return
            val declarations = ReadAction.compute<List<Declaration>, RuntimeException> { declarations(file, stamp) }
            val info = HashMap<String, Info>()
            for (declaration in declarations) {
                if (project.isDisposed) return
                val item = ZellLsp.prepareTypeHierarchy(project, file, declaration.position) ?: continue
                val related = if (declaration.interfaceSide) ZellLsp.subtypes(project, item) else ZellLsp.supertypes(project, item)
                // An interface is "implemented by" structs and enums, not by the interfaces that inherit its methods;
                // a struct "implements" interfaces, not the structs it embeds.
                val otherSide = related.filter {
                    if (declaration.interfaceSide) it.kind != SymbolKind.Interface else it.kind == SymbolKind.Interface
                }
                val names = otherSide.mapNotNull { it.name }.distinct()
                if (names.isEmpty()) continue
                info[declaration.name] = Info(tooltip(declaration.interfaceSide, names), ZellTargets.ofItems(otherSide))
            }
            entries[file.url] = Entry(stamp, info)
            refresh(file)
        } finally {
            computing.remove(file.url)
        }
    }

    /** The declarations the gutter can mark, with the position of their name; only when the text is still at [stamp]. */
    private fun declarations(file: VirtualFile, stamp: Long): List<Declaration> {
        val document = FileDocumentManager.getInstance().getDocument(file) ?: return emptyList()
        // The text moved on while the answer was on its way: the daemon asks again, and that answer wins.
        if (document.modificationStamp != stamp) return emptyList()
        val psi: PsiFile = PsiManager.getInstance(project).findFile(file) ?: return emptyList()
        val out = ArrayList<Declaration>()
        for (element in psi.children) {
            // `top_level_decl` wraps each declaration (grammar/zell.bnf: attributes and one declaration).
            val declarations = if (element is ZellTopLevelDecl) element.children.toList() else listOf(element)
            for (declaration in declarations) {
                val named = declaration as? ZellNamedElement ?: continue
                val interfaceSide = when (named) {
                    is ZellInterfaceDecl -> true
                    is ZellStructDecl -> false
                    else -> continue
                }
                val name = named.name ?: continue
                val position = ZellPsiTargets.positionAt(document, named.nameIdentifier?.textOffset ?: continue) ?: continue
                out += Declaration(name, interfaceSide, position)
                if (out.size >= MAX_DECLARATIONS) return out
            }
        }
        return out
    }

    /** The markers of a file are built while it is highlighted: the ones of the new answers need a fresh pass. */
    private fun refresh(file: VirtualFile) {
        if (ApplicationManager.getApplication().isUnitTestMode) return
        ApplicationManager.getApplication().invokeLater({
            if (project.isDisposed || !file.isValid) return@invokeLater
            PsiManager.getInstance(project).findFile(file)?.let { DaemonCodeAnalyzer.getInstance(project).restart(it) }
        }, project.disposed)
    }

    private fun tooltip(interfaceSide: Boolean, names: List<String>): String {
        val listed = names.take(MAX_NAMES).joinToString(", ") + if (names.size > MAX_NAMES) "…" else ""
        return if (interfaceSide) "implemented by $listed" else "implements $listed"
    }

    companion object {
        private const val MAX_DECLARATIONS = 300
        private const val MAX_NAMES = 5

        fun getInstance(project: Project): ZellImplementationCache = project.service()
    }
}
