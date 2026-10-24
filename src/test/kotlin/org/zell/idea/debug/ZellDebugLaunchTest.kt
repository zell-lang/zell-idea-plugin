package org.zell.idea.debug

import com.intellij.openapi.util.SystemInfo
import junit.framework.TestCase

class ZellDebugLaunchTest : TestCase() {
    fun testListeningAddress() {
        val address = ZellDebugLaunch.listeningAddress("zell-debug: listening on 127.0.0.1:54226")!!
        assertEquals("127.0.0.1", address.hostString)
        assertEquals(54226, address.port)
        assertNull(ZellDebugLaunch.listeningAddress("Hello, Zell!"))
    }

    fun testAgentPath() {
        if (SystemInfo.isWindows) {
            assertEquals("""\\?\C:\work\main.zl""", ZellDebugLaunch.agentPath("C:/work/main.zl"))
            assertEquals("""\\?\C:\work\main.zl""", ZellDebugLaunch.agentPath("""\\?\C:\work\main.zl"""))
            assertEquals("""C:\work\main.zl""", ZellDebugLaunch.localPath("""\\?\C:\work\main.zl"""))
        } else {
            assertEquals("/work/main.zl", ZellDebugLaunch.agentPath("/work/main.zl"))
            assertEquals("/work/main.zl", ZellDebugLaunch.localPath("/work/main.zl"))
        }
    }

    fun testBreakpointJson() {
        assertEquals(mapOf("line" to 6), ZellLineBreakpointHandler.breakpointJson(5, " ", "", null))
        assertEquals(
            mapOf("line" to 1, "condition" to "x > 2", "hitCondition" to "3", "logMessage" to "x = {x}"),
            ZellLineBreakpointHandler.breakpointJson(0, "x > 2", ">= 3", " x = {x} "),
        )
    }

    fun testHitCount() {
        assertEquals(3, ZellLineBreakpointHandler.hitCount("3"))
        assertEquals(3, ZellLineBreakpointHandler.hitCount(">= 3"))
        assertNull(ZellLineBreakpointHandler.hitCount("% 10"))
        assertNull(ZellLineBreakpointHandler.hitCount("0"))
        assertNull(ZellLineBreakpointHandler.hitCount(""))
    }
}
