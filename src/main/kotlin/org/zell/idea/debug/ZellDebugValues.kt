package org.zell.idea.debug

import com.google.gson.JsonObject
import com.intellij.icons.AllIcons
import com.intellij.xdebugger.XDebuggerUtil
import com.intellij.xdebugger.XExpression
import com.intellij.xdebugger.evaluation.EvaluationMode
import com.intellij.xdebugger.frame.XCompositeNode
import com.intellij.xdebugger.frame.XNamedValue
import com.intellij.xdebugger.frame.XValueModifier
import com.intellij.xdebugger.frame.XValueModifier.XModificationCallback
import com.intellij.xdebugger.frame.XValueChildrenList
import com.intellij.xdebugger.frame.XValueGroup
import com.intellij.xdebugger.frame.XValueNode
import com.intellij.xdebugger.frame.XValuePlace
import com.intellij.xdebugger.frame.presentation.XRegularValuePresentation
import org.jetbrains.concurrency.Promise
import org.jetbrains.concurrency.resolvedPromise
import org.zell.idea.lang.ZellLanguage
import javax.swing.Icon

/**
 * A variable, a field, an element or the result of an expression, formatted by the agent (`len 3, cap 4: [1 2 3]`,
 * `Color.Green`, `error: ...`). Children come from `variables` of its reference, in pages. Scalar values can be
 * edited through the agent's DAP `setVariable` request.
 */
class ZellValue(
    private val process: ZellDebugProcess,
    name: String,
    private val value: String,
    private val type: String?,
    private val reference: Int,
    private val indexed: Int?,
    private val evaluateName: String?,
    private val parentReference: Int,
    private val frameId: Int,
) : XNamedValue(name) {
    override fun computePresentation(node: XValueNode, place: XValuePlace) {
        node.setPresentation(icon(), XRegularValuePresentation(value, type?.takeIf { it.isNotBlank() }), reference > 0)
    }

    private fun icon(): Icon = when {
        name.startsWith("[") -> AllIcons.Debugger.Value
        type?.startsWith("func") == true -> AllIcons.Nodes.Function
        else -> AllIcons.Nodes.Variable
    }

    override fun computeChildren(node: XCompositeNode) = ZellValueChildren(process, reference, indexed, frameId).load(node, 0)

    override fun getModifier(): XValueModifier? {
        if (parentReference <= 0 || !isEditableScalar(type)) return null
        return object : XValueModifier() {
            override fun getInitialValueEditorText(): String = value

            override fun setValue(expression: String, callback: XModificationCallback) {
                process.setVariable(parentReference, name, expression).whenComplete { _, error ->
                    if (error != null) callback.errorOccurred(ZellDebugProcess.errorText(error))
                    else callback.valueModified()
                }
            }
        }
    }

    /** Add to Watches takes the agent's path of the value, not the name of the row (`[0]`, `_1`). */
    override fun calculateEvaluationExpression(): Promise<XExpression> =
        resolvedPromise(
            XDebuggerUtil.getInstance().createExpression(
                evaluateName?.takeIf { it.isNotBlank() } ?: name, ZellLanguage, null, EvaluationMode.EXPRESSION,
            ),
        )

    companion object {
        fun of(process: ZellDebugProcess, variable: JsonObject, parentReference: Int, frameId: Int) = ZellValue(
            process, variable.string("name").orEmpty(), variable.string("value").orEmpty(), variable.string("type"),
            variable.int("variablesReference") ?: 0, variable.int("indexedVariables"), variable.string("evaluateName"),
            parentReference, frameId,
        )

        private fun isEditableScalar(type: String?): Boolean {
            if (type == null) return false
            return type in setOf("bool", "byte", "char", "string", "float", "float32", "float64") ||
                Regex("u?int(8|16|32|64)?").matches(type)
        }
    }
}

/** The children of a reference, a page at a time with `start` / `count`; "Show more" asks for the next page. */
class ZellValueChildren(private val process: ZellDebugProcess, private val reference: Int, private val indexed: Int?, private val frameId: Int) {
    /** [groups] (the other scopes of a frame) go below the variables of the first page. */
    fun load(node: XCompositeNode, start: Int, groups: List<XValueGroup> = emptyList()) {
        if (reference <= 0) return node.addChildren(XValueChildrenList().also { list -> groups.forEach(list::addBottomGroup) }, true)
        process.connection.request("variables", json("variablesReference" to reference, "start" to start, "count" to PAGE), ZellDebugProcess.REQUEST_TIMEOUT_MS)
            .whenComplete { answer, error ->
                if (node.isObsolete) return@whenComplete
                if (error != null) return@whenComplete node.setErrorMessage(ZellDebugProcess.errorText(error))
                val variables = answer.objects("variables")
                val children = XValueChildrenList(variables.size)
                variables.forEach { children.add(ZellValue.of(process, it, reference, frameId)) }
                groups.forEach(children::addBottomGroup)
                val more = variables.size >= PAGE
                node.addChildren(children, !more)
                if (more) {
                    val shown = start + variables.size
                    node.tooManyChildren(indexed?.let { (it - shown).coerceAtLeast(1) } ?: PAGE) { load(node, shown) }
                }
            }
    }

    companion object {
        const val PAGE = 100
    }
}
