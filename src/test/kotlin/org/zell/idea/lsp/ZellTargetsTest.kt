package org.zell.idea.lsp

import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Both shapes of a navigation answer, without a server: `textDocument/definition` and `textDocument/implementation`
 * answer in the same two shapes, and both are read here.
 */
class ZellTargetsTest {
    private fun range(line: Int, character: Int, endLine: Int = line, endCharacter: Int = character) =
        Range(Position(line, character), Position(endLine, endCharacter))

    private fun locations(vararg places: Pair<String, Range>) =
        Either.forLeft<List<Location>, List<LocationLink>>(places.map { (uri, range) -> Location(uri, range) })

    private fun links(vararg places: LocationLink) = Either.forRight<List<Location>, List<LocationLink>>(places.toList())

    private fun link(uri: String, target: Range, selection: Range?): LocationLink {
        val link = LocationLink()
        link.targetUri = uri
        link.targetRange = target
        // lsp4j checks the argument of the setter for null, and a server may leave the selection range out.
        if (selection != null) link.targetSelectionRange = selection
        return link
    }

    @Test
    fun `definition locations point at the start of their range`() {
        assertEquals(
            listOf(
                ZellTarget("file:///C:/w/src/main.zl", 4, 8),
                ZellTarget("file:///C:/w/src/main.zl", 10, 0),
            ),
            ZellTargets.of(locations("file:///C:/w/src/main.zl" to range(4, 8, 4, 12), "file:///C:/w/src/main.zl" to range(10, 0))),
        )
    }

    @Test
    fun `implementation locations keep the order and the files the server gave`() {
        assertEquals(
            listOf(
                ZellTarget("file:///C:/w/src/shapes.zl", 20, 7),
                ZellTarget("file:///C:/w/src/more.zl", 3, 7),
            ),
            ZellTargets.of(
                locations(
                    "file:///C:/w/src/shapes.zl" to range(20, 7, 20, 13),
                    "file:///C:/w/src/more.zl" to range(3, 7, 3, 9),
                ),
            ),
        )
    }

    @Test
    fun `a link points at the name, not at the whole declaration`() {
        assertEquals(
            listOf(ZellTarget("file:///C:/w/src/library.zl", 21, 6)),
            ZellTargets.of(links(link("file:///C:/w/src/library.zl", range(20, 0, 23, 1), range(21, 6, 21, 10)))),
        )
    }

    @Test
    fun `implementation links point at the name of each implementing method`() {
        assertEquals(
            listOf(
                ZellTarget("file:///C:/w/src/shapes.zl", 9, 9),
                ZellTarget("file:///C:/w/src/shapes.zl", 26, 9),
            ),
            ZellTargets.of(
                links(
                    link("file:///C:/w/src/shapes.zl", range(9, 4, 11, 5), range(9, 9, 9, 13)),
                    link("file:///C:/w/src/shapes.zl", range(26, 4, 28, 5), range(26, 9, 26, 13)),
                ),
            ),
        )
    }

    @Test
    fun `a link without a selection range falls back to its target range`() {
        assertEquals(
            listOf(ZellTarget("file:///C:/w/src/library.zl", 7, 2)),
            ZellTargets.of(links(link("file:///C:/w/src/library.zl", range(7, 2, 9, 0), null))),
        )
    }

    @Test
    fun `no answer and an empty answer give no targets`() {
        assertTrue(ZellTargets.of(null as Either<out List<Location>, out List<LocationLink>>?).isEmpty())
        assertTrue(ZellTargets.of(Either.forLeft<List<Location>, List<LocationLink>>(emptyList())).isEmpty())
        assertTrue(ZellTargets.of(Either.forRight<List<Location>, List<LocationLink>>(emptyList())).isEmpty())
    }

    @Test
    fun `hierarchy items point at the name of the type`() {
        fun item(name: String, line: Int, character: Int) = TypeHierarchyItem(
            name,
            SymbolKind.Struct,
            "file:///C:/w/src/shapes.zl",
            range(line, 0, line + 5, 1),
            range(line, character, line, character + name.length),
        )
        assertEquals(
            listOf(
                ZellTarget("file:///C:/w/src/shapes.zl", 2, 7),
                ZellTarget("file:///C:/w/src/shapes.zl", 8, 7),
            ),
            ZellTargets.ofItems(listOf(item("Circle", 2, 7), item("Rect", 8, 7))),
        )
        assertTrue(ZellTargets.ofItems(null).isEmpty())
    }

    @Test
    fun `the definition wins when the server knows one`() {
        val definition = listOf(ZellTarget("file:///C:/w/src/shapes.zl", 2, 7))
        val implementation = listOf(ZellTarget("file:///C:/w/src/other.zl", 8, 7))
        assertEquals(definition, ZellTargets.definitionOrImplementation(definition, implementation))
    }

    @Test
    fun `implementations are the answer when the definition is empty`() {
        val implementation = listOf(ZellTarget("file:///C:/w/src/other.zl", 8, 7))
        assertEquals(implementation, ZellTargets.definitionOrImplementation(emptyList(), implementation))
    }

    @Test
    fun `nothing is the answer when both are empty`() {
        assertTrue(ZellTargets.definitionOrImplementation(emptyList(), emptyList()).isEmpty())
    }
}
