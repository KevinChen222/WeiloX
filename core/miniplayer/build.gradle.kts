plugins {
    id("amplayer.android.library")
    id("amplayer.android.library.compose")
}

android {
    namespace = "com.amplayer.navidrome.core.miniplayer"
}

dependencies {
    api(projects.core.designsystemAm)
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.ui.graphics)
    api(libs.androidx.compose.foundation)
    api(libs.androidx.lifecycle.runtime.compose)
    api(libs.kyant.capsule)
    api(libs.coil.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)

    testImplementation(libs.junit)
}
