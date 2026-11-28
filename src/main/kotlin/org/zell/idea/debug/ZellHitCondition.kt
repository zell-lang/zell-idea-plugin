package org.zell.idea.debug

/** Zell's DAP hitCondition syntax. A bare N means exactly N, as in the upstream agent. */
object ZellHitCondition {
    private val pattern = Regex("^(==|>=|<=|>|<|%|=)?\\s*(\\d+)$")

    /** Returns the normalized DAP text, or null for blank/invalid conditions. */
    fun normalize(text: String?): String? {
        val input = text?.trim().orEmpty()
        if (input.isEmpty()) return null
        val match = pattern.matchEntire(input) ?: return null
        val operator = match.groupValues[1].let { if (it == "=") "==" else it }
        val count = match.groupValues[2].toLongOrNull() ?: return null
        if (operator == "%" && count == 0L) return null
        return if (operator.isEmpty()) count.toString() else "$operator $count"
    }
}
