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

    testImplementation(libs.junit)
}
