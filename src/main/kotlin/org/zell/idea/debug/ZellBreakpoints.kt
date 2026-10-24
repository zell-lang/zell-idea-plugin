package org.zell.idea.debug

import com.google.gson.JsonObject
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.xdebugger.breakpoints.XBreakpointHandler
import com.intellij.xdebugger.breakpoints.XBreakpointProperties
import com.intellij.xdebugger.breakpoints.XLineBreakpoint
import com.intellij.xdebugger.breakpoints.XLineBreakpointType
import com.intellij.xdebugger.breakpoints.ui.XBreakpointCustomPropertiesPanel
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider
import org.zell.idea.lang.ZellFileType
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import javax.swing.JComponent

/** What the agent can do with a line breakpoint beyond a condition: stop from the N-th hit on, log instead of stopping. */
class ZellLineBreakpointProperties : XBreakpointProperties<ZellLineBreakpointProperties.State>() {
    class State {
        @JvmField var hitCondition: String = ""
        @JvmField var logMessage: String = ""
    }

    private var state = State()

    var hitCondition: String
        get() = state.hitCondition
        set(value) { state.hitCondition = value }

    var logMessage: String
        get() = state.logMessage
        set(value) { state.logMessage = value }

    override fun getState(): State = state
    override fun loadState(state: State) { this.state = state }
}

typealias ZellLineBreakpoint = XLineBreakpoint<ZellLineBreakpointProperties>

/** Line breakpoints in `.zl` files. The id is stored with the user's breakpoints: it must not change. */
class ZellLineBreakpointType : XLineBreakpointType<ZellLineBreakpointProperties>("zell-line", "Zell Line Breakpoints") {
    override fun createBreakpointProperties(file: VirtualFile, line: Int) = ZellLineBreakpointProperties()

    /** For a breakpoint read from the workspace file: without it the saved hit count and log message are dropped on load. */
    override fun createProperties() = ZellLineBreakpointProperties()

    /** With an editor for expressions the platform shows "Condition"; the condition goes to the agent with the breakpoint. */
    override fun getEditorsProvider(breakpoint: ZellLineBreakpoint, project: Project): XDebuggerEditorsProvider = ZellDebuggerEditorsProvider()

    /** Any line of a Zell file: the agent binds a breakpoint to the first line with code at or after it. */
    override fun canPutAt(file: VirtualFile, line: Int, project: Project): Boolean = file.fileType == ZellFileType

    override fun createCustomPropertiesPanel(project: Project): XBreakpointCustomPropertiesPanel<ZellLineBreakpoint> = PropertiesPanel()

    private class PropertiesPanel : XBreakpointCustomPropertiesPanel<ZellLineBreakpoint>() {
        private val hitCondition = JBTextField().apply { emptyText.text = "Every hit" }
        private val logMessage = JBTextField().apply { emptyText.text = "Stop, do not log" }

        override fun getComponent(): JComponent = panel {
            row("Hit count:") {
                cell(hitCondition).align(AlignX.FILL).comment("Stop from the N-th hit on: <code>3</code>")
                    .validationOnInput { if (ZellLineBreakpointHandler.hitCount(it.text) != null || it.text.isBlank()) null else error("A positive number") }
            }
            row("Log message:") {
                cell(logMessage).align(AlignX.FILL).comment("Printed to the console instead of stopping; <code>{expression}</code> is replaced by its value")
            }
        }

        override fun loadFrom(breakpoint: ZellLineBreakpoint) {
            hitCondition.text = breakpoint.properties?.hitCondition.orEmpty()
            logMessage.text = breakpoint.properties?.logMessage.orEmpty()
        }

        override fun saveTo(breakpoint: ZellLineBreakpoint) {
            val properties = breakpoint.properties ?: return
            properties.hitCondition = ZellLineBreakpointHandler.hitCount(hitCondition.text)?.toString().orEmpty()
            properties.logMessage = logMessage.text.trim()
        }
    }
}

/**
 * The line breakpoints of a session: `setBreakpoints` is per file and replaces the whole list of the file, so every
 * change sends the file again. The agent answers in the order it was sent: that is how its ids are matched.
 */
