import java.io.File
import java.util.Locale
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

plugins {
    id("amplayer.android.library")
    id("amplayer.android.hilt")
    alias(libs.plugins.kotlin.serialization)
}

val quickjsHostNative by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}

val hostOsName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
val hostOsArch = System.getProperty("os.arch").orEmpty().lowercase(Locale.ROOT)
val hostNativeEntryPath = when {
    hostOsName.contains("linux") && (hostOsArch == "aarch64" || hostOsArch == "arm64") ->
        "jni/linux_aarch64/libquickjs.so"
    hostOsName.contains("linux") ->
        "jni/linux_x64/libquickjs.so"
    (hostOsName.contains("mac") || hostOsName.contains("osx")) && (hostOsArch == "aarch64" || hostOsArch == "arm64") ->
        "jni/macos_aarch64/libquickjs.dylib"
    hostOsName.contains("mac") || hostOsName.contains("osx") ->
        "jni/macos_x64/libquickjs.dylib"
    hostOsName.contains("windows") ->
        "jni/windows_x64/libquickjs.dll"
    else -> "jni/linux_x64/libquickjs.so"
}
val hostNativeLibFileName = hostNativeEntryPath.substringAfterLast('/')
val extractedQuickJsNativeDir = layout.buildDirectory.dir("quickjs-host-native")
val appBuildGradleKtsFile: File = rootProject.file("app/build.gradle.kts")
val versionNameRegex = Regex("""\bversionName\s*=\s*"([^"]+)"""")

fun extractHostVersionFromAppGradle(appGradleFile: File): String {
    if (!appGradleFile.isFile) {
        throw GradleException("Cannot locate app/build.gradle.kts to single-source plugin host version")
    }
    val content = appGradleFile.readText(Charsets.UTF_8)
    return versionNameRegex.find(content)
        ?.groupValues
        ?.getOrNull(1)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: throw GradleException("Unable to extract versionName from app/build.gradle.kts")
}

@CacheableTask
abstract class GeneratePluginHostVersionTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val appBuildGradleFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val appFile = appBuildGradleFile.get().asFile
        val content = appFile.readText(Charsets.UTF_8)
        val version = Regex("""\bversionName\s*=\s*"([^"]+)"""")
            .find(content)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: throw GradleException("Unable to extract versionName from ${appFile.name}")
        val escaped = version.replace("\\", "\\\\").replace("\"", "\\\"")
        val pkgDir = File(outputDir.get().asFile, "com/amplayer/navidrome/core/pluginruntime")
        pkgDir.mkdirs()
        File(pkgDir, "GeneratedPluginHostBuildInfo.kt").writeText(
            """
            package com.amplayer.navidrome.core.pluginruntime

            internal object GeneratedPluginHostBuildInfo {
                const val HOST_VERSION_NAME: String = "$escaped"
            }
            """.trimIndent() + "\n",
            Charsets.UTF_8,
        )
    }
}

@CacheableTask
abstract class AssembleSandboxBootstrapTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val partialsDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun assemble() {
        val partials = partialsDir.get().asFile
            .listFiles { file -> file.isFile && file.name.endsWith(".js") }
            ?.sortedBy { it.name }
            .orEmpty()
        if (partials.size != 6) {
            throw GradleException(
                "Expected 6 sandbox_bootstrap.js partials under ${partialsDir.get().asFile}, found ${partials.size}",
            )
        }
        val assembled = buildString {
            partials.forEachIndexed { index, partialFile ->
                if (index > 0) append('\n')
                append(partialFile.readText(Charsets.UTF_8).trimEnd('\r', '\n'))
                append('\n')
            }
        }
        val targetDir = File(outputDir.get().asFile, "plugin_runtime")
        targetDir.mkdirs()
        File(targetDir, "sandbox_bootstrap.js").writeText(assembled, Charsets.UTF_8)
    }
}

val generatePluginHostVersion by tasks.registering(GeneratePluginHostVersionTask::class) {
    appBuildGradleFile.set(appBuildGradleKtsFile)
    outputDir.set(layout.buildDirectory.dir("generated/source/pluginHostVersion/main/kotlin"))
}

val assembleSandboxBootstrap by tasks.registering(AssembleSandboxBootstrapTask::class) {
    partialsDir.set(layout.projectDirectory.dir("src/main/resources/plugin_runtime/partials"))
    outputDir.set(layout.buildDirectory.dir("generated/resources/sandboxBootstrap/main"))
}

extensions.configure<KotlinAndroidProjectExtension> {
    sourceSets.named("main") {
        kotlin.srcDir(generatePluginHostVersion.flatMap { it.outputDir })
    }
}

