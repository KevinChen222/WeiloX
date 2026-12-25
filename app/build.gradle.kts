import java.io.File
import java.util.Properties
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.Test

plugins {
    id("amplayer.android.application")
    id("amplayer.android.application.compose")
    id("amplayer.android.hilt")
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.aboutlibraries)
    alias(libs.plugins.androidx.baselineprofile)
}

val releaseKeystoreProperties = Properties().apply {
    val propsFile = rootProject.file("keystore.properties")
    if (propsFile.isFile) {
        propsFile.inputStream().use(::load)
    }
}

fun signingValue(propertyKey: String, envKey: String): String? =
    releaseKeystoreProperties.getProperty(propertyKey)?.trim()?.takeIf { it.isNotEmpty() }
        ?: System.getenv(envKey)?.trim()?.takeIf { it.isNotEmpty() }

val releaseStoreFilePath = signingValue("storeFile", "SIGNING_KEYSTORE_PATH")
val releaseStorePassword = signingValue("storePassword", "SIGNING_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingValue("keyAlias", "SIGNING_KEY_ALIAS")
val releaseKeyPassword = signingValue("keyPassword", "SIGNING_KEY_PASSWORD")
val releaseStoreType = signingValue("storeType", "SIGNING_KEYSTORE_TYPE")
val releaseStoreFile = releaseStoreFilePath?.let { path ->
    val candidate = File(path)
    if (candidate.isAbsolute) candidate else rootProject.file(path)
}
val hasReleaseSigningConfig = releaseStoreFile?.isFile == true &&
    !releaseStorePassword.isNullOrEmpty() &&
    !releaseKeyAlias.isNullOrEmpty() &&
    !releaseKeyPassword.isNullOrEmpty()

android {
    namespace = "com.amplayer.navidrome"

    defaultConfig {
        applicationId = "com.amplayer.navidrome"
        versionCode = 138
        versionName = "2.0.73"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    androidResources {
        localeFilters += listOf("en", "zh-rCN")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        if (hasReleaseSigningConfig) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                if (!releaseStoreType.isNullOrEmpty()) {
                    storeType = releaseStoreType
                }
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Uses local untracked keystore.properties (or CI env vars) when present; falls back to debug for CI apksigner re-signing or unconfigured local builds.
            signingConfig = if (hasReleaseSigningConfig) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    // Synthetic release-derived variants created by `androidx.baselineprofile`
    // (`benchmarkRelease`, `nonMinifiedRelease`) share Release no-op debug stubs.
    sourceSets.matching {
        it.name == "benchmarkRelease" || it.name == "nonMinifiedRelease"
    }.configureEach {
        kotlin.srcDir("src/release/kotlin")
    }

    // Separate `com.android.test` benchmark/profile runs require a single target APK per install;
    // keep per-ABI splits enabled for all standard Debug/Release builds.
    val isBenchmarkOrProfileTask = gradle.startParameter.taskNames.any { task ->
        task.contains("benchmark", ignoreCase = true) ||
            task.contains("BaselineProfile", ignoreCase = true) ||
            task.contains("NonMinified", ignoreCase = true)
    } || project.findProperty("disableAbiSplits")?.toString()?.toBoolean() == true

    splits {
        abi {
            isEnable = !isBenchmarkOrProfileTask
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "/META-INF/INDEX.LIST",
            )
        }
    }
}

aboutLibraries {
    offlineMode.set(gradle.startParameter.isOffline)
    collect {
        configPath.set(layout.projectDirectory.dir("aboutlibraries"))
    }
}

baselineProfile {
    automaticGenerationDuringBuild = false
}

dependencies {
    implementation(projects.core.common)
    implementation(projects.core.automation)
    implementation(projects.core.model)
    implementation(projects.core.source)
    implementation(projects.core.pluginRuntime)
    implementation(projects.core.recommendations)
    implementation(projects.core.network)
    implementation(projects.core.subsonic)
    implementation(projects.core.database)
    implementation(projects.core.playback)
    implementation(projects.core.localScanner)
    implementation(projects.core.lyrics)
    implementation(projects.core.lyricsUi)
    implementation(projects.core.designsystemAm)
    implementation(projects.core.miniplayer)
    implementation(projects.core.contextmenu)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":benchmark"))
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.windowsizeclass)
    implementation(libs.paging.compose)
    implementation(libs.coil.compose)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kyant.capsule)
    implementation(libs.aboutlibraries.core)
    implementation(libs.aboutlibraries.compose.m3)

    // Debug-only performance & leak instrumentation (zero footprint in Release builds)
    debugImplementation(libs.androidx.metrics.performance)
    debugImplementation(libs.leakcanary.android)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.media3.exoplayer)
    androidTestImplementation(libs.media3.database)
}

