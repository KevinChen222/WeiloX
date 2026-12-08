plugins {
    id("amplayer.jvm.library")
}

dependencies {
    implementation(project(":core:model"))
    implementation(libs.kotlinx.collections.immutable)

    testImplementation(libs.junit)
}
