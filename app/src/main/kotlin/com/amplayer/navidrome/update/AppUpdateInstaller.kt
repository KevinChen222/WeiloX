package com.amplayer.navidrome.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Abstraction over Android APK package installer & unknown-app-sources permission checks so
 * [AppUpdateViewModel] can be fully verified on the JVM.
 */
interface AppUpdateInstaller {
    fun canRequestPackageInstalls(): Boolean
    fun launchInstall(apkFile: File): Result<Unit>
    fun openUnknownAppSourcesSettings(): Result<Unit>
}

@Singleton
class AndroidAppUpdateInstaller @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : AppUpdateInstaller {

    override fun canRequestPackageInstalls(): Boolean =
        runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    override fun launchInstall(apkFile: File): Result<Unit> = runCatching {
        require(apkFile.isFile) { "APK file does not exist: ${apkFile.name}" }
        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    override fun openUnknownAppSourcesSettings(): Result<Unit> = runCatching {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    companion object {
        private const val APK_MIME_TYPE: String = "application/vnd.android.package-archive"
    }
}
