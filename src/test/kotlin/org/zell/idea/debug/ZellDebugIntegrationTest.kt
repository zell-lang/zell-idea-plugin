package org.zell.idea.debug

import com.google.gson.JsonObject
import com.intellij.execution.util.ExecUtil
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.zell.idea.ZellTestToolchain
import org.zell.idea.run.ZellCommand
import org.zell.idea.run.ZellRunConfiguration
import org.zell.idea.run.ZellRunConfigurationType
import java.io.File
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The debug launch against the real toolchain (`-Dzell.toolchain`, Gradle: env ZELL_TOOLCHAIN): `zell build`, the
 * binary under the agent, the port from stderr, then DAP over the socket with the plugin's client. Skipped with a
 * message when the toolchain is not set.
 */
class ZellDebugIntegrationTest : BasePlatformTestCase() {
    private val program = """
        namespace dbg

        import io

        func add(a int, b int) int {
            var sum = a + b
            return sum
        }

        func main() {
            var xs = [1, 2, 3]
            var name = "zell"
            var total = add(xs[0], 2)
            println(name, total)
        }

    """.trimIndent()

    fun testBreakpointVariablesStepAndExit() {
        val dir = System.getProperty("zell.toolchain")?.let(::File)
        val zell = dir?.let { ZellTestToolchain.tool(it, "zell") }
        if (zell == null || !zell.canExecute()) {
            println("SKIPPED $name: set ZELL_TOOLCHAIN to a directory with zell and zell-lsp")
            return
        }
        val work = Files.createTempDirectory("zell-debug-test")
        val source = work.resolve("main.zl").also { Files.writeString(it, program) }
        val configuration = ZellRunConfigurationType.getInstance().factory.createTemplateConfiguration(project) as ZellRunConfiguration
        configuration.command = ZellCommand.RUN
        configuration.target = source.toString()
        configuration.workingDirectory = work.toString()

        val binary = ZellDebugLaunch.tempBinary()
        val build = ExecUtil.execAndGetOutput(ZellDebugLaunch.buildCommandLine(configuration, zell.toPath(), binary), 120_000)
        assertEquals(build.stderr, 0, build.exitCode)

        val process = ZellDebugLaunch.programCommandLine(configuration, binary).createProcess()
        val stdout = StringBuilder()
        Thread { process.inputStream.bufferedReader().forEachLine { synchronized(stdout) { stdout.appendLine(it) } } }.apply { isDaemon = true }.start()
        val events = LinkedBlockingQueue<Pair<String, JsonObject>>()
        try {
            val address = ZellDebugLaunch.watchStderr(process.errorStream) {}.get(30, TimeUnit.SECONDS)
            val (socket, dap) = ZellDebugLaunch.connect(address, object : DapConnection.Listener {
                override fun event(event: String, body: JsonObject) {
                    events.add(event to body)
                }
            })
            socket.use {
                dap.start("test")
                val capabilities = dap.request("initialize", json("adapterID" to "zell", "linesStartAt1" to true, "pathFormat" to "path")).get(10, TimeUnit.SECONDS)
                assertEquals(true, capabilities.bool("supportsConfigurationDoneRequest"))
                dap.request("launch", json("stopOnEntry" to false)).get(10, TimeUnit.SECONDS)
                awaitEvent(events, "initialized")

                // line 6 is `var sum = a + b` (1-based in the protocol); the path as the IDE sends it
                val path = ZellDebugLaunch.agentPath(source.toString())
                val set = dap.request("setBreakpoints", json(
                    "source" to json("path" to path, "name" to "main.zl"),
                    "breakpoints" to listOf(ZellLineBreakpointHandler.breakpointJson(5, null, null, null)),
                )).get(10, TimeUnit.SECONDS)
                assertEquals(set.toString(), true, set.objects("breakpoints").single().bool("verified"))
                dap.request("configurationDone").get(10, TimeUnit.SECONDS)

                val stop = awaitEvent(events, "stopped")
                val thread = stop.int("threadId")!!
                val frames = dap.request("stackTrace", json("threadId" to thread, "startFrame" to 0, "levels" to 20)).get(10, TimeUnit.SECONDS).objects("stackFrames")
                val top = frames.first()
                assertTrue(top.toString(), top.string("name").orEmpty().contains("add"))
                assertEquals(6, top.int("line"))
                val framePath = top.getAsJsonObject("source")?.string("path").orEmpty()
                assertTrue("frame path $framePath", framePath.replace('\\', '/').endsWith("main.zl"))
                assertTrue(frames.any { it.string("name").orEmpty().contains("main") })

                val scopes = dap.request("scopes", json("frameId" to top.int("id"))).get(10, TimeUnit.SECONDS).objects("scopes")
                val locals = dap.request("variables", json("variablesReference" to scopes.first().int("variablesReference"))).get(10, TimeUnit.SECONDS)
                    .objects("variables").associate { it.string("name") to it.string("value") }
                assertEquals(locals.toString(), "1", locals["a"])
                assertEquals(locals.toString(), "2", locals["b"])

                val evaluated = dap.request("evaluate", json("expression" to "a == 1", "frameId" to top.int("id"), "context" to "watch")).get(10, TimeUnit.SECONDS)
                assertEquals("true", evaluated.string("result"))

                dap.request("next", json("threadId" to thread)).get(10, TimeUnit.SECONDS)
                val stepped = awaitEvent(events, "stopped")
                val after = dap.request("stackTrace", json("threadId" to stepped.int("threadId"), "startFrame" to 0, "levels" to 1)).get(10, TimeUnit.SECONDS).objects("stackFrames").first()
                assertEquals(7, after.int("line"))

                dap.request("continue", json("threadId" to thread)).get(10, TimeUnit.SECONDS)
                awaitEvent(events, "terminated")
            }
            assertTrue(process.waitFor(10, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
            assertEquals("zell 3", synchronized(stdout) { stdout.toString().trim() })
        } finally {
            process.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
            runCatching { Files.deleteIfExists(binary) }
        }
    }

    private fun awaitEvent(events: LinkedBlockingQueue<Pair<String, JsonObject>>, name: String): JsonObject {
        val deadline = System.currentTimeMillis() + 15_000
        while (true) {
            val left = deadline - System.currentTimeMillis()
            val (event, body) = events.poll(left.coerceAtLeast(0), TimeUnit.MILLISECONDS) ?: fail("no `$name` event in time").let { error("unreachable") }
            if (event == name) return body
        }
    }
}
