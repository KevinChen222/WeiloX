package com.amplayer.navidrome.automation

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.os.Bundle
import android.os.PowerManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import dagger.hilt.android.qualifiers.ApplicationContext
import java.lang.ref.WeakReference
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppAutomationLifecycleObserver internal constructor(
    private val lifecycleGuard: AutomationLifecycleGuard,
    private val isKeyguardLockedProvider: () -> Boolean,
    private val isInteractiveProvider: () -> Boolean,
) : Application.ActivityLifecycleCallbacks {

    @Inject
    constructor(
        @ApplicationContext appContext: Context,
        lifecycleGuard: AutomationLifecycleGuard,
    ) : this(
        lifecycleGuard = lifecycleGuard,
        isKeyguardLockedProvider = {
            appContext.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        },
        isInteractiveProvider = {
            appContext.getSystemService(PowerManager::class.java)?.isInteractive != false
        },
    )

    private val lock = Any()
    private var startedActivityCount: Int = 0
    private var resumedActivityRef: WeakReference<Activity>? = null

    fun currentActivity(): Activity? = synchronized(lock) {
        resumedActivityRef?.get()
    }

    fun currentResumedActivityName(): String? = synchronized(lock) {
        resumedActivityRef?.get()?.javaClass?.simpleName
    }

    fun refreshDeviceDisplayState() {
        lifecycleGuard.onKeyguardLockedChanged(isKeyguardLockedProvider())
        lifecycleGuard.onInteractiveChanged(isInteractiveProvider())
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) {
        val becameForeground = synchronized(lock) {
            startedActivityCount += 1
            startedActivityCount == 1
        }
        if (becameForeground) {
            lifecycleGuard.onForegroundChanged(true)
        }
        refreshDeviceDisplayState()
    }

    override fun onActivityResumed(activity: Activity) {
        synchronized(lock) {
            resumedActivityRef = WeakReference(activity)
            if (startedActivityCount == 0) {
                startedActivityCount = 1
            }
        }
        lifecycleGuard.onForegroundChanged(true)
        lifecycleGuard.onWindowFocusChanged(activity.hasWindowFocus())
        refreshDeviceDisplayState()
    }

    override fun onActivityPaused(activity: Activity) {
        synchronized(lock) {
            if (resumedActivityRef?.get() === activity) {
                resumedActivityRef = null
            }
        }
        refreshDeviceDisplayState()
    }

    override fun onActivityStopped(activity: Activity) {
        val becameBackground = synchronized(lock) {
            startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
            if (resumedActivityRef?.get() === activity) {
                resumedActivityRef = null
            }
            startedActivityCount == 0
        }
        refreshDeviceDisplayState()
        if (becameBackground) {
            lifecycleGuard.onForegroundChanged(false)
            lifecycleGuard.onWindowFocusChanged(false)
        }
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) {
        synchronized(lock) {
            if (resumedActivityRef?.get() === activity) {
                resumedActivityRef = null
            }
        }
    }
}
