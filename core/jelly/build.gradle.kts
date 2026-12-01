plugins {
    id("amplayer.android.library")
    id("amplayer.android.library.compose")
}

android {
    namespace = "com.amplayer.navidrome.core.jelly"
}

dependencies {
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.ui.graphics)
    api(libs.androidx.compose.foundation)

    testImplementation(libs.junit)
}
