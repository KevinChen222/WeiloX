plugins {
    id("amplayer.jvm.library")
}

dependencies {
    implementation(project(":core:model"))
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}

tasks.withType<Test>().configureEach {
    val snapshotPath = providers.gradleProperty("recoSnapshot").orNull
    if (!snapshotPath.isNullOrBlank()) {
        systemProperty("recoSnapshot", snapshotPath)
        outputs.upToDateWhen { false }
        testLogging {
            showStandardStreams = true
        }
    }
    providers.gradleProperty("recoFullCatalog").orNull?.let {
        systemProperty("recoFullCatalog", it)
    }
    providers.gradleProperty("recoDay").orNull?.let {
        systemProperty("recoDay", it)
    }
    providers.gradleProperty("recoManualOrdinal").orNull?.let {
        systemProperty("recoManualOrdinal", it)
    }
}
