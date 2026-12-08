plugins {
    id("amplayer.android.library")
    id("amplayer.android.library.compose")
}

android {
    namespace = "com.amplayer.navidrome.core.miniplayer"
}

dependencies {
    api(projects.core.designsystemAm)
    implementation(libs.androidx.activity.compose)

    testImplementation(libs.junit)
}
