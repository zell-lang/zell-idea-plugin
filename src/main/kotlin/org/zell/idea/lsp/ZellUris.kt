package org.zell.idea.lsp

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import java.io.ByteArrayOutputStream

/**
 * LSP URIs as project files.
 *
 * zell-lsp sends percent-encoded paths with a lower-case drive letter (`file:///c%3A/w/src/main.zl`), and
 * [VirtualFileManager.findFileByUrl] resolves the escapes on no platform and the case of the drive on some, so the URI is
 * decoded first and tried as it came second. [java.net.URLDecoder] is not used: it turns `+` into a space, which is a legal
 * character of a path and not a form body.
 */
internal object ZellUris {
    /** The file of an LSP URI, or null when neither the URI as it came nor its decoded form is resolved. */
    fun virtualFile(uri: String): VirtualFile? {
        val manager = VirtualFileManager.getInstance()
        manager.findFileByUrl(uri)?.let { return it }
        return manager.findFileByUrl(decode(uri))
    }

    /**
     * The URI with each `%XX` escape decoded as UTF-8; anything that is not a well-formed escape is kept as it is, so a
     * malformed URI still comes back usable rather than rejected.
     */
    fun decode(uri: String): String {
        if ('%' !in uri) return uri
        val out = StringBuilder(uri.length)
        // Escapes of one character may be spread over several bytes (`%D0%BF` is one Cyrillic letter): they are collected
        // and decoded together, before the next plain character is written.
        val escaped = ByteArrayOutputStream()
        var i = 0
        while (i < uri.length) {
            val c = uri[i]
            val high = if (c == '%' && i + 2 < uri.length) Character.digit(uri[i + 1], 16) else -1
            val low = if (high >= 0) Character.digit(uri[i + 2], 16) else -1
            if (high >= 0 && low >= 0) {
                escaped.write((high shl 4) or low)
                i += 3
                continue
            }
            if (escaped.size() > 0) {
                out.append(String(escaped.toByteArray(), Charsets.UTF_8))
                escaped.reset()
            }
            out.append(c)
            i++
        }
        if (escaped.size() > 0) out.append(String(escaped.toByteArray(), Charsets.UTF_8))
        return out.toString()
    }
}