class ZellLineBreakpointHandler(private val process: ZellDebugProcess) : XBreakpointHandler<ZellLineBreakpoint>(ZellLineBreakpointType::class.java) {
    private val byFile = ConcurrentHashMap<String, MutableSet<ZellLineBreakpoint>>()
    private val byId = ConcurrentHashMap<Int, ZellLineBreakpoint>()
    /** Run to Cursor: file -> the 0-based line of a breakpoint of one stop. */
    private val temporary = ConcurrentHashMap<String, Int>()

    override fun registerBreakpoint(breakpoint: ZellLineBreakpoint) {
        val path = pathOf(breakpoint.fileUrl)
        byFile.computeIfAbsent(path) { ConcurrentHashMap.newKeySet() }.add(breakpoint)
        if (process.configured) send(path)
    }

    override fun unregisterBreakpoint(breakpoint: ZellLineBreakpoint, temporary: Boolean) {
        val path = pathOf(breakpoint.fileUrl)
        byFile[path]?.remove(breakpoint)
        if (process.configured) send(path)
    }

    fun sendAll(): CompletableFuture<*> = CompletableFuture.allOf(*(byFile.keys + temporary.keys).distinct().map(::send).toTypedArray())

    fun find(id: Int): ZellLineBreakpoint? = byId[id]

    /** The breakpoint at the position of [frame], for a stop the agent reports without `hitBreakpointIds`. */
    fun at(frame: JsonObject): ZellLineBreakpoint? {
        val path = frame.getAsJsonObject("source")?.string("path")?.let(process::localPath) ?: return null
        val line = (frame.int("line") ?: return null) - 1
        return byFile.entries.firstOrNull { ZellDebugProcess.samePath(it.key, path) }?.value?.firstOrNull { it.line == line && it.isEnabled }
    }

    fun runTo(path: String, line: Int): CompletableFuture<*> {
        val key = FileUtil.toSystemIndependentName(path)
        temporary[key] = line
        return send(key)
    }

    fun clearTemporary() {
        val paths = temporary.keys.toList()
        temporary.clear()
        paths.forEach(::send)
    }

    private fun send(path: String): CompletableFuture<*> {
        val breakpoints = byFile[path].orEmpty().filter { it.isEnabled }.sortedBy { it.line }
        val extra = temporary[path]?.takeIf { line -> breakpoints.none { it.line == line } }
        val list = breakpoints.map { breakpointJson(it.line, it.conditionExpression?.expression, it.properties?.hitCondition, it.properties?.logMessage) } +
            listOfNotNull(extra?.let { breakpointJson(it, null, null, null) })
        val source = json("path" to ZellDebugLaunch.agentPath(path), "name" to path.substringAfterLast('/'))
        return process.connection.request("setBreakpoints", json("source" to source, "breakpoints" to list), ZellDebugProcess.REQUEST_TIMEOUT_MS)
            .thenAccept { answer ->
                answer.objects("breakpoints").zip(breakpoints).forEach { (dap, ide) ->
                    dap.int("id")?.let { byId[it] = ide }
                    if (dap.bool("verified") == true) process.session.setBreakpointVerified(ide)
                    else process.session.setBreakpointInvalid(ide, dap.string("message") ?: "The debug agent has not bound the breakpoint")
                }
            }
            .exceptionally { error -> breakpoints.forEach { process.session.setBreakpointInvalid(it, ZellDebugProcess.errorText(error)) }; null }
    }

    companion object {
        /** The key of a file in this handler: a system-independent path. */
        fun pathOf(fileUrl: String): String = FileUtil.toSystemIndependentName(VfsUtilCore.urlToPath(fileUrl))

        /** The agent stops from the N-th hit on (`N` or `>= N`); anything else is not a hit count. */
        fun hitCount(text: String?): Int? = text?.trim()?.removePrefix(">=")?.trim()?.toIntOrNull()?.takeIf { it > 0 }

        /** One breakpoint of `setBreakpoints`: the line of the protocol is 1-based; the empty parts are left out. */
        fun breakpointJson(line: Int, condition: String?, hitCondition: String?, logMessage: String?): Map<String, Any> = buildMap {
            put("line", line + 1)
            condition?.trim()?.takeIf { it.isNotEmpty() }?.let { put("condition", it) }
            hitCount(hitCondition)?.let { put("hitCondition", it.toString()) }
            logMessage?.trim()?.takeIf { it.isNotEmpty() }?.let { put("logMessage", it) }
        }
    }
}
