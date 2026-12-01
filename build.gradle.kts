import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.GenerateLexerTask
import org.jetbrains.intellij.platform.gradle.tasks.GenerateParserTask
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.3.21"
    id("org.jetbrains.intellij.platform") version "2.19.0"
    // Grammar-Kit and JFlex tasks (generateLexer, generateParser) of the IntelliJ Platform Gradle Plugin.
    id("org.jetbrains.intellij.platform.grammarkit") version "2.19.0"
}

group = providers.gradleProperty("pluginGroup").get()

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

// Plugin version: `YYYY.M.N`. CI passes `-PpluginVersion=$(date -u +%Y.%-m).<run_number>`
// (or sets PLUGIN_VERSION) so every build has its own version; a local build
// uses `pluginVersion` from gradle.properties (a `-local` version).
val pluginVersion: Provider<String> = providers.environmentVariable("PLUGIN_VERSION")
    .orElse(providers.gradleProperty("pluginVersion"))
version = pluginVersion.get()

/**
 * The "Unreleased" section of CHANGELOG.md as HTML for `<change-notes>`:
 * `### Heading` becomes `<h3>`, `- item` becomes `<li>`, `code` spans become `<code>`.
 */
fun unreleasedChangeNotes(changelog: File): String {
    if (!changelog.isFile) return ""
    val section = changelog.readLines()
        .dropWhile { !it.trim().equals("## Unreleased", ignoreCase = true) }
        .drop(1)
        .takeWhile { !it.startsWith("## ") }
    fun inline(text: String) = text
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace(Regex("`([^`]+)`"), "<code>$1</code>")
    val html = StringBuilder()
    var inList = false
    for (line in section.map { it.trim() }.filter { it.isNotEmpty() }) {
        val item = line.startsWith("- ") || line.startsWith("* ")
        if (item && !inList) html.append("<ul>")
        if (!item && inList) html.append("</ul>")
        inList = item
        when {
            item -> html.append("<li>").append(inline(line.substring(2))).append("</li>")
            line.startsWith("#") -> html.append("<h3>").append(inline(line.trimStart('#').trim())).append("</h3>")
            else -> html.append("<p>").append(inline(line)).append("</p>")
        }
    }
    if (inList) html.append("</ul>")
    return html.toString()
}

// IntelliJ Platform 2026.1 (261) runs on and is compiled for Java 21.
kotlin {
    jvmToolchain(21)
    compilerOptions {
        // Do not use stdlib API newer than the Kotlin bundled with the minimum supported IDE.
        apiVersion = KotlinVersion.KOTLIN_1_9
    }
}

sourceSets {
    main {
        // Grammar-Kit / JFlex output (committed, see CLAUDE.md).
        java.srcDir("src/main/gen")
    }
}

dependencies {
    intellijPlatform {
        // An installed IDE (localIdePath, e.g. GIGA IDE 2026.1) is used as is; otherwise
        // IntelliJ IDEA of platformVersion is downloaded.
        val localIde = providers.gradleProperty("localIdePath").orNull
        if (localIde != null && file(localIde).exists()) {
            local(localIde)
        } else {
            intellijIdea(providers.gradleProperty("platformVersion"))
        }
        // The platform LSP client API (com.intellij.platform.lsp.api).
        bundledModule("intellij.platform.lsp")
        // The spellchecker is a separate module since 2026.1 (ZellSpellcheckingStrategy).
        bundledModule("intellij.spellchecker")
        testFramework(TestFrameworkType.Platform)
        pluginVerifier()
        zipSigner()
    }
    testImplementation("junit:junit:4.13.2")
    // Since 261 the concrete spelling inspection is provided by Natural Languages.
    intellijPlatform { testBundledPlugin("tanvd.grazi") }
    // The platform test framework references opentest4j (assertion classes) without shipping it.
    testImplementation("org.opentest4j:opentest4j:1.3.0")
}

