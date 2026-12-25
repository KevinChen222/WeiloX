# Keep WeiloX native AAudio and USB Audio JNI bridge methods intact under R8 full mode
-keep,includedescriptorclasses class com.amplayer.navidrome.core.playback.output.AaudioNativeBridge {
    native <methods>;
}
-keep,includedescriptorclasses class com.amplayer.navidrome.core.playback.usb.UsbAudioNativeBridge {
    native <methods>;
}

# Keep Media3 FrameworkMediaDrm's underlying android.media.MediaDrm reference so
# ObservingExoMediaDrm can read actual per-session MediaDrm.getSecurityLevel(sessionId).
-keepclassmembers class androidx.media3.exoplayer.drm.FrameworkMediaDrm {
    private final android.media.MediaDrm mediaDrm;
}
