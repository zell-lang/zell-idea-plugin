package org.zell.idea.lsp

import com.intellij.psi.PsiElement
import org.zell.idea.psi.ZellFuncSignature
import org.zell.idea.psi.ZellInterfaceDecl
import org.zell.idea.psi.ZellNamedElement
import org.zell.idea.psi.ZellStructDecl

/**
 * What the caret is on, as far as the server is concerned.
 *
 * zell-lsp looks a symbol up by the offset it is given, and it knows names, not keywords: a request made with the offset
 * of the `interface` keyword finds nothing, while the name three columns later finds the interface. The action and the
 * intention therefore ask about the name of the declaration the caret is in, and about the caret itself everywhere else.
 */
internal object ZellDeclarations {
    /** A declaration with the offset of its name: what a request about it must point at. */
    class Declaration(val declaration: ZellNamedElement, val nameOffset: Int)

    /**
     * The declaration of a struct, an interface or an interface method whose name or keyword [element] is, or null
     * when the caret is on anything else (a use of a name, a function body, a field).
     */
    fun at(element: PsiElement?): Declaration? {
        val parent = element?.parent ?: return null
        return when (parent) {
            is ZellInterfaceDecl, is ZellStructDecl -> (parent as ZellNamedElement).let {
                Declaration(it, it.nameIdentifier?.textOffset ?: it.textOffset)
            }
            // `func Area() float` of an interface: the name of the method, not the keyword.
            is ZellFuncSignature -> (parent.parent as? ZellInterfaceDecl)?.let {
                Declaration(it, parent.identifier.textOffset)
            }
            else -> null
        }
    }
}
