plugins {
    id("amplayer.android.library")
    id("amplayer.android.library.compose")
}

android {
    namespace = "com.amplayer.navidrome.core.contextmenu"
}

dependencies {
    api(projects.core.liquidmenu)
    api(projects.core.designsystemAm)
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.ui.graphics)
    api(libs.androidx.compose.foundation)
    api(libs.androidx.lifecycle.runtime.compose)
    api(libs.kotlinx.collections.immutable)
    api(libs.kyant.capsule)
    implementation(libs.androidx.compose.material3)

    testImplementation(libs.junit)
}
