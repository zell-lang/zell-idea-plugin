package org.zell.idea.lsp

import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.jsonrpc.messages.Either

/**
 * One place a navigation answer points at: the file (an LSP URI) and a 0-based position in it. What is left of a
 * `Location` or a `LocationLink` before anything touches PSI.
 */
data class ZellTarget(val uri: String, val line: Int, val character: Int)

/**
 * The targets of `textDocument/definition` and `textDocument/implementation`, in both shapes LSP allows for them
 * (`Location`s and, since 3.14, `LocationLink`s), and the type hierarchy items that name the same kinds of places.
 */
object ZellTargets {
    /** Reads an answer, keeping the order the server gave; a server that sends both shapes sends one of them. */
    fun of(result: Either<out List<Location>, out List<LocationLink>>?): List<ZellTarget> {
        if (result == null) return emptyList()
        return if (result.isLeft) targetsOfLocations(result.left.orEmpty()) else targetsOfLinks(result.right.orEmpty())
    }

    /**
     * The name of each hierarchy item, not its whole declaration: `targetSelectionRange` (or the item's
     * `selectionRange`) is the name, so the caret lands on it.
     */
    fun ofItems(items: List<TypeHierarchyItem>?): List<ZellTarget> = items.orEmpty().mapNotNull { item ->
        val start = item.selectionRange?.start ?: item.range?.start ?: return@mapNotNull null
        val uri = item.uri ?: return@mapNotNull null
        ZellTarget(uri, start.line, start.character)
    }

    /**
     * What Ctrl+click on a name goes to: the definition when the server knows one, the implementations otherwise.
     * zell-lsp has no definition for an interface name or an interface method — the declaration is the answer to its
     * own name — but it knows every type that satisfies the interface, which is what the click should reach.
     */
    fun definitionOrImplementation(definition: List<ZellTarget>, implementation: List<ZellTarget>): List<ZellTarget> =
        definition.ifEmpty { implementation }

    private fun targetsOfLocations(locations: List<Location>): List<ZellTarget> =
        locations.map { location ->
            ZellTarget(location.uri, location.range.start.line, location.range.start.character)
        }

    /**
     * `targetSelectionRange` points at the name in the target file; a server that sends only `targetRange` still gives
     * a usable target.
     */
    private fun targetsOfLinks(links: List<LocationLink>): List<ZellTarget> = links.mapNotNull { link ->
        val range = link.targetSelectionRange ?: link.targetRange ?: return@mapNotNull null
        val uri = link.targetUri ?: return@mapNotNull null
        ZellTarget(uri, range.start.line, range.start.character)
    }
}
