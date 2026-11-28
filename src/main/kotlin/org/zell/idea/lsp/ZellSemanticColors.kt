package org.zell.idea.lsp

import com.intellij.openapi.editor.colors.TextAttributesKey
import org.zell.idea.highlighting.ZellColors

/**
 * zell-lsp's semantic token legend (lsp/src/features.rs `SEMANTIC_TOKEN_TYPES`,
 * `SEMANTIC_TOKEN_MODIFIERS`) mapped to [ZellColors]. Keywords, literals,
 * comments and operators stay with the PSI highlighter (null here), so the
 * server only refines identifiers.
 */
internal object ZellSemanticColors {
    /** The non-standard modifiers of the legend (the platform's default list has the rest). */
    val MODIFIERS: List<String> = listOf("async")

    fun key(type: String, modifiers: List<String>): TextAttributesKey? {
        val declaration = "declaration" in modifiers
        val static = "static" in modifiers
        val readonly = "readonly" in modifiers
        return when (type) {
            "namespace" -> ZellColors.NAMESPACE
            "type", "struct", "enum" -> if (declaration) ZellColors.TYPE_NAME else ZellColors.TYPE_REFERENCE
            "interface" -> if (declaration) ZellColors.INTERFACE_NAME else ZellColors.INTERFACE_REFERENCE
            "enumMember" -> ZellColors.ENUM_MEMBER
            "function" -> if (declaration) ZellColors.FUNCTION_DECLARATION else ZellColors.FUNCTION_CALL
            "method" -> when {
                declaration -> ZellColors.METHOD_DECLARATION
                static -> ZellColors.STATIC_METHOD_CALL
                else -> ZellColors.METHOD_CALL
            }
            "property" -> ZellColors.FIELD
            "variable" -> if (readonly) ZellColors.CONSTANT_REFERENCE else ZellColors.LOCAL_VARIABLE
            "parameter" -> ZellColors.PARAMETER
            else -> null
        }
    }
}
