# Keep QuickJS sandbox isolated service and AIDL IPC contracts under R8 Full Mode.
-keep class com.amplayer.navidrome.core.pluginruntime.sandbox.QuickJsSandboxService { *; }
-keep interface com.amplayer.navidrome.core.pluginruntime.sandbox.IQuickJsSandbox { *; }
-keep class com.amplayer.navidrome.core.pluginruntime.sandbox.IQuickJsSandbox$** { *; }
-keep interface com.amplayer.navidrome.core.pluginruntime.sandbox.IPluginHostBridge { *; }
-keep class com.amplayer.navidrome.core.pluginruntime.sandbox.IPluginHostBridge$** { *; }

# Keep kotlinx.serialization DTOs exchanged across the sandbox pipe.
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class com.amplayer.navidrome.core.pluginruntime.** {
    *** Companion;
}
-keepclasseswithmembers class com.amplayer.navidrome.core.pluginruntime.** {
    kotlinx.serialization.KSerializer serializer(...);
}
