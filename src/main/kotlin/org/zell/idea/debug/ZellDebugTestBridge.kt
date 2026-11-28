package org.zell.idea.debug

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project
import org.zell.idea.run.ZellCommand
import org.zell.idea.run.ZellPackages
import org.zell.idea.run.ZellRunConfiguration
import org.zell.idea.run.ZellRunConfigurationType
import org.zell.idea.toolchain.ZellToolchain
import java.nio.file.Path

/** Starts one `zell test` process under IntelliJ's Zell DAP client. */
internal object ZellDebugTestBridge {
    fun start(project: Project, uri: String, name: String) {
        val file = org.zell.idea.lsp.ZellLspCommands.pathOf(uri) ?: return
        val zell = ZellToolchain.zellExecutable()
        if (zell == null) {
            notify(project, "The zell compiler was not found (Settings | Languages &amp; Frameworks | Zell).")
            return
        }

        val target = ZellPackages.target(file)
        val configuration = ZellRunConfigurationType.getInstance().factory
            .createTemplateConfiguration(project) as ZellRunConfiguration
        configuration.command = ZellCommand.TEST
        configuration.target = target.toString()
        configuration.testFilter = filterFor(name)
        configuration.workingDirectory = project.basePath ?: target.parent?.toString() ?: file.parent.toString()
        configuration.name = "Debug $name"

        val executor = DefaultDebugExecutor.getDebugExecutorInstance()
        val environment = ExecutionEnvironmentBuilder.create(executor, configuration).build()
        val commandLine = commandLine(zell, target, name, configuration.workDir()).also {
            configuration.env.configureCommandLine(it, true)
        }
        ZellDebugRunner().executeExternal(environment, configuration, commandLine).onError { error ->
            notify(project, "Cannot start debugging `$name`: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    /** Exact CLI contract: the test runner starts one in-process DAP agent and waits for the IDE to attach. */
    internal fun arguments(target: Path, name: String): List<String> = listOf(
        "test", target.toString(),
        "--filter", filterFor(name),
        "--debug", "--port", "0", "--wait",
    )

    internal fun filterFor(name: String): String = "^$name$"

    internal fun commandLine(zell: Path, target: Path, name: String, workDir: Path?): GeneralCommandLine =
        GeneralCommandLine(listOf(zell.toString()) + arguments(target, name))
            .withCharset(Charsets.UTF_8)
            .also { line -> workDir?.let { line.withWorkDirectory(it.toFile()) } }

    private fun notify(project: Project, text: String) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup("Zell")
            .createNotification(text, NotificationType.WARNING)
            .notify(project)
    }
}