// Opt-in historical baseline anti-inflation check (not wired into verifyJvm so unit tests stay Git-independent).
tasks.register<JavaExec>("verifyHygieneBaselineHistory") {
    group = "verification"
    description = "Compares hygiene baselines against a trusted Git base to block quota inflation."
    mainClass.set("com.amplayer.navidrome.hygiene.HygieneBaselineHistoryGuard")
    classpath(tasks.named<Test>("testDebugUnitTest").get().classpath)

    val cliArgs = mutableListOf("--repo-root", rootProject.projectDir.absolutePath)
    project.findProperty("baselineBaseRef")?.toString()?.takeIf { it.isNotBlank() }?.let {
        cliArgs += listOf("--base", it)
    }
    project.findProperty("baselineTargetBranch")?.toString()?.takeIf { it.isNotBlank() }?.let {
        cliArgs += listOf("--target-branch", it)
    }
    project.findProperty("baselineBeforeSha")?.toString()?.takeIf { it.isNotBlank() }?.let {
        cliArgs += listOf("--before-sha", it)
    }
    project.findProperty("baselineMode")?.toString()?.takeIf { it.isNotBlank() }?.let {
        cliArgs += listOf("--mode", it)
    }
    args(cliArgs)
}

// Track external repository files read directly by DocIntegrityTest, CodeHygieneGuardTest,
// and BilingualLocalizationPurityTest so incremental test caching invalidates accurately.
tasks.withType<Test>().matching { it.name == "testDebugUnitTest" }.configureEach {

    inputs.files(
        rootProject.files(
            "DEVELOPER_GUIDE.md",
            "README.md",
            "LICENSE",
            "NOTICE.md",
            "compose_stability_config.conf",
            "settings.gradle.kts",
            "build.gradle.kts",
            "gradle/libs.versions.toml",
            "app/build.gradle.kts",
            "core/playback/third_party/ffmpeg/README.md",
            "third-party/mochi-compose/THIRD_PARTY_NOTICES.md",
        ),
    ).withPropertyName("hygieneRootFiles")
        .withPathSensitivity(PathSensitivity.RELATIVE)

    inputs.files(
        rootProject.fileTree("docs") { exclude("**/*.local.md") },
        rootProject.fileTree("scripts"),
        rootProject.fileTree("build-logic/convention/src/main/kotlin") { include("**/*.kt") },
        rootProject.fileTree("core") {
            include("*/build.gradle.kts")
            exclude("**/build/**")
        },
        rootProject.fileTree("core/database/schemas"),
        rootProject.fileTree("app/src/main/res") { include("values*/strings*.xml") },
        rootProject.fileTree("core") {
            include("*/src/main/res/values*/strings*.xml")
            exclude("**/build/**")
        },
        rootProject.fileTree("app/src/main") { include("**/*.kt") },
        rootProject.fileTree("core") {
            include("*/src/main/**/*.kt")
            exclude("**/build/**")
        },
        rootProject.fileTree("app/src/test/resources/hygiene") { include("*.txt") },
    ).withPropertyName("hygieneSourceAndDocTrees")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
