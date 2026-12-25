package com.amplayer.navidrome.core.pluginruntime.sandbox;

import android.os.ParcelFileDescriptor;

interface IPluginHostBridge {
    ParcelFileDescriptor executeHttp(in ParcelFileDescriptor requestReadFd);
    oneway void cancelHttp(String requestId);
    String getCookiesForUrl(String url);
    oneway void reportEndpointOutcome(
        String pluginId,
        String endpointId,
        boolean ok,
        long latencyMs,
        int statusCode,
        String errorCode
    );
}