val extractQuickJsHostNative by tasks.registering(Copy::class) {
    from({
        quickjsHostNative.files.map { jarFile ->
            zipTree(jarFile).matching {
                include(hostNativeEntryPath)
            }
        }
    })
    into(extractedQuickJsNativeDir)
    eachFile {
        path = hostNativeLibFileName
    }
    includeEmptyDirs = false
}

android {
    namespace = "com.amplayer.navidrome.core.pluginruntime"

    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }

    buildFeatures {
        aidl = true
    }

    sourceSets {
        getByName("main") {
            resources.srcDir(assembleSandboxBootstrap.flatMap { it.outputDir })
        }
    }

    packaging {
        resources {
            excludes += "plugin_runtime/partials/**"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all { test ->
            test.dependsOn(extractQuickJsHostNative, assembleSandboxBootstrap)
            test.systemProperty(
                "com.dokar.quickjs.library.path",
                extractedQuickJsNativeDir.get().asFile.absolutePath,
            )
            test.systemProperty("com.dokar.quickjs.library.name", hostNativeLibFileName)
        }
    }
}

tasks.matching { it.name.contains("JavaRes") }.configureEach {
    dependsOn(assembleSandboxBootstrap)
}

dependencies {
    // Strictly 0-Compose, 0-Room, 0-Media3 plugin sandbox & runtime module.
    api(projects.core.source)
    api(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.network)

    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.quickjs.kt)
    implementation(libs.jsoup)

    quickjsHostNative(libs.quickjs.kt.jvm)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
}

tasks.register<JavaExec>("verifyPluginScript") {
    group = "verification"
    description = "Verifies a WeiloX plugin (.js script, .zip/.wlxplugin package, or unpacked directory) inside the JVM QuickJS sandbox."
    dependsOn(extractQuickJsHostNative, assembleSandboxBootstrap, "compileDebugUnitTestKotlin", "processDebugJavaRes")
    mainClass.set("com.amplayer.navidrome.core.pluginruntime.verifier.PluginScriptVerifierCli")

    val unitTestTask = tasks.named<Test>("testDebugUnitTest")
    classpath = files(
        unitTestTask.map { it.classpath },
        layout.projectDirectory.dir("src/main/resources"),
        assembleSandboxBootstrap.map { it.outputDir },
    )
    systemProperty(
        "com.dokar.quickjs.library.path",
        extractedQuickJsNativeDir.get().asFile.absolutePath,
    )
    systemProperty("com.dokar.quickjs.library.name", hostNativeLibFileName)

    doFirst {
        val rawPath = project.findProperty("pluginFile")?.toString()?.trim().orEmpty()
        if (rawPath.isEmpty()) {
            throw GradleException(
                "Missing -PpluginFile=<path>. Example: ./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=docs/plugin-sdk/demo-plugin-pkg",
            )
        }
        val resolved = File(rawPath).let { candidate ->
            when {
                candidate.isAbsolute -> candidate
                rootProject.file(rawPath).exists() -> rootProject.file(rawPath)
                else -> project.file(rawPath)
            }
        }
        if (!resolved.exists()) {
            throw GradleException("Plugin file or directory not found: ${resolved.absolutePath}")
        }
        val cliArgs = mutableListOf(resolved.absolutePath)
        val effectiveHostVersion = project.findProperty("hostVersion")
            ?.toString()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: extractHostVersionFromAppGradle(appBuildGradleKtsFile)
        cliArgs.add("--host-version")
        cliArgs.add(effectiveHostVersion)
        project.findProperty("lang")?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
            cliArgs.add("--lang")
            cliArgs.add(it)
        }
        if (project.findProperty("json")?.toString()?.trim()?.equals("true", ignoreCase = true) == true) {
            cliArgs.add("--json")
        }
        args = cliArgs
    }
}

