plugins {
    id("amplayer.android.library")
    id("amplayer.android.hilt")
}

android {
    namespace = "com.amplayer.navidrome.core.common"
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