intellijPlatform {
    // No forms and no @NotNull instrumentation needed; avoids the extra
    // instrumentation-tools download.
    instrumentCode = false
    buildSearchableOptions = false

    pluginConfiguration {
        id = "org.zell.idea"
        name = providers.gradleProperty("pluginName")
        version = pluginVersion
        changeNotes = providers.provider { unreleasedChangeNotes(layout.projectDirectory.file("CHANGELOG.md").asFile) }
        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = providers.gradleProperty("pluginUntilBuild")
        }
    }

    pluginVerification {
        ides {
            // The IDE the plugin is built against (build 261 is the minimum supported one).
            val localIde = providers.gradleProperty("localIdePath").orNull
            if (localIde != null && file(localIde).exists()) {
                local(file(localIde))
            } else {
                create(IntelliJPlatformType.IntellijIdea, providers.gradleProperty("platformVersion").get())
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Grammar-Kit: lexer from src/main/grammar/Zell.flex, parser + PSI from
// src/main/grammar/Zell.bnf (copied from the zell repo by tools/sync-zell.sh).
// ---------------------------------------------------------------------------

val generateZellLexer = tasks.register<GenerateLexerTask>("generateZellLexer") {
    sourceFile = layout.projectDirectory.file("src/main/grammar/Zell.flex")
    // purgeOldFiles wipes this whole directory: keep it lexer-only.
    targetOutputDir = layout.projectDirectory.dir("src/main/gen/org/zell/idea/lexer")
    purgeOldFiles = true
}

val generateZellParser = tasks.register<GenerateParserTask>("generateZellParser") {
    sourceFile = layout.projectDirectory.file("src/main/grammar/Zell.bnf")
    targetRootOutputDir = layout.projectDirectory.dir("src/main/gen")
    pathToParser = "org/zell/idea/parser/ZellParser.java"
    pathToPsiRoot = "org/zell/idea/psi"
    purgeOldFiles = true
}

// `./gradlew runIdeForUiTests`: a sandbox IDE with the plugin and the Remote Robot server
// (https://github.com/JetBrains/intellij-ui-test-robot) on http://127.0.0.1:8583, for driving the IDE
// from outside: JavaScript inside the IDE, component tree, clicks, screenshots. See tools/ui-robot.
// `-ProbotPort=N` moves it (with ROBOT_PORT=N for robot.py). The robot-server plugin is the only
// thing downloaded (from the JetBrains plugin repository), and only for this task.
val runIdeForUiTests by intellijPlatformTesting.runIde.registering {
    task {
        jvmArgumentProviders += CommandLineArgumentProvider {
            listOf(
                "-Drobot-server.port=" + providers.gradleProperty("robotPort").getOrElse("8583"),
                "-Dide.mac.message.dialogs.as.sheets=false",
                "-Djb.privacy.policy.text=<!--999.999-->",
                "-Djb.consents.confirmation.enabled=false",
                "-Dide.show.tips.on.startup.default.value=false",
                "-Didea.trust.all.projects=true",
            )
        }
    }
    plugins {
        robotServerPlugin()
    }
}

tasks {
    compileJava { dependsOn(generateZellLexer, generateZellParser) }
    compileKotlin { dependsOn(generateZellLexer, generateZellParser) }

    test {
        // The parser corpus test reads build/zell (tools/sync-zell.sh).
        systemProperty("zell.corpus", layout.buildDirectory.dir("zell").get().asFile.absolutePath)
        inputs.dir(layout.buildDirectory.dir("zell")).optional().withPropertyName("zellCorpus")
        // Directory with `zell` and `zell-lsp` for the toolchain integration tests
        // (skipped when unset), e.g. ZELL_TOOLCHAIN=../zell/target/release.
        providers.environmentVariable("ZELL_TOOLCHAIN").orNull?.let { systemProperty("zell.toolchain", it) }
    }
}
