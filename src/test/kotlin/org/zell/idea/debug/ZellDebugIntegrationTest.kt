package org.zell.idea.debug

import com.google.gson.JsonObject
import com.intellij.execution.util.ExecUtil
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
    /** One program under the agent, initialized and waiting for its breakpoints. */
    private class Session(val dap: DapConnection, val events: LinkedBlockingQueue<Pair<String, JsonObject>>, val path: String) {
        fun request(command: String, arguments: JsonObject? = null): JsonObject = dap.request(command, arguments).get(10, TimeUnit.SECONDS)

        fun setBreakpoints(vararg lines: Int): List<JsonObject> = request("setBreakpoints", json(
            "source" to json("path" to path, "name" to "main.zl"),
            // 0-based lines of the IDE, as the handler sends them
            "breakpoints" to lines.map { ZellLineBreakpointHandler.breakpointJson(it - 1, null, null, null) },
        )).objects("breakpoints")

        fun top(threadId: Int): JsonObject =
            request("stackTrace", json("threadId" to threadId, "startFrame" to 0, "levels" to 20)).objects("stackFrames").first()

        fun locals(frame: JsonObject): Map<String?, String?> {
            val scopes = request("scopes", json("frameId" to frame.int("id"))).objects("scopes")
            return request("variables", json("variablesReference" to scopes.first().int("variablesReference")))
                .objects("variables").associate { it.string("name") to it.string("value") }
        }

        fun awaitEvent(name: String): JsonObject {
            val deadline = System.currentTimeMillis() + 15_000
            while (true) {
                val left = deadline - System.currentTimeMillis()
                val (event, body) = events.poll(left.coerceAtLeast(0), TimeUnit.MILLISECONDS) ?: throw AssertionError("no `$name` event in time")
                if (event == name) return body
            }
        }
    }

    /** Builds [program], runs it under the agent and gives [block] the session; the program's stdout when it has exited. */
    private fun debug(program: String, block: (Session) -> Unit): String? {
        val dir = System.getProperty("zell.toolchain")?.let(::File)
        val zell = dir?.let { ZellTestToolchain.tool(it, "zell") }
        if (zell == null || !zell.canExecute()) {
            println("SKIPPED $name: set ZELL_TOOLCHAIN to a directory with zell and zell-lsp")
            return null
        }
        val work = Files.createTempDirectory("zell-debug-test")
        val source = work.resolve("main.zl").also { Files.writeString(it, program.trimIndent() + "\n") }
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
                val session = Session(dap, events, ZellDebugLaunch.agentPath(source.toString()))
                val capabilities = session.request("initialize", json("adapterID" to "zell", "linesStartAt1" to true, "pathFormat" to "path"))
                assertEquals(true, capabilities.bool("supportsConfigurationDoneRequest"))
                session.request("launch", json("stopOnEntry" to false))
                session.awaitEvent("initialized")
                block(session)
                session.awaitEvent("terminated")
            }
            assertTrue(process.waitFor(10, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
            return synchronized(stdout) { stdout.toString().trim() }
        } finally {
            process.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
            runCatching { Files.deleteIfExists(binary) }
        }
    }

    fun testBreakpointVariablesStepAndExit() {
        val out = debug("""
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
        """) { s ->
            val set = s.setBreakpoints(6) // var sum = a + b
            assertEquals(set.toString(), true, set.single().bool("verified"))
            s.request("configurationDone")

            val thread = s.awaitEvent("stopped").int("threadId")!!
            val frames = s.request("stackTrace", json("threadId" to thread, "startFrame" to 0, "levels" to 20)).objects("stackFrames")
            val top = frames.first()
            assertTrue(top.toString(), top.string("name").orEmpty().contains("add"))
            assertEquals(6, top.int("line"))
            val framePath = top.getAsJsonObject("source")?.string("path").orEmpty()
            assertTrue("frame path $framePath", framePath.replace('\\', '/').endsWith("main.zl"))
            assertTrue(frames.any { it.string("name").orEmpty().contains("main") })

            val locals = s.locals(top)
            assertEquals(locals.toString(), "1", locals["a"])
            assertEquals(locals.toString(), "2", locals["b"])
            assertEquals("true", s.request("evaluate", json("expression" to "a == 1", "frameId" to top.int("id"), "context" to "watch")).string("result"))

            val localsReference = s.request("scopes", json("frameId" to top.int("id")))
                .objects("scopes").first().int("variablesReference")!!
            val modified = s.request("setVariable", json(
                "variablesReference" to localsReference,
                "name" to "a",
                "value" to "42",
            ))
            assertEquals("42", modified.string("value"))
            assertEquals("42", s.locals(top)["a"])

            s.request("next", json("threadId" to thread))
            assertEquals(7, s.top(s.awaitEvent("stopped").int("threadId")!!).int("line"))
            s.request("continue", json("threadId" to thread))
        } ?: return
        assertEquals("zell 44", out)
    }

    /**
     * Two tasks of the same async function run concurrently. A step over `await` stays in the task it started in
     * (the other task's breakpoint does not take it over), the locals after the `await` are that task's, and both
     * tasks are threads of the protocol.
     */
    fun testAsyncTasksStepOverAwait() {
        val out = debug("""
            namespace dbg

            import io

            async func Work(id int, delayMs int) int {
                var before = id * 10
                await task.Delay(delayMs)
                var after = before + 1
                return after
            }

            async func main() {
                var a = Work(1, 50)
                var b = Work(2, 10)
                var (ra, rb) = await task.All(a, b)
                println(ra, rb)
            }
        """) { s ->
            s.setBreakpoints(6) // var before = id * 10
            s.request("configurationDone")

            // the first task to reach the line, and who it is
            val first = s.awaitEvent("stopped").int("threadId")!!
            val id = s.locals(s.top(first))["id"]!!
            s.setBreakpoints() // only the steps from here on

            s.request("next", json("threadId" to first)) // to the await
            val atAwait = s.awaitEvent("stopped")
            assertEquals(first, atAwait.int("threadId"))
            assertEquals(7, s.top(first).int("line"))

            s.request("next", json("threadId" to first)) // over the await: the task suspends, the other one runs
            val resumed = s.awaitEvent("stopped")
            assertEquals(resumed.toString(), "step", resumed.string("reason"))
            // zell 0.1.0-rc.3: the task comes back from the await under another thread id, so the task is told by its locals
            val stoppedIn = resumed.int("threadId")!!
            if (stoppedIn != first) println("the task resumed as thread $stoppedIn (was $first)")
            val frame = s.top(stoppedIn)
            assertEquals(8, frame.int("line"))
            val locals = s.locals(frame)
            assertEquals("the step continues in its own task: $locals", id, locals["id"])
            assertEquals(locals.toString(), (id.toInt() * 10).toString(), locals["before"])
            assertTrue(s.request("threads").objects("threads").any { it.int("id") == stoppedIn })

            s.request("continue", json("threadId" to stoppedIn))
        } ?: return
        assertEquals("11 21", out)
    }
}
