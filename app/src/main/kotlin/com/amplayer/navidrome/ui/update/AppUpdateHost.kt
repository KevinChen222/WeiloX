package com.amplayer.navidrome.ui.update

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.update.AppUpdateEvent
import com.amplayer.navidrome.update.AppUpdateViewModel
import dagger.hilt.internal.GeneratedComponentManagerHolder

/**
 * Isolated root overlay host for in-app GitHub Releases updates.
 *
 * Isolates update state collection, launch auto-check, foreground permission-grant resumption,
 * manual-check feedback toasts, and [AppUpdateDialog] away from [com.amplayer.navidrome.ui.AppleMusicAppShell]
 * so the root shell incurs zero recompositions during checks or downloads.
 */
@Composable
internal fun AppShellUpdateHost() {
    val viewModelStoreOwner = LocalViewModelStoreOwner.current
    val appUpdateViewModel: AppUpdateViewModel = if (viewModelStoreOwner is GeneratedComponentManagerHolder) {
        viewModel()
    } else {
        return
    }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val toastController = LocalWeiloToastController.current
    val uiState by appUpdateViewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(appUpdateViewModel) {
        appUpdateViewModel.triggerAutoCheckIfNeeded()
    }

    DisposableEffect(lifecycleOwner, appUpdateViewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                appUpdateViewModel.onAppResumed()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(appUpdateViewModel, toastController, context) {
        appUpdateViewModel.events.collect { event ->
            when (event) {
                AppUpdateEvent.UpToDate -> {
                    toastController.showSuccess(
                        context.getString(R.string.update_toast_up_to_date, uiState.currentVersionName),
                    )
                }

                is AppUpdateEvent.CheckFailed -> {
                    toastController.showError(formatUpdateErrorMessage(context, event.error))
                }

                is AppUpdateEvent.InstallLaunchFailed -> {
                    toastController.showError(formatUpdateErrorMessage(context, event.error))
                }
            }
        }
    }

    AppUpdateDialog(
        currentVersionName = uiState.currentVersionName,
        dialogState = uiState.dialogState,
        onConfirmUpdate = appUpdateViewModel::confirmUpdateAndDownload,
        onDismissLater = appUpdateViewModel::dismissDialog,
        onCancelDownload = appUpdateViewModel::cancelDownload,
        onOpenInstallSettings = appUpdateViewModel::openUnknownAppSourcesSettings,
        onInstallNow = appUpdateViewModel::installDownloadedApk,
        onRetry = appUpdateViewModel::retry,
    )
}