tasks.register<JavaExec>("packPluginZip") {
    group = "build"
    description = "Validates a modular WeiloX plugin directory inside the JVM QuickJS sandbox and packs it into a clean .zip archive."
    dependsOn(extractQuickJsHostNative, assembleSandboxBootstrap, "compileDebugUnitTestKotlin", "processDebugJavaRes")
    mainClass.set("com.amplayer.navidrome.core.pluginruntime.verifier.PluginZipPackerCli")

    val unitTestTask = tasks.named<Test>("testDebugUnitTest")
    classpath = files(
        unitTestTask.map { it.classpath },
        layout.projectDirectory.dir("src/main/resources"),
        assembleSandboxBootstrap.map { it.outputDir },
    )
    systemProperty(
        "com.dokar.quickjs.library.path",
        extractedQuickJsNativeDir.get().asFile.absolutePath,
    )
    systemProperty("com.dokar.quickjs.library.name", hostNativeLibFileName)

    doFirst {
        val rawDir = project.findProperty("pluginDir")?.toString()?.trim().orEmpty()
        val rawOut = project.findProperty("outputZip")?.toString()?.trim().orEmpty()
        if (rawDir.isEmpty() || rawOut.isEmpty()) {
            throw GradleException(
                "Missing -PpluginDir=<dir> and/or -PoutputZip=<zip>. Example: ./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=docs/plugin-sdk/demo-plugin-pkg -PoutputZip=/tmp/demo-plugin.zip",
            )
        }
        val resolvedDir = File(rawDir).let { candidate ->
            when {
                candidate.isAbsolute -> candidate
                rootProject.file(rawDir).exists() -> rootProject.file(rawDir)
                else -> project.file(rawDir)
            }
        }
        if (!resolvedDir.isDirectory) {
            throw GradleException("Plugin directory not found: ${resolvedDir.absolutePath}")
        }
        val resolvedOut = File(rawOut).let { candidate ->
            if (candidate.isAbsolute) candidate else rootProject.file(rawOut)
        }
        val cliArgs = mutableListOf(resolvedDir.absolutePath, resolvedOut.absolutePath)
        val effectiveHostVersion = project.findProperty("hostVersion")
            ?.toString()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: extractHostVersionFromAppGradle(appBuildGradleKtsFile)
        cliArgs.add("--host-version")
        cliArgs.add(effectiveHostVersion)
        project.findProperty("lang")?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
            cliArgs.add("--lang")
            cliArgs.add(it)
        }
        if (project.findProperty("json")?.toString()?.trim()?.equals("true", ignoreCase = true) == true) {
            cliArgs.add("--json")
        }
        args = cliArgs
    }
}

tasks.register<JavaExec>("testPluginContract") {
    group = "verification"
    description = "Runs offline JVM contract tests on a WeiloX plugin and emits a shared PluginTestRunReport JSON."
    dependsOn(extractQuickJsHostNative, assembleSandboxBootstrap, "compileDebugUnitTestKotlin", "processDebugJavaRes")
    mainClass.set("com.amplayer.navidrome.core.pluginruntime.verifier.PluginContractTestCli")

    val unitTestTask = tasks.named<Test>("testDebugUnitTest")
    classpath = files(
        unitTestTask.map { it.classpath },
        layout.projectDirectory.dir("src/main/resources"),
        assembleSandboxBootstrap.map { it.outputDir },
    )
    systemProperty(
        "com.dokar.quickjs.library.path",
        extractedQuickJsNativeDir.get().asFile.absolutePath,
    )
    systemProperty("com.dokar.quickjs.library.name", hostNativeLibFileName)

    doFirst {
        val rawPath = project.findProperty("pluginFile")?.toString()?.trim().orEmpty()
        if (rawPath.isEmpty()) {
            throw GradleException(
                "Missing -PpluginFile=<path>. Example: ./gradlew :core:plugin-runtime:testPluginContract -PpluginFile=docs/plugin-sdk/demo-plugin-pkg",
            )
        }
        val resolved = File(rawPath).let { candidate ->
            when {
                candidate.isAbsolute -> candidate
                rootProject.file(rawPath).exists() -> rootProject.file(rawPath)
                else -> project.file(rawPath)
            }
        }
        if (!resolved.exists()) {
            throw GradleException("Plugin file or directory not found: ${resolved.absolutePath}")
        }
        val cliArgs = mutableListOf(resolved.absolutePath)
        val effectiveHostVersion = project.findProperty("hostVersion")
            ?.toString()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: extractHostVersionFromAppGradle(appBuildGradleKtsFile)
        cliArgs.add("--host-version")
        cliArgs.add(effectiveHostVersion)
        project.findProperty("lang")?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
            cliArgs.add("--lang")
            cliArgs.add(it)
        }
        project.findProperty("outputReport")?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { rawOut ->
            val resolvedOut = File(rawOut).let { candidate ->
                if (candidate.isAbsolute) candidate else rootProject.file(rawOut)
            }
            cliArgs.add("--output-report")
            cliArgs.add(resolvedOut.absolutePath)
        }
        if (project.findProperty("json")?.toString()?.trim()?.equals("true", ignoreCase = true) == true) {
            cliArgs.add("--json")
        }
        args = cliArgs
    }
}
