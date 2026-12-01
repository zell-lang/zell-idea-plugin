package org.zell.idea.lsp

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessAdapter
import com.intellij.execution.process.ProcessEvent
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project
import com.intellij.openapi.application.ApplicationManager
import com.google.gson.JsonObject
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspServer
import com.intellij.platform.lsp.api.LspServerSupportProvider
import com.intellij.platform.lsp.api.ProjectWideLspServerDescriptor
import com.intellij.platform.lsp.api.customization.LspCommandsSupport
import com.intellij.platform.lsp.api.customization.LspFormattingSupport
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspSemanticTokensSupport
import com.intellij.platform.lsp.api.customization.LspDiagnosticsSupport
import com.intellij.codeInspection.ProblemHighlightType
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.psi.PsiFile
import com.intellij.platform.lsp.api.lsWidget.LspServerWidgetItem
import org.eclipse.lsp4j.Command
import org.zell.idea.lang.ZellFileType
import org.zell.idea.lang.ZellIcons
import org.zell.idea.toolchain.ZellToolchainActions
import org.zell.idea.toolchain.ZellToolchainConfigurable
import org.zell.idea.toolchain.ZellToolchain
import java.util.concurrent.atomic.AtomicBoolean

/*
 * Hosting of zell-lsp through the platform LSP API (com.intellij.platform.lsp),
 * the way the Go plugin hosts gopls. Loaded only in IDEs with
 * com.intellij.modules.ultimate (META-INF/zell-lsp.xml).
 *
 * Compiled against IU-242.20224.300 (the configured platformVersion). The
 * plugin metadata declares build 261.* as its supported runtime range. LSP
 * capabilities are negotiated with the host IDE; this provider only overrides
 * Zell-specific command, formatting and initialization behavior.
 */

/** Starts one zell-lsp per project when a `.zl` file is opened. */
class ZellLspServerSupportProvider : LspServerSupportProvider {
    override fun fileOpened(project: Project, file: VirtualFile, serverStarter: LspServerSupportProvider.LspServerStarter) {
        // Fixture tests exercise PSI independently of any toolchain installed on the host.
        // LSP integration tests start their server explicitly.
        if (ApplicationManager.getApplication().isUnitTestMode) return
        if (!isZellFile(file)) return
        if (ZellToolchain.lspCommandLine() == null) {
            notifyMissingToolchain(project)
            return
        }
        serverStarter.ensureServerStarted(ZellLspServerDescriptor(project))
    }

    /**
     * The item of the platform's "Language Services" status bar widget: server
     * state (running / error), restart and stop actions, and a link to the Zell
     * settings page, under the Zell icon.
     */
    override fun createLspServerWidgetItem(lspServer: LspServer, currentFile: VirtualFile?): LspServerWidgetItem =
        LspServerWidgetItem(lspServer, currentFile, ZellIcons.FILE, ZellToolchainConfigurable::class.java)

    private fun notifyMissingToolchain(project: Project) {
        if (!warned.compareAndSet(false, true)) return
        val notification = NotificationGroupManager.getInstance()
            .getNotificationGroup("Zell")
            .createNotification(
                "Zell language server not found",
                "Install the toolchain or set the paths in Settings | Languages &amp; Frameworks | Zell. " +
                    "Highlighting and structure work without it.",
                NotificationType.WARNING,
            )
            .setIcon(ZellIcons.FILE)
        ZellToolchainActions.addTo(notification)
            .notify(project)
    }

    private companion object {
        val warned = AtomicBoolean(false)
    }
}

internal fun isZellFile(file: VirtualFile): Boolean = file.fileType == ZellFileType

/**
 * zell-lsp over stdio. Its capabilities (lsp/src/lib.rs `capabilities()`):
 * hover, completion (`.`), signature help, inlay hints, code actions,
 * formatting (document and range), workspace/document symbols, document
 * highlight, definition, references, rename with prepare, folding ranges,
 * semantic tokens, code lens (commands in [ZellLspCommands]). The platform enables the features it supports by default;
 * the overrides below only state the choices.
 */
