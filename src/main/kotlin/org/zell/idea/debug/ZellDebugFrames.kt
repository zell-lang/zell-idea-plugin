package org.zell.idea.debug

import com.google.gson.JsonObject
import com.intellij.icons.AllIcons
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.ui.ColoredTextContainer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.util.LocalTimeCounter
import com.intellij.xdebugger.XDebuggerUtil
import com.intellij.xdebugger.XSourcePosition
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProviderBase
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator
import com.intellij.xdebugger.frame.XCompositeNode
import com.intellij.xdebugger.frame.XExecutionStack
import com.intellij.xdebugger.frame.XStackFrame
import com.intellij.xdebugger.frame.XSuspendContext
import com.intellij.xdebugger.frame.XValueChildrenList
import com.intellij.xdebugger.frame.XValueGroup
import org.zell.idea.lang.ZellFileType

/** All tasks of the program at a stop; the active one is the task the `stopped` event named, with its top frames known. */
class ZellSuspendContext(
    private val process: ZellDebugProcess, threads: List<Pair<Int, String>>, val activeThreadId: Int?, topFrames: List<JsonObject>,
) : XSuspendContext() {
    private val stacks: List<ZellExecutionStack> = threads.map { (id, name) ->
        ZellExecutionStack(process, id, name, if (id == activeThreadId) topFrames else null)
    }
    private val active = stacks.firstOrNull { it.threadId == activeThreadId } ?: stacks.firstOrNull()

    override fun getActiveExecutionStack(): XExecutionStack? = active

    // the stopped task first
    override fun getExecutionStacks(): Array<XExecutionStack> = (listOfNotNull(active) + stacks.filter { it !== active }).toTypedArray()
}

/** One task (a thread of the protocol). Frames come in pages: a deep recursion is not read whole at every stop. */
class ZellExecutionStack(
    private val process: ZellDebugProcess, val threadId: Int, name: String, private val known: List<JsonObject>?,
) : XExecutionStack(name.ifBlank { "Task $threadId" }, AllIcons.Debugger.ThreadSuspended) {
    private val top: XStackFrame? = known?.firstOrNull()?.let { ZellStackFrame(process, it) }

    override fun getTopFrame(): XStackFrame? = top

    override fun computeStackFrames(firstFrameIndex: Int, container: XStackFrameContainer) {
        val ready = known?.drop(firstFrameIndex)?.map { ZellStackFrame(process, it) }.orEmpty()
        val done = known != null && known.size < ZellDebugProcess.FIRST_FRAMES
        if (ready.isNotEmpty() || done) container.addStackFrames(ready, done)
        if (!done) page(firstFrameIndex + ready.size, container)
    }

    private fun page(start: Int, container: XStackFrameContainer) {
        if (start >= MAX_FRAMES) return container.addStackFrames(emptyList(), true)
        process.stackTrace(threadId, start, PAGE).whenComplete { frames, error ->
            if (container.isObsolete) return@whenComplete
            if (error != null) return@whenComplete container.errorOccurred(ZellDebugProcess.errorText(error))
            val last = frames.size < PAGE
            container.addStackFrames(frames.map { ZellStackFrame(process, it) }, last)
            if (!last) page(start + frames.size, container)
        }
    }

    private companion object {
        const val PAGE = 50
        const val MAX_FRAMES = 2000
    }
}

/** A frame of the protocol. The first scope (locals and parameters) is shown open, any others as groups. */
class ZellStackFrame(private val process: ZellDebugProcess, frame: JsonObject) : XStackFrame() {
    val id: Int = frame.int("id") ?: 0
    private val name = frame.string("name").orEmpty()
    private val path = frame.getAsJsonObject("source")?.string("path")?.let(process::localPath)
    private val line = (frame.int("line") ?: 1) - 1

    private val position: XSourcePosition? by lazy {
        val file = path?.let { LocalFileSystem.getInstance().findFileByPath(it) } ?: return@lazy null
        XDebuggerUtil.getInstance().createPosition(file, line.coerceAtLeast(0))
    }

    override fun getSourcePosition(): XSourcePosition? = position

    // the ids of frames are new at every stop: the selection is kept by what the frame is
    override fun getEqualityObject(): Any = "$name|$path"

    override fun getEvaluator(): XDebuggerEvaluator = ZellEvaluator(process, id)

    override fun customizePresentation(component: ColoredTextContainer) {
        component.append(name, if (path == null) SimpleTextAttributes.GRAYED_ATTRIBUTES else SimpleTextAttributes.REGULAR_ATTRIBUTES)
        if (path != null) component.append("  ${path.substringAfterLast('/').substringAfterLast('\\')}:${line + 1}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        component.setIcon(AllIcons.Debugger.Frame)
    }

    override fun computeChildren(node: XCompositeNode) {
        process.connection.request("scopes", json("frameId" to id), ZellDebugProcess.REQUEST_TIMEOUT_MS).whenComplete { answer, error ->
            if (node.isObsolete) return@whenComplete
            if (error != null) return@whenComplete node.setErrorMessage(ZellDebugProcess.errorText(error))
            val scopes = answer.objects("scopes")
            val first = scopes.firstOrNull() ?: return@whenComplete node.addChildren(XValueChildrenList.EMPTY, true)
            val groups = scopes.drop(1).map { scope -> ScopeGroup(process, scope, id) }
            ZellValueChildren(process, first.int("variablesReference") ?: 0, first.int("indexedVariables"), id).load(node, 0, groups)
        }
    }
}

private class ScopeGroup(private val process: ZellDebugProcess, private val scope: JsonObject, private val frameId: Int) :
    XValueGroup(scope.string("name").orEmpty()) {
    override fun isAutoExpand(): Boolean = scope.bool("expensive") != true
    override fun computeChildren(node: XCompositeNode) =
        ZellValueChildren(process, scope.int("variablesReference") ?: 0, scope.int("indexedVariables"), frameId).load(node, 0)
}

/**
 * Evaluate, watches and the hover in the editor: `evaluate` in the frame. The agent's expressions (v1) are paths
 * (`a.b[2].c`, `m["k"]`, `len(x)`), literals and comparisons; it says so itself when an expression is beyond that.
 */
class ZellEvaluator(private val process: ZellDebugProcess, private val frameId: Int) : XDebuggerEvaluator() {
    override fun evaluate(expression: String, callback: XEvaluationCallback, expressionPosition: XSourcePosition?) {
        process.evaluate(expression, frameId, "watch").whenComplete { answer, error ->
            if (error != null) callback.errorOccurred(ZellDebugProcess.errorText(error))
            else callback.evaluated(ZellValue(process, expression, answer.string("result").orEmpty(), answer.string("type"),
                answer.int("variablesReference") ?: 0, answer.int("indexedVariables"), expression, 0, frameId))
        }
    }
}

/** The editors of Evaluate, of a watch and of a breakpoint condition: Zell fragments. */
class ZellDebuggerEditorsProvider : XDebuggerEditorsProviderBase() {
    override fun getFileType(): FileType = ZellFileType

    override fun createExpressionCodeFragment(project: Project, text: String, context: PsiElement?, isPhysical: Boolean): PsiFile =
        PsiFileFactory.getInstance(project).createFileFromText("expression.zl", ZellFileType, text, LocalTimeCounter.currentTime(), isPhysical)
}
