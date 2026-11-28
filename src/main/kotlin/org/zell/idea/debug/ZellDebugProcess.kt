package org.zell.idea.debug

import com.google.gson.JsonObject
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ExecutionConsole
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.ui.MessageType
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.io.FileUtil
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.xdebugger.XDebugProcess
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XSourcePosition
import com.intellij.xdebugger.breakpoints.XBreakpointHandler
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider
import com.intellij.xdebugger.frame.XSuspendContext
import org.jetbrains.concurrency.AsyncPromise
import org.jetbrains.concurrency.Promise
import org.zell.idea.run.ZellRunConfiguration
import org.zell.idea.toolchain.ZellToolchain
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private val LOG = logger<ZellDebugProcess>()

/**
 * A debug session of a `zell run` configuration: builds the program, starts it under the in-process agent
 * ([ZellDebugLaunch]) and talks DAP to the agent over a socket. The agent's threads are the program's tasks.
 */
class ZellDebugProcess(
    session: XDebugSession,
    private val configuration: ZellRunConfiguration,
    /** When set, the caller has built a CLI session (for example `zell test --debug`) instead of a binary. */
    private val externalCommandLine: GeneralCommandLine? = null,
) :
    XDebugProcess(session), DapConnection.Listener {

    private val handler = DebuggeeProcessHandler()
    private val lineBreakpoints = ZellLineBreakpointHandler(this)
    private val editors = ZellDebuggerEditorsProvider()

    @Volatile private var socket: Socket? = null
    @Volatile private var dap: DapConnection? = null

    /** The build, then the program: what Stop has to end. */
    @Volatile private var current: Process? = null
    @Volatile private var binary: Path? = null

    val connection: DapConnection get() = dap ?: throw DapClosedException("The debug agent is not connected")

    /** Breakpoints go to the agent as they change only after the first full list, sent on `initialized`. */
    @Volatile var configured: Boolean = false
        private set

    /** The task of the last stop: the one steps and Resume are for. */
    @Volatile var stoppedThreadId: Int? = null
        private set

    @Volatile private var exitCode: Int? = null
    private val shutdown = AtomicBoolean()
    private val stopped = AsyncPromise<Any>()

    override fun getEditorsProvider(): XDebuggerEditorsProvider = editors
    override fun getBreakpointHandlers(): Array<XBreakpointHandler<*>> = arrayOf(lineBreakpoints)
    override fun doGetProcessHandler(): ProcessHandler = handler

    /** A session started without an execution result gets a console attached to nothing. */
    override fun createConsole(): ExecutionConsole = super.createConsole().also { (it as? ConsoleView)?.attachToProcess(handler) }

    override fun sessionInitialized() {
        handler.startNotify()
        AppExecutorUtil.getAppExecutorService().execute {
            try {
                start()
            } catch (e: Exception) {
                if (!shutdown.get()) {
                    LOG.info("Debug has not started", e)
                    print("Cannot start debugging: ${errorText(e)}\n", ProcessOutputTypes.STDERR)
                    if (exitCode == null) exitCode = 1
                    session.stop()
                }
            }
        }
    }

    private fun start() {
        externalCommandLine?.let { commandLine ->
            print("> ${commandLine.commandLineString}\n", ProcessOutputTypes.SYSTEM)
            attach(commandLine.createProcess().also { current = it })
            return
        }

        val zell = ZellToolchain.zellExecutable() ?: throw IllegalStateException("The zell compiler was not found")
        val out = ZellDebugLaunch.tempBinary().also { binary = it }

        val build = ZellDebugLaunch.buildCommandLine(configuration, zell, out)
        print("> ${build.commandLineString}\n", ProcessOutputTypes.SYSTEM)
        val code = runToEnd(build)
        if (shutdown.get()) return
        if (code != 0) {
            exitCode = code
            print("The build has failed (exit code $code)\n", ProcessOutputTypes.STDERR)
            session.stop()
            return
        }

        val program = ZellDebugLaunch.programCommandLine(configuration, out)
        print("> ${program.commandLineString}\n", ProcessOutputTypes.SYSTEM)
        attach(program.createProcess().also { current = it })
    }

    /** Connects to the DAP agent announced by a running program or external Zell CLI command. */
    private fun attach(process: Process) {
        pump(process.inputStream, ProcessOutputTypes.STDOUT)
        val address = ZellDebugLaunch.watchStderr(process.errorStream) { print(it, ProcessOutputTypes.STDERR) }
        process.onExit().thenAccept { exitCode = it.exitValue() }
        val (s, connection) = ZellDebugLaunch.connect(address.get(), this)
        socket = s
        dap = connection
        if (shutdown.get()) return
        connection.start()
        connection.request("initialize", json(
            "clientID" to "intellij", "clientName" to "IntelliJ Platform", "adapterID" to "zell", "locale" to "en-us",
            "pathFormat" to "path", "linesStartAt1" to true, "columnsStartAt1" to true,
            "supportsVariableType" to true, "supportsVariablePaging" to true, "supportsRunInTerminalRequest" to false,
        )).thenCompose {
            // the agent runs in the program, which is started already: `launch` only acknowledges it
            connection.request("launch", json("stopOnEntry" to false))
        }.exceptionally { error ->
            if (!shutdown.get()) {
                print("Cannot start debugging: ${errorText(error)}\n", ProcessOutputTypes.STDERR)
                session.stop()
            }
            null
        }
    }

    /** Runs [line] with its output in the console; the exit code. Stop ends it through [current]. */
    private fun runToEnd(line: GeneralCommandLine): Int {
        val process = line.createProcess().also { current = it }
        val readers = listOf(pump(process.inputStream, ProcessOutputTypes.STDOUT), pump(process.errorStream, ProcessOutputTypes.STDERR))
        val code = process.waitFor()
        readers.forEach { it.join(2_000) }
        return code
    }

    private fun pump(stream: InputStream, type: Key<*>): Thread =
        Thread({
            runCatching {
                stream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buffer = CharArray(8192)
                    while (true) {
                        val n = reader.read(buffer)
                        if (n < 0) break
                        print(String(buffer, 0, n), type)
                    }
                }
            }
        }, "zell debuggee output").apply { isDaemon = true; start() }

    // --- events of the agent ---

    override fun event(event: String, body: JsonObject) {
        when (event) {
            "initialized" -> configure()
            "stopped" -> stoppedEvent(body)
            "continued" -> if (!session.isStopped) session.sessionResumed()
            "output" -> output(body)
            "exited" -> exitCode = body.int("exitCode")
            "terminated" -> AppExecutorUtil.getAppExecutorService().execute { shutdown(programGone = true) }
        }
    }

    override fun closed() {
        AppExecutorUtil.getAppExecutorService().execute { shutdown(programGone = true) }
    }

    private fun configure() {
        configured = true
        lineBreakpoints.sendAll()
            .handle { _, _ -> null }
            .thenCompose { connection.request("configurationDone") }
            .exceptionally { error -> LOG.info("configurationDone: ${errorText(error)}"); null }
    }

    private fun stoppedEvent(body: JsonObject) {
        val threadId = body.int("threadId")
        stoppedThreadId = threadId
        lineBreakpoints.clearTemporary()
        val threads = connection.request("threads").thenApply { answer ->
            answer.objects("threads").mapNotNull { thread -> thread.int("id")?.let { it to thread.string("name").orEmpty() } }
        }
        val top = if (threadId == null) CompletableFuture.completedFuture(emptyList()) else stackTrace(threadId, 0, FIRST_FRAMES)
        threads.thenCombine(top) { list, frames -> list to frames }.whenComplete { result, error ->
            if (error != null) return@whenComplete LOG.info("Cannot show the stop: ${errorText(error)}")
            val (list, frames) = result
            val active = threadId ?: list.firstOrNull()?.first
            val context = ZellSuspendContext(this, list.ifEmpty { listOfNotNull(active?.let { it to "Task $it" }) }, active, frames)
            reached(context, body, frames.firstOrNull())
        }
    }

    /** A breakpoint of the IDE when the stop is one: the platform then logs, counts and decides whether to stay suspended. */
    private fun reached(context: ZellSuspendContext, body: JsonObject, top: JsonObject?) {
        val breakpoint = body.getAsJsonArray("hitBreakpointIds")?.firstNotNullOfOrNull { lineBreakpoints.find(it.asInt) }
            ?: if (body.string("reason") == "breakpoint" && top != null) lineBreakpoints.at(top) else null
        if (breakpoint == null) return session.positionReached(context)
        if (!session.breakpointReached(breakpoint, null, context)) resume(context)
    }

    private fun output(body: JsonObject) {
        val text = body.string("output") ?: return
        when (body.string("category")) {
            "telemetry" -> Unit
            "stderr" -> print(text, ProcessOutputTypes.STDERR)
            "stdout" -> print(text, ProcessOutputTypes.STDOUT)
            // logpoints come as `console`
            else -> print(text, ProcessOutputTypes.SYSTEM)
        }
    }

    fun print(text: String, type: Key<*>) = handler.notifyTextAvailable(text, type)

    // --- requests of the frames and values ---

    fun stackTrace(threadId: Int, startFrame: Int, levels: Int): CompletableFuture<List<JsonObject>> =
        connection.request("stackTrace", json("threadId" to threadId, "startFrame" to startFrame, "levels" to levels), REQUEST_TIMEOUT_MS)
            .thenApply { it.objects("stackFrames") }

    fun evaluate(expression: String, frameId: Int?, context: String): CompletableFuture<JsonObject> =
        connection.request("evaluate", json("expression" to expression, "frameId" to frameId, "context" to context), REQUEST_TIMEOUT_MS)

    /** DAP setVariable edits a local or a scalar child in its parent scope/value. */
    fun setVariable(variablesReference: Int, name: String, value: String): CompletableFuture<JsonObject> =
        connection.request(
            "setVariable",
            json("variablesReference" to variablesReference, "name" to name, "value" to value),
            REQUEST_TIMEOUT_MS,
        )

    /** A path of the agent (relative to the build directory when it is not absolute) as a path of this machine. */
    fun localPath(agentPath: String): String {
        val path = ZellDebugLaunch.localPath(agentPath)
        val file = Path.of(path)
        if (file.isAbsolute) return path
        return configuration.workDir()?.resolve(file)?.normalize()?.toString() ?: path
    }

    // --- commands of the IDE ---

    private fun threadOf(context: XSuspendContext?): Int? = (context as? ZellSuspendContext)?.activeThreadId ?: stoppedThreadId

    override fun resume(context: XSuspendContext?) {
        connection.request("continue", json("threadId" to (threadOf(context) ?: 0)))
    }

    override fun startStepOver(context: XSuspendContext?) = step("next", context)
    override fun startStepInto(context: XSuspendContext?) = step("stepIn", context)
    override fun startStepOut(context: XSuspendContext?) = step("stepOut", context)

    private fun step(command: String, context: XSuspendContext?) {
        val threadId = threadOf(context) ?: return
        connection.request(command, json("threadId" to threadId)).exceptionally { error ->
            session.reportMessage("${command.replaceFirstChar(Char::uppercase)} failed: ${errorText(error)}", MessageType.WARNING)
            null
        }
    }

    override fun startPausing() {
        connection.request("pause", json("threadId" to (stoppedThreadId ?: 0)))
    }

    /** Run to Cursor: DAP has no request of its own, so a breakpoint of one stop, sent with the others of its file. */
    override fun runToPosition(position: XSourcePosition, context: XSuspendContext?) {
        lineBreakpoints.runTo(position.file.path, position.line).thenRun { resume(context) }
    }

    override fun stopAsync(): Promise<Any> {
        AppExecutorUtil.getAppExecutorService().execute { shutdown(programGone = false) }
        return stopped
    }

    /** The end of the session, once, whoever asks: `terminate`, `disconnect`, then the process is killed if it is still there. */
    private fun shutdown(programGone: Boolean) {
        if (!shutdown.compareAndSet(false, true)) return
        try {
            val connection = dap
            if (!programGone && connection != null && !connection.isClosed) {
                runCatching { connection.request("terminate", null, SHORT_TIMEOUT_MS).get() }
                runCatching { connection.request("disconnect", json("terminateDebuggee" to true), SHORT_TIMEOUT_MS).get() }
            }
        } finally {
            dap?.close()
            runCatching { socket?.close() }
            current?.let { process ->
                if (!process.waitFor(if (programGone) 2_000 else 500, TimeUnit.MILLISECONDS)) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
                if (exitCode == null && !process.isAlive) exitCode = process.exitValue()
            }
            exitCode?.let { print("\nProcess finished with exit code $it\n", ProcessOutputTypes.SYSTEM) }
            handler.finish(exitCode)
            stopped.setResult(Unit)
            binary?.let { runCatching { Files.deleteIfExists(it) }.onFailure { _ -> it.toFile().deleteOnExit() } }
        }
    }

    /** Stop of the IDE comes here through the process handler of the session; the console's input goes to the program. */
    private inner class DebuggeeProcessHandler : ProcessHandler() {
        override fun destroyProcessImpl() {
            AppExecutorUtil.getAppExecutorService().execute { shutdown(programGone = false) }
        }

        override fun detachProcessImpl() = destroyProcessImpl()
        override fun detachIsDefault(): Boolean = false
        override fun getProcessInput(): OutputStream? = current?.outputStream

        fun finish(code: Int?) {
            if (!isProcessTerminated) notifyProcessTerminated(code ?: 0)
        }
    }

    companion object {
        const val REQUEST_TIMEOUT_MS = 30_000L
        private const val SHORT_TIMEOUT_MS = 3_000L
        const val FIRST_FRAMES = 20

        /** The text of the agent as it is, not the class of the exception around it. */
        fun errorText(error: Throwable): String {
            val cause = generateSequence(error) { it.cause }.firstOrNull { it is DapException || it is DapClosedException || it is java.util.concurrent.TimeoutException } ?: error
            return when (cause) {
                is java.util.concurrent.TimeoutException -> "The debug agent has not answered in time"
                else -> cause.message ?: cause.javaClass.simpleName
            }
        }

        fun samePath(a: String, b: String): Boolean = FileUtil.pathsEqual(FileUtil.toSystemIndependentName(a), FileUtil.toSystemIndependentName(b))
    }
}
