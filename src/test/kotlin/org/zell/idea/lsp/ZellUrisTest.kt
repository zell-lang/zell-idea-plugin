package org.zell.idea.lsp

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * zell-lsp sends `file:///c%3A/w/src/main.zl`; [com.intellij.openapi.vfs.VirtualFileManager] resolves neither the escapes
 * nor, on some platforms, the case of the drive letter.
 */
class ZellUrisTest {
    @Test
    fun `the percent-encoded drive letter is decoded`() {
        assertEquals("file:///c:/w/src/main.zl", ZellUris.decode("file:///c%3A/w/src/main.zl"))
    }

    @Test
    fun `an uppercase drive letter and spaces are decoded`() {
        assertEquals("file:///C:/Program Files/zell/std/io.zl", ZellUris.decode("file:///C%3A/Program%20Files/zell/std/io.zl"))
    }

    @Test
    fun `several escaped bytes make one character`() {
        assertEquals("file:///c:/w/пример.zl", ZellUris.decode("file:///c%3A/w/%D0%BF%D1%80%D0%B8%D0%BC%D0%B5%D1%80.zl"))
    }

    @Test
    fun `a plain URI is left as it is`() {
        assertEquals("file:///C:/w/src/main.zl", ZellUris.decode("file:///C:/w/src/main.zl"))
    }

    @Test
    fun `a plus is a plus, not a space`() {
        assertEquals("file:///C:/w/a+b.zl", ZellUris.decode("file:///C:/w/a+b.zl"))
    }

    @Test
    fun `a malformed escape is left as it is`() {
        assertEquals("file:///C:/w/%zz%4.zl", ZellUris.decode("file:///C:/w/%zz%4.zl"))
        assertEquals("file:///C:/w/100%.zl", ZellUris.decode("file:///C:/w/100%.zl"))
    }

    @Test
    fun `an escape at the end of the URI is left alone`() {
        assertEquals("file:///C:/w/%4", ZellUris.decode("file:///C:/w/%4"))
    }
}
