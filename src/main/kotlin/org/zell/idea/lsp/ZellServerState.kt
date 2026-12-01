package org.zell.idea.lsp

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.AppExecutorUtil
import org.zell.idea.monitor.ProcessSampler
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The `zell-lsp` process of a project and what it costs: CPU and memory are measured every few seconds for as long as the
 * process lives, off the UI thread, so that the status bar shows them without a click.
 *
 * The process handle comes from [ZellLspServerDescriptor.startServerProcess]: the platform starts the server through the
 * descriptor, which is the only public place the process is handed to a plugin.
 */
@Service(Service.Level.PROJECT)
class ZellServerState(private val project: Project) : Disposable {
    @Volatile
    var process: ProcessHandle? = null
        private set

    @Volatile
    var sample: ZellUsage.Sample? = null
        private set

    private val usage = ZellUsage()
    private var measuring: ScheduledFuture<*>? = null

    val isRunning: Boolean get() = process?.isAlive == true

    @Synchronized
    fun started(handle: ProcessHandle) {
        process = handle
        sample = null
        measuring?.cancel(false)
        measuring = AppExecutorUtil.getAppScheduledExecutorService()
            .scheduleWithFixedDelay({ measure() }, 0, PERIOD_MS, TimeUnit.MILLISECONDS)
        ZellStatusWidgetFactory.refresh(project)
    }

    /** On a restart the new server may be there before the old one is gone: only the end of the current process counts. */
    @Synchronized
    fun stopped(handle: ProcessHandle) {
        if (process != handle) return
        measuring?.cancel(false)
        measuring = null
        process = null
        sample = null
        ZellStatusWidgetFactory.refresh(project)
    }

    private fun measure() {
        // an exception would end the schedule
        sample = runCatching { usage.sample(process) }.getOrNull()
        ZellStatusWidgetFactory.repaint(project)
    }

    override fun dispose() {
        measuring?.cancel(false)
    }

    companion object {
        const val PERIOD_MS = 3_000L

        fun getInstance(project: Project): ZellServerState = project.service()
    }
}

/** The CPU and the memory of the server and of what it has started: the tree of its process. */
class ZellUsage {
    class Sample(
        val pid: Long,
        val processes: Int,
        val memoryBytes: Long,
        val committedBytes: Long,
        /** Null for the first sample: a share needs two. */
        val cpuPercent: Double?,
        val uptime: Duration?,
    )

    private var previousCpu: Duration? = null
    private var previousAt = 0L
    private var previousPid = -1L

    @Synchronized
    fun sample(root: ProcessHandle?): Sample? {
        if (root == null || !root.isAlive) return null
        val tree = ProcessSampler.tree(root.pid())
        if (tree.isEmpty()) return null
        val now = System.nanoTime()
        val usage = ProcessSampler.sample(tree)
        val before = previousCpu.takeIf { previousPid == root.pid() }
        val percent = before?.let { ProcessSampler.cpuPercent(it, usage.cpuTime, now - previousAt) }
        previousCpu = usage.cpuTime
        previousAt = now
        previousPid = root.pid()
        val started = root.info().startInstant().orElse(null)
        return Sample(
            root.pid(), usage.processes, usage.workingSetBytes, usage.privateBytes, percent,
            started?.let { Duration.between(it, Instant.now()) },
        )
    }
}
