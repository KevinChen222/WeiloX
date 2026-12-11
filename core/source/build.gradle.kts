plugins {
    `java-library`
    id("amplayer.jvm.library")
}

dependencies {
    api(projects.core.model)
    api(libs.kotlinx.collections.immutable)
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}
