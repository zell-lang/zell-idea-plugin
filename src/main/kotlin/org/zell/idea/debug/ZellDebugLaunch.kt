package org.zell.idea.debug

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.util.execution.ParametersListUtil
import org.zell.idea.run.ZellRunConfiguration
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * How a program is debugged under the in-process agent (upstream docs/DEBUGGER.md, stage 2), as the VS Code
 * extension does it: `zell build` makes a debug binary (the agent is linked into debug builds by default), the
 * binary runs with `ZELL_DEBUG=127.0.0.1:0,wait`, announces its port on stderr and holds `main` until
 * `configurationDone`. Not `zell run`: the compiler would see `ZELL_DEBUG` as well, and `zell test` starts a
 * process per test.
 */
object ZellDebugLaunch {
    /** `zell-debug: listening on HOST:PORT` (runtime/ABI.md, `ZELL_DEBUG`). */
    private val LISTENING = Regex("""zell-debug: listening on ([^\s:]+):(\d+)""")

    const val AGENT_SPEC = "127.0.0.1:0,wait"

    /** The agent has not announced itself in this time: a binary without it (`--release` without `--debug-agent`). */
    const val LISTEN_TIMEOUT_MS = 20_000L

    /** The prefix of a verbatim Windows path, which `zell build` writes into the agent's tables (Rust `fs::canonicalize`). */
    private const val VERBATIM = """\\?\"""

    private val DRIVE_PATH = Regex("""[A-Za-z]:\\.*""")

    /**
     * A source path as the agent knows it. The agent compares paths exactly, then by `/`-separated suffixes; on
     * Windows its table holds the canonical `\\?\C:\...` form, so that is what it gets.
     */
    fun agentPath(path: String): String {
        if (!SystemInfo.isWindows) return path
        val native = FileUtil.toSystemDependentName(path)
        return if (DRIVE_PATH.matches(native)) VERBATIM + native else native
    }

    /** A path of the agent as a path of this machine: without the verbatim prefix. */
    fun localPath(path: String): String = path.removePrefix(VERBATIM)

    fun listeningAddress(line: String): InetSocketAddress? =
        LISTENING.find(line)?.let { InetSocketAddress.createUnresolved(it.groupValues[1], it.groupValues[2].toInt()) }

    /** A fresh path for the binary of one session, removed by the session when it ends. */
    fun tempBinary(): Path =
        Files.createTempFile("zell-debug-", if (SystemInfo.isWindows) ".exe" else "").also { Files.deleteIfExists(it) }

    /** `zell build [compiler options] [target] -o <binary>` in the directory and environment of [configuration]. */
    fun buildCommandLine(configuration: ZellRunConfiguration, zell: Path, binary: Path): GeneralCommandLine {
        val args = mutableListOf(zell.toString(), "build")
        args += ParametersListUtil.parse(configuration.compilerOptions)
        if (configuration.target.isNotBlank()) args += configuration.target
        args += listOf("-o", binary.toString())
        val line = GeneralCommandLine(args).withCharset(Charsets.UTF_8)
        configuration.workDir()?.let { line.withWorkDirectory(it.toFile()) }
        configuration.env.configureCommandLine(line, true)
        return line
    }

    /** The binary with the program arguments, under the agent. */
    fun programCommandLine(configuration: ZellRunConfiguration, binary: Path): GeneralCommandLine {
        val line = GeneralCommandLine(listOf(binary.toString()) + ParametersListUtil.parse(configuration.programArguments))
            .withCharset(Charsets.UTF_8)
        configuration.workDir()?.let { line.withWorkDirectory(it.toFile()) }
        configuration.env.configureCommandLine(line, true)
        line.environment["ZELL_DEBUG"] = AGENT_SPEC
        return line
    }

    /** A connection to the agent at [address]: the plugin's DAP client over the socket. */
    fun connect(address: InetSocketAddress, listener: DapConnection.Listener): Pair<Socket, DapConnection> {
        val socket = Socket()
        socket.connect(InetSocketAddress(address.hostString, address.port), 10_000)
        socket.tcpNoDelay = true
        return socket to DapConnection(socket.getInputStream(), socket.getOutputStream(), listener)
    }

    /**
     * Copies [stderr] of the program to [text] line by line and completes with the address the agent announces;
     * the announcement itself is not passed on. Fails when the stream ends first.
     */
    fun watchStderr(stderr: InputStream, text: (String) -> Unit): CompletableFuture<InetSocketAddress> {
        val address = CompletableFuture<InetSocketAddress>()
        Thread({
            try {
                stderr.bufferedReader(Charsets.UTF_8).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        val found = if (address.isDone) null else listeningAddress(line)
                        if (found != null) address.complete(found) else text(line + "\n")
                    }
                }
            } catch (_: IOException) {
            }
            address.completeExceptionally(IOException("The program exited before the debug agent started"))
        }, "zell debuggee stderr").apply { isDaemon = true }.start()
        return address.orTimeout(LISTEN_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    }
}
