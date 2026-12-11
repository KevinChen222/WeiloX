import java.io.File
import java.util.Locale
import org.gradle.api.GradleException
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.testing.Test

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

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all { test ->
            test.dependsOn(extractQuickJsHostNative)
            test.systemProperty(
                "com.dokar.quickjs.library.path",
                extractedQuickJsNativeDir.get().asFile.absolutePath,
            )
            test.systemProperty("com.dokar.quickjs.library.name", hostNativeLibFileName)
        }
    }
}

dependencies {
    // Strictly 0-Compose, 0-Room, 0-Media3 plugin sandbox & runtime module.
    api(projects.core.source)
    api(projects.core.model)
    implementation(projects.core.common)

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
}

tasks.register<JavaExec>("verifyPluginScript") {
    group = "verification"
    description = "Verifies a WeiloX plugin script inside the JVM QuickJS sandbox (capabilities, domains, networkPolicy, requestHeaders, requestPolicy, minHostVersion)."
    dependsOn(extractQuickJsHostNative, "compileDebugUnitTestKotlin", "processDebugJavaRes")
    mainClass.set("com.amplayer.navidrome.core.pluginruntime.verifier.PluginScriptVerifierCli")

    val unitTestTask = tasks.named<Test>("testDebugUnitTest")
    classpath = files(
        unitTestTask.map { it.classpath },
        layout.projectDirectory.dir("src/main/resources"),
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
                "Missing -PpluginFile=<path>. Example: ./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=docs/plugin-sdk/demo-plugin.js",
            )
        }
        val resolved = File(rawPath).let { candidate ->
            when {
                candidate.isAbsolute -> candidate
                rootProject.file(rawPath).exists() -> rootProject.file(rawPath)
                else -> project.file(rawPath)
            }
        }
        if (!resolved.isFile) {
            throw GradleException("Plugin script file not found: ${resolved.absolutePath}")
        }
        val cliArgs = mutableListOf(resolved.absolutePath)
        project.findProperty("hostVersion")?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
            cliArgs.add("--host-version")
            cliArgs.add(it)
        }
        project.findProperty("lang")?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
            cliArgs.add("--lang")
            cliArgs.add(it)
        }
        args = cliArgs
    }
}
