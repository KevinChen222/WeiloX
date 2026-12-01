# =============================================================================
# AmPlayer (Navidrome Apple Music Client) - R8 Full Mode Rules
# Target: android.enableR8.fullMode=true, minSdk=29, arm64-v8a < 8MB (M0 < 5MB)
# =============================================================================

# Retain line numbers & source file names for crash stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# -----------------------------------------------------------------------------
# Kotlinx Serialization (compile-time serializers under R8 Full Mode)
# -----------------------------------------------------------------------------
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.amplayer.navidrome.**$$serializer { *; }
-keepclassmembers class com.amplayer.navidrome.** {
    *** Companion;
}
-keepclasseswithmembers class com.amplayer.navidrome.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# -----------------------------------------------------------------------------
# Kotlin Parcelize
# -----------------------------------------------------------------------------
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

# -----------------------------------------------------------------------------
# AndroidX Room
# -----------------------------------------------------------------------------
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# -----------------------------------------------------------------------------
# AndroidX Media3 / ExoPlayer
# (Core rules are provided via consumer-proguard; keep custom extensions safe)
# -----------------------------------------------------------------------------
-keep class * extends androidx.media3.session.MediaLibraryService
-keep class * extends androidx.media3.session.MediaSessionService
-keep class * implements androidx.media3.common.audio.AudioProcessor {
    public <init>(...);
}
-dontwarn androidx.media3.**

# -----------------------------------------------------------------------------
# OkHttp / Okio (optional JVM/Conscrypt/BouncyCastle platform guards)
# -----------------------------------------------------------------------------
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# -----------------------------------------------------------------------------
# Dagger Hilt
# -----------------------------------------------------------------------------
-keep class dagger.hilt.** { *; }
-keep @dagger.hilt.android.HiltAndroidApp class * { *; }
-keep @dagger.hilt.android.AndroidEntryPoint class * { *; }

# -----------------------------------------------------------------------------
# AboutLibraries (runtime raw JSON parsing)
# -----------------------------------------------------------------------------
-keep class com.mikepenz.aboutlibraries.entity.** { *; }
-keepclassmembers class com.amplayer.navidrome.R$raw {
    public static int aboutlibraries;
}

# -----------------------------------------------------------------------------
# AGSL RuntimeShader (API 33+ platform class guard for minSdk 29)
# -----------------------------------------------------------------------------
-dontwarn android.graphics.RuntimeShader

# -----------------------------------------------------------------------------
# Strip verbose & debug logs in Release builds
# -----------------------------------------------------------------------------
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
}
