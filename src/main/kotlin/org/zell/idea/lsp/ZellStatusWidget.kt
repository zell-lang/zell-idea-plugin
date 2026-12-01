package org.zell.idea.lsp

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.service
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.impl.status.widget.StatusBarWidgetsManager
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import org.zell.idea.lang.ZellIcons
import org.zell.idea.toolchain.ZellToolchainConfigurable
import java.time.Duration
import java.util.Locale
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.Timer

/**
 * `zell-lsp` in the status bar for as long as its process lives, with its memory and CPU next to the icon, the way the Go and .NET
 * sibling plugins show theirs. The platform's own row of the "Language Services" widget stays: it names the server and offers the
 * restart; this one adds what the process costs.
 */
class ZellStatusWidgetFactory : StatusBarWidgetFactory {
    override fun getId(): String = ID
    override fun getDisplayName(): String = "Zell Language Server"

    override fun isAvailable(project: Project): Boolean = ZellServerState.getInstance(project).isRunning

    override fun createWidget(project: Project): StatusBarWidget = ZellStatusWidget(project)

    override fun canBeEnabledOn(statusBar: StatusBar): Boolean = true

    companion object {
        const val ID = "Zell.Server.Status"

        /** The server has started or stopped: the widget comes or goes. */
        fun refresh(project: Project) {
            ApplicationManager.getApplication().invokeLater({
                if (project.isDisposed) return@invokeLater
                project.service<StatusBarWidgetsManager>().updateWidget(ZellStatusWidgetFactory::class.java)
                WindowManager.getInstance().getStatusBar(project)?.updateWidget(ID)
            }, ModalityState.any())
        }

        /** New numbers: the text of the widget changes. */
        fun repaint(project: Project) {
            ApplicationManager.getApplication().invokeLater({
                if (!project.isDisposed) WindowManager.getInstance().getStatusBar(project)?.updateWidget(ID)
            }, ModalityState.any())
        }
    }
}

class ZellStatusWidget(private val project: Project) : StatusBarWidget, StatusBarWidget.MultipleTextValuesPresentation {
    private val state get() = ZellServerState.getInstance(project)

    override fun ID(): String = ZellStatusWidgetFactory.ID
    override fun getPresentation(): StatusBarWidget.WidgetPresentation = this
    override fun install(statusBar: StatusBar) = Unit
    override fun dispose() = Unit

    override fun getIcon(): Icon = ZellIcons.FILE
    override fun getSelectedValue(): String = ZellStatusText.widget(state.sample)
    override fun getTooltipText(): String = ZellStatusText.tooltip(state.sample, state.isRunning)
    override fun getPopup(): JBPopup = ZellStatusPopup(project).create()
}

/** What a click on the widget shows: the numbers (updated while the popup is open) and what can be done with the server. */
class ZellStatusPopup(private val project: Project) {
    private val state get() = ZellServerState.getInstance(project)
    private val cpu = JBLabel(ZellStatusText.MEASURING)
    private val memory = JBLabel(ZellStatusText.MEASURING)
    private val process = JBLabel()

    fun create(): JBPopup {
        var popup: JBPopup? = null
        fun action(id: String) {
            popup?.cancel()
            val action = ActionManager.getInstance().getAction(id) ?: return
            ActionUtil.invokeAction(action, SimpleDataContext.getProjectContext(project), ActionPlaces.STATUS_BAR_PLACE, null, null)
        }
        val content: JComponent = panel {
            row { label("zell-lsp").bold() }
            row("CPU:") { cell(cpu) }
            row("Memory:") { cell(memory) }
            row("Process:") { cell(process) }
            separator()
            row {
                link("Restart") { action(ZellLspRestartAction.ID) }
                link("Settings...") {
                    popup?.cancel()
                    ShowSettingsUtil.getInstance().showSettingsDialog(project, ZellToolchainConfigurable::class.java)
                }
            }
        }.apply { border = JBUI.Borders.empty(10, 14) }

        val created = JBPopupFactory.getInstance().createComponentPopupBuilder(content, null)
            .setRequestFocus(true).setCancelOnClickOutside(true).setCancelOnWindowDeactivation(true).createPopup()
        popup = created
        refresh()
        val timer = Timer(REFRESH_MS) { refresh() }.apply { start() }
        Disposer.register(created) { timer.stop() }
        return created
    }

    /** The numbers are the ones the state has measured for the status bar: the popup reads, it does not measure. */
    private fun refresh() {
        val sample = state.sample
        cpu.text = sample?.let { ZellStatusText.cpu(it.cpuPercent) } ?: if (state.isRunning) ZellStatusText.MEASURING else ZellStatusText.STOPPED
        memory.text = sample?.let { ZellStatusText.memoryWithCommitted(it.memoryBytes, it.committedBytes) }
            ?: if (state.isRunning) ZellStatusText.MEASURING else ZellStatusText.STOPPED
        process.text = sample?.let { ZellStatusText.process(it.pid, it.processes, it.uptime) }
            ?: if (state.isRunning) ZellStatusText.MEASURING else ZellStatusText.STOPPED
    }

    private companion object {
        const val REFRESH_MS = 1_000
    }
}

/** The words of the widget and of its popup; pure, for the tests. */
object ZellStatusText {
    const val MEASURING = "measuring..."
    const val STOPPED = "not running"

    /** Next to the icon in the status bar: `143 MB · 2%`; whole percents, so that the width does not change every few seconds. */
    fun widget(sample: ZellUsage.Sample?): String {
        if (sample == null) return "zell-lsp"
        val percent = sample.cpuPercent ?: return memory(sample.memoryBytes)
        return memory(sample.memoryBytes) + " · " + String.format(Locale.ROOT, "%.0f%%", percent)
    }

    fun tooltip(sample: ZellUsage.Sample?, running: Boolean): String = when {
        sample != null -> listOfNotNull(
            "zell-lsp",
            "memory " + memory(sample.memoryBytes),
            sample.cpuPercent?.let { "CPU " + cpu(it) },
            sample.uptime?.let { "running " + uptime(it) },
        ).joinToString(", ")
        running -> "zell-lsp, " + MEASURING
        else -> "zell-lsp " + STOPPED
    }

    /** A share of the whole machine, as the task manager of the system shows it. */
    fun cpu(percent: Double?): String = if (percent == null) MEASURING else String.format(Locale.ROOT, "%.1f %%", percent)

    fun memory(bytes: Long): String {
        val megabytes = bytes / (1024.0 * 1024.0)
        return if (megabytes < 1024) {
            String.format(Locale.ROOT, "%.0f MB", megabytes)
        } else {
            String.format(Locale.ROOT, "%.2f GB", megabytes / 1024)
        }
    }

    /** What is committed is told when the system tells it apart from the working set. */
    fun memoryWithCommitted(bytes: Long, committed: Long): String =
        memory(bytes) + if (committed > 0 && committed != bytes) " (committed ${memory(committed)})" else ""

    fun uptime(uptime: Duration): String {
        val seconds = uptime.seconds.coerceAtLeast(0)
        return when {
            seconds < 60 -> "$seconds s"
            seconds < 3600 -> "${seconds / 60} min"
            else -> "${seconds / 3600} h ${seconds % 3600 / 60} min"
        }
    }

    fun process(pid: Long, processes: Int, uptime: Duration?): String = listOfNotNull(
        "PID $pid",
        if (processes > 1) "$processes processes" else null,
        uptime?.let { "running " + uptime(it) },
    ).joinToString(", ")
}
