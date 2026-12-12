package com.amplayer.navidrome.core.pluginruntime.sandbox;

import android.os.ParcelFileDescriptor;
import com.amplayer.navidrome.core.pluginruntime.sandbox.IPluginHostBridge;

interface IQuickJsSandbox {
    void execute(
        in ParcelFileDescriptor requestReadFd,
        in ParcelFileDescriptor responseWriteFd,
        in IPluginHostBridge hostBridge
    );
    oneway void cancelEval(String evalId);
}
