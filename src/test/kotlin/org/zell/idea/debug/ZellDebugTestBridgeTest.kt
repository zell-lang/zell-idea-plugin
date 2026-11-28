package org.zell.idea.debug

import junit.framework.TestCase
import java.nio.file.Path

class ZellDebugTestBridgeTest : TestCase() {
    fun testArgumentsFilterOneNamedTestAndWaitForDebugger() {
        val target = Path.of("C:/project with spaces")
        assertEquals(
            listOf("test", target.toString(), "--filter", "^TestHTTP$", "--debug", "--port", "0", "--wait"),
            ZellDebugTestBridge.arguments(target, "TestHTTP"),
        )
    }

    fun testFilterAnchorsTheWholeTestName() {
        assertEquals("^TestCase$", ZellDebugTestBridge.filterFor("TestCase"))
    }
}
