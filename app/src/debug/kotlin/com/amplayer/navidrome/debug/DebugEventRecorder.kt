package com.amplayer.navidrome.debug

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import com.amplayer.navidrome.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Debug-only user interaction ring buffer (last 300 events) + chained uncaught crash reporter.
 *
 * Persists crashes and session breadcrumbs under `cacheDir/debug_logs/` so post-mortem logs remain
 * inspectable after process restart. In `release` builds, replaced by a zero-byte no-op stub.
 */
object DebugEventRecorder {
    private const val MAX_EVENTS = 300
    private const val LOG_TAG = "WeiloXDebug"
    private const val DIR_NAME = "debug_logs"
    private const val CRASH_FILE = "last_crash.log"
    private const val SESSION_FILE = "latest_session.log"

    private val installed = AtomicBoolean(false)
    private val lock = Any()
    private val events = ArrayDeque<String>(MAX_EVENTS)
    private val revisionCounter = AtomicInteger(0)
    @Volatile
    private var logDir: File? = null

    fun install(application: Application) {
        if (!installed.compareAndSet(false, true)) return
        val dir = File(application.cacheDir, DIR_NAME).apply { mkdirs() }
        logDir = dir

        log(
            tag = "APP",
            message = "Start v${BuildConfig.VERSION_NAME} API=${Build.VERSION.SDK_INT} ${Build.MANUFACTURER}/${Build.MODEL}",
        )

        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                writeCrashReport(thread = thread, throwable = throwable)
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    fun log(tag: String, message: String) {
        val timestamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val line = "[$timestamp] [$tag] $message"
        Log.d(LOG_TAG, line)
        synchronized(lock) {
            if (events.size >= MAX_EVENTS) {
                events.removeFirst()
            }
            events.addLast(line)
        }
        revisionCounter.incrementAndGet()
    }

    fun revision(): Int = revisionCounter.get()

    fun hasCrashLog(): Boolean {
        val file = logDir?.let { File(it, CRASH_FILE) } ?: return false
        return file.exists() && file.length() > 0L
    }

    fun readCrashLog(): String {
        val file = logDir?.let { File(it, CRASH_FILE) } ?: return ""
        return if (file.exists()) runCatching { file.readText() }.getOrDefault("") else ""
    }

    fun snapshotEvents(): List<String> = synchronized(lock) { events.toList() }

    fun buildDiagnosticReport(): String = buildString {
        appendLine("=== WeiloX Debug Diagnostic Report ===")
        appendLine("Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) | Build: DEBUG")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine()
        val crash = readCrashLog()
        if (crash.isNotBlank()) {
            appendLine("--- LAST CRASH ---")
            appendLine(crash.trimEnd())
            appendLine()
        }
        appendLine("--- USER INTERACTION TRAIL (latest ${MAX_EVENTS}) ---")
        snapshotEvents().forEach { appendLine(it) }
    }

    fun clearLogs() {
        synchronized(lock) {
            events.clear()
        }
        logDir?.let { dir ->
            runCatching { File(dir, CRASH_FILE).delete() }
            runCatching { File(dir, SESSION_FILE).delete() }
        }
        revisionCounter.incrementAndGet()
    }

    fun copyReportToClipboard(context: Context) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("WeiloX Debug Logs", buildDiagnosticReport()))
    }

    fun shareReport(context: Context) {
        val report = buildDiagnosticReport()
        val file = logDir?.let { File(it, SESSION_FILE) }
        if (file != null) {
            runCatching { file.writeText(report) }
        }
        val shareIntent = if (file != null && file.exists()) {
            runCatching {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file,
                )
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "WeiloX Debug Logs & Crash Report")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }.getOrElse {
                fallbackTextIntent(report)
            }
        } else {
            fallbackTextIntent(report)
        }
        runCatching {
            context.startActivity(
                Intent.createChooser(shareIntent, "分享调试日志").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun fallbackTextIntent(report: String): Intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "WeiloX Debug Logs & Crash Report")
        putExtra(Intent.EXTRA_TEXT, report)
    }

    private fun writeCrashReport(thread: Thread, throwable: Throwable) {
        val dir = logDir ?: return
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val content = buildString {
            appendLine("Crash Time: $timestamp")
            appendLine("Thread: ${thread.name} (id=${thread.id})")
            appendLine("Exception: ${throwable::class.java.name}: ${throwable.message}")
            appendLine(sw.toString())
            appendLine("--- BREADCRUMBS BEFORE CRASH ---")
            snapshotEvents().takeLast(60).forEach { appendLine(it) }
        }
        File(dir, CRASH_FILE).writeText(content)
        File(dir, SESSION_FILE).writeText(buildDiagnosticReport())
    }
}
