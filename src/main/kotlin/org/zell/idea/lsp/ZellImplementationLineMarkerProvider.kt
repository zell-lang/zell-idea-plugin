package org.zell.idea.lsp

import com.intellij.codeInsight.daemon.GutterIconNavigationHandler
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.codeInsight.navigation.PsiTargetNavigator
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.psi.PsiElement
import org.zell.idea.psi.ZellInterfaceDecl
import org.zell.idea.psi.ZellNamedElement
import org.zell.idea.psi.ZellStructDecl
import java.util.function.Supplier

/**
 * The gutter icon of the interface relation: "implements Shape" at a struct that satisfies it, "implemented by Circle,
 * Rect" at the interface. The relation is invisible in the code otherwise — Zell interfaces are satisfied by their
 * methods, the `implements` clause is optional — and the server is the only place that knows it.
 *
 * The provider is asked about every leaf of the file millions of times over a session, so it never asks the server: the
 * answers come from [ZellImplementationCache], which computes them in the background once per state of the document,
 * and a click goes to the other side through a chooser when there are several.
 */
class ZellImplementationLineMarkerProvider : LineMarkerProvider {
    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? {
        // The name of a top-level struct or interface: where the icon sits and what a click asks about.
        val declaration = declarationOf(element) ?: return null
        if (ApplicationManager.getApplication().isUnitTestMode) return null
        val project = element.project
        if (project.isDefault || project.isDisposed) return null
        val file = element.containingFile?.virtualFile ?: return null
        val document = FileDocumentManager.getInstance().getCachedDocument(file) ?: return null
        val info = ZellImplementationCache.getInstance(project).info(file, document.modificationStamp)[declaration.name] ?: return null

        val tooltip = info.tooltip
        val interfaceSide = declaration is ZellInterfaceDecl
        val navigation = GutterIconNavigationHandler<PsiElement> { event, _ ->
            // The navigator runs the supplier in the background with a progress: PSI is resolved off the EDT.
            PsiTargetNavigator(Supplier<Collection<PsiElement>> {
                ZellPsiTargets.elements(project, info.targets).toList()
            }).navigate(event, tooltip, project)
        }
        return LineMarkerInfo(
            element,
            element.textRange,
            if (interfaceSide) AllIcons.Gutter.ImplementedMethod else AllIcons.Gutter.ImplementingMethod,
            { tooltip },
            navigation,
            GutterIconRenderer.Alignment.LEFT,
            { tooltip },
        )
    }

    /** The struct or interface whose name is [element]; a name inside a body is the name of something else. */
    private fun declarationOf(element: PsiElement): ZellNamedElement? {
        val parent = element.parent ?: return null
        val named = when (parent) {
            is ZellInterfaceDecl, is ZellStructDecl -> parent as ZellNamedElement
            else -> return null
        }
        return named.takeIf { it.nameIdentifier == element }
    }
}
