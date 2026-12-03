# Keep WeiloX native AAudio JNI bridge methods intact under R8 full mode
-keep,includedescriptorclasses class com.amplayer.navidrome.core.playback.output.AaudioNativeBridge {
    native <methods>;
}