class ZellLspServerDescriptor(project: Project) : ProjectWideLspServerDescriptor(project, "Zell") {
    override val lspCustomization: LspCustomization = object : LspCustomization() {
        override val diagnosticsCustomizer = ZellDiagnosticsSupport()

        /**
         * Client-side commands of zell-lsp's code lenses (`zell.runTest`, `zell.debugTest`,
         * `zell.run`, `zell.showReferences`); see [ZellLspCommands]. On 261 the platform reads
         * them only from here: the deprecated `lspCommandsSupport` property is ignored once
         * `lspCustomization` is overridden.
         */
        override val commandsCustomizer = object : LspCommandsSupport() {
            override fun executeCommand(server: LspServer, contextFile: VirtualFile, command: Command) {
                if (!ZellLspCommands.execute(project, command.command, command.arguments.orEmpty())) {
                    super.executeCommand(server, contextFile, command)
                }
            }
        }

        /** `zell fmt` through textDocument/formatting is the only Zell formatter. */
        override val formattingCustomizer = object : LspFormattingSupport() {
            override fun shouldFormatThisFileExclusivelyByServer(
                file: VirtualFile,
                ideCanFormatThisFileItself: Boolean,
                serverExplicitlyWantsToFormatThisFile: Boolean,
            ): Boolean = isZellFile(file)
        }

        override val semanticTokensCustomizer = object : LspSemanticTokensSupport() {
            override fun shouldAskServerForSemanticTokens(psiFile: PsiFile): Boolean =
                psiFile.fileType == ZellFileType

            override val tokenModifiers: List<String> get() = super.tokenModifiers + ZellSemanticColors.MODIFIERS

            override fun getTextAttributesKey(tokenType: String, modifiers: List<String>): TextAttributesKey? =
                ZellSemanticColors.key(tokenType, modifiers)
        }
    }

    override fun isSupportedFile(file: VirtualFile): Boolean = isZellFile(file)

    override fun createCommandLine(): GeneralCommandLine =
        (ZellToolchain.lspCommandLine() ?: error("zell-lsp not found"))
            // The project root, when it exists on disk (not for default or light test projects).
            .withWorkDirectory(project.basePath?.takeIf { java.io.File(it).isDirectory })

    /**
     * The only public place a plugin is handed the server's process: the platform starts the
     * connector through this method. The handle goes to [ZellServerState], which measures its
     * memory and CPU for the status bar widget ([ZellStatusWidgetFactory]).
     */
    override fun startServerProcess(): OSProcessHandler {
        val handler = super.startServerProcess()
        val state = ZellServerState.getInstance(project)
        val handle = runCatching { handler.process.toHandle() }.getOrNull()
        if (handle != null) {
            state.started(handle)
            handler.addProcessListener(object : ProcessAdapter() {
                override fun processTerminated(event: ProcessEvent) = state.stopped(handle)
            })
        }
        return handler
    }

    /** `zell` is the language id zell-lsp expects (editors/vscode uses it too). */
    override fun getLanguageId(file: VirtualFile): String = "zell"

    /**
     * `initializationOptions` (upstream docs/TOOLING.md, lsp/src/lib.rs `diag_mode`):
     * push diagnostics, as recommended for IntelliJ (the platform client is
     * push-based; `auto` would pick pull if the client announced
     * `textDocument.diagnostic`, and the server never sends both), and the
     * inlay hint kinds editors/vscode sends as `zell.inlayHints.*`
     * (serialized by lsp4j's Gson).
     */
    override fun createInitializationOptions(): Any = JsonObject().apply {
        add("diagnostics", JsonObject().apply { addProperty("mode", "push") })
        add("inlayHints", JsonObject().apply {
            add("types", JsonObject().apply { addProperty("enabled", true) })
            add("parameterNames", JsonObject().apply { addProperty("enabled", true) })
        })
    }

    // `open val`s of LspServerDescriptor in 242 (2025.1 moves them to
    // `lspCustomization` and deprecates these). Defaults are all on.
    override val lspGoToDefinitionSupport: Boolean = true

    override val lspHoverSupport: Boolean = true

}

/** An unused-code tag must not replace the underline of a compiler error with grey text. */
internal class ZellDiagnosticsSupport : LspDiagnosticsSupport() {
    override fun getSpecialHighlightType(diagnostic: Diagnostic): ProblemHighlightType? =
        if (diagnostic.severity == DiagnosticSeverity.Error) null else super.getSpecialHighlightType(diagnostic)
}
