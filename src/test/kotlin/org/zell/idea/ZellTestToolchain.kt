package org.zell.idea

import com.intellij.openapi.util.SystemInfo
import java.io.File

/** The real toolchain of the integration tests (`-Dzell.toolchain`, Gradle: env ZELL_TOOLCHAIN). */
object ZellTestToolchain {
    /** [name] in [dir], with `.exe` on Windows. */
    fun tool(dir: File, name: String): File = File(dir, if (SystemInfo.isWindows) "$name.exe" else name)
}
