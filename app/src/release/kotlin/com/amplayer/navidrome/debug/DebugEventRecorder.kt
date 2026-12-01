package com.amplayer.navidrome.debug

import android.app.Application

/**
 * Release no-op stub for [DebugEventRecorder]. Inlined and completely stripped by R8 Full Mode
 * so Release APKs carry zero debug logging or crash-file footprint.
 */
object DebugEventRecorder {
    fun install(application: Application) = Unit

    fun log(tag: String, message: String) = Unit
}
