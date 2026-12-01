package org.zell.idea.lsp

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.zell.idea.psi.ZellInterfaceDecl
import org.zell.idea.psi.ZellStructDecl

/**
 * What the caret is on, as the server is asked about it: zell-lsp knows names, not keywords, so a caret on `interface`
 * or on a method's `func` must still send the offset of the name (found live: the keyword answered with no
 * implementations at all).
 */
class ZellDeclarationsTest : BasePlatformTestCase() {
    private val text = """
        namespace a

        interface Shape {
            func Area() float
        }

        struct Circle {
            R float
        }
    """.trimIndent()

    private fun at(marker: String): ZellDeclarations.Declaration? {
        myFixture.configureByText("a.zl", text)
        val offset = text.indexOf(marker)
        check(offset >= 0) { "no $marker in the fixture" }
        return ZellDeclarations.at(myFixture.file.findElementAt(offset))
    }

    fun testInterfaceKeywordAsksAboutTheName() {
        val declaration = at("interface") ?: error("no declaration at the keyword")
        assertInstanceOf(declaration.declaration, ZellInterfaceDecl::class.java)
        assertEquals(text.indexOf("Shape"), declaration.nameOffset)
    }

    fun testInterfaceNameAsksAboutItself() {
        val declaration = at("Shape") ?: error("no declaration at the name")
        assertInstanceOf(declaration.declaration, ZellInterfaceDecl::class.java)
        assertEquals(text.indexOf("Shape"), declaration.nameOffset)
    }

    fun testInterfaceMethodAsksAboutTheMethodName() {
        for (marker in listOf("func Area", "Area")) {
            val declaration = at(marker) ?: error("no declaration at $marker")
            assertInstanceOf(declaration.declaration, ZellInterfaceDecl::class.java)
            assertEquals(text.indexOf("Area"), declaration.nameOffset)
        }
    }

    fun testStructNameAsksAboutTheStruct() {
        val declaration = at("Circle") ?: error("no declaration at the struct name")
        assertInstanceOf(declaration.declaration, ZellStructDecl::class.java)
        assertEquals(text.indexOf("Circle"), declaration.nameOffset)
    }

    fun testAFieldOrATypeIsNotADeclaration() {
        assertNull(at("float"))
        assertNull(at("R float"))
    }
}
