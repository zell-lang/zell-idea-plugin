package org.zell.idea.debug

import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.RunnerSettings
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.runners.AsyncProgramRunner
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.xdebugger.XDebugProcess
import com.intellij.xdebugger.XDebugProcessStarter
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XDebuggerManager
import org.jetbrains.concurrency.AsyncPromise
import org.jetbrains.concurrency.Promise
import org.zell.idea.run.ZellCommand
import org.zell.idea.run.ZellRunConfiguration

/**
 * Debug of a `zell run` configuration under the in-process agent. Tests are not debugged yet: `zell test` starts a
 * process per test, each with an agent of its own.
 */
class ZellDebugRunner : AsyncProgramRunner<RunnerSettings>() {
    override fun getRunnerId(): String = "ZellDebugRunner"

    override fun canRun(executorId: String, profile: RunProfile): Boolean =
        executorId == DefaultDebugExecutor.EXECUTOR_ID && profile is ZellRunConfiguration && profile.command == ZellCommand.RUN

    override fun execute(environment: ExecutionEnvironment, state: RunProfileState): Promise<RunContentDescriptor?> {
        val result = AsyncPromise<RunContentDescriptor?>()
        val configuration = environment.runProfile as ZellRunConfiguration
        ApplicationManager.getApplication().invokeLater({
            try {
                val session = XDebuggerManager.getInstance(environment.project).startSession(environment, object : XDebugProcessStarter() {
                    override fun start(session: XDebugSession): XDebugProcess = ZellDebugProcess(session, configuration)
                })
                result.setResult(session.runContentDescriptor)
            } catch (e: Exception) {
                result.setError(e)
            }
        }, ModalityState.nonModal())
        return result
    }
}
