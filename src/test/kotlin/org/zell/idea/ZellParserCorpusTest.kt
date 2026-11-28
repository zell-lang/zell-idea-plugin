package org.zell.idea

import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.ParsingTestCase
import org.zell.idea.parser.ZellParserDefinition
import java.io.File

/**
 * The mandatory corpus test (CLAUDE.md): the PSI parser must accept every
 * file the compiler accepts. Parses all `.zl` files of examples/, tests/spec/
 * and std/ of the zell checkout in build/zell (tools/sync-zell.sh) and
 * fails on any PsiErrorElement.
 *
 * Skipped: files whose first line marks a lexer diagnostic, and four known
 * parser-negative diagnostics fixtures. Those four explicitly exercise
 * syntax errors and parser recovery, so their PSI is expected to contain
 * errors; semantic-error fixtures still have to parse without PSI errors.
 */
class ZellParserCorpusTest : ParsingTestCase("", "zl", ZellParserDefinition()) {

    override fun getTestDataPath(): String = "src/test/testData"

    fun testCorpus() {
        val root = File(System.getProperty("zell.corpus") ?: "build/zell")
        assertTrue("zell corpus not found at ${root.absolutePath}: run tools/sync-zell.sh", File(root, "examples").isDirectory)

        val files = listOf("examples", "tests/spec", "std")
            .map { File(root, it) }
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "zl" }.toList() }
            .sortedBy { it.path }
        assertTrue("no .zl files under ${root.absolutePath}", files.size > 100)

        val failures = ArrayList<String>()
        var parsed = 0
        var skippedLexer = 0
        var skippedParserErrors = 0
        for (f in files) {
            val text = f.readText().replace("\r\n", "\n")
            if (isLexicallyInvalid(text)) {
                skippedLexer++
                continue
            }
            val relativePath = f.relativeTo(root).path.replace(File.separatorChar, '/')
            if (isParserErrorFixture(relativePath, text)) {
                skippedParserErrors++
                continue
            }
            val psi = createFile(f.name, text)
            assertEquals("PSI text differs from the file: ${f.path}", text, psi.text)
            parsed++
            val errors = PsiTreeUtil.collectElementsOfType(psi, PsiErrorElement::class.java)
            if (errors.isNotEmpty()) {
                val e = errors.first()
                val offset = e.textRange.startOffset
                val line = text.substring(0, offset).count { it == '\n' } + 1
                val lineText = text.lineSequence().drop(line - 1).firstOrNull()?.trim().orEmpty()
                failures.add("${f.relativeTo(root)}:$line: ${e.errorDescription} | $lineText")
            }
        }
        println("zell corpus: $parsed files parsed, $skippedLexer skipped (lexer errors), $skippedParserErrors skipped (expected parser errors), ${failures.size} with unexpected parse errors")
        if (failures.isNotEmpty()) {
            fail(
                "${failures.size} of $parsed corpus files have parse errors:\n" +
                    failures.take(50).joinToString("\n") +
                    (if (failures.size > 50) "\n..." else ""),
            )
        }
    }

    companion object {
        /** Diagnostics of compiler/src/lexer.rs (substrings of the messages). */
        private val LEXER_ERRORS = listOf(
            "unterminated", "unknown escape sequence", "incomplete escape sequence", "empty char literal",
            "char literal must contain", "invalid digit", "literal has no digits", "float exponent has no digits",
            "invalid suffix", "unexpected character", "unicode escape", "invalid unicode scalar value", "expected `{` after",
        )

        fun isLexicallyInvalid(text: String): Boolean {
            val first = text.lineSequence().firstOrNull()?.trim() ?: return false
            if (!first.startsWith("// error:")) return false
            val message = first.removePrefix("// error:").trim()
            return LEXER_ERRORS.any { message.startsWith(it) }
        }

        /** Exact upstream syntax-error fixtures: the compiler intentionally reports parser diagnostics here. */
        private val PARSER_ERROR_FIXTURES = mapOf(
            "tests/spec/diagnostics/label_not_on_loop.zl" to "label here must be followed by a for or switch statement",
            "tests/spec/diagnostics/literal_recovers_at_brace.zl" to "expected expression, found `,`",
            "tests/spec/diagnostics/no_decrement_operator.zl" to "Zell has no --; write c.n -= 1",
            "tests/spec/diagnostics/no_increment_operator.zl" to "Zell has no ++; write i += 1",
        )

        fun isParserErrorFixture(relativePath: String, text: String): Boolean {
            val expected = PARSER_ERROR_FIXTURES[relativePath] ?: return false
            val first = text.lineSequence().firstOrNull()?.trim() ?: return false
            return first == "// error: $expected"
        }
    }

    fun testParserErrorFixtureExclusionsAreExact() {
        assertTrue(
            isParserErrorFixture(
                "tests/spec/diagnostics/no_increment_operator.zl",
                "// error: Zell has no ++; write i += 1\nfunc main() {}",
            ),
        )
        assertFalse(
            isParserErrorFixture(
                "tests/spec/diagnostics/another_fixture.zl",
                "// error: Zell has no ++; write i += 1\nfunc main() {}",
            ),
        )
        assertFalse(
            isParserErrorFixture(
                "tests/spec/diagnostics/no_increment_operator.zl",
                "// error: different diagnostic\nfunc main() {}",
            ),
        )
    }
}
