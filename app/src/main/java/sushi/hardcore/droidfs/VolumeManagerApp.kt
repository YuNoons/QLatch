package sushi.hardcore.droidfs

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import sushi.hardcore.droidfs.content_providers.TemporaryFileProvider
import sushi.hardcore.droidfs.util.AndroidUtils

class VolumeManagerApp : Application(), DefaultLifecycleObserver {
    companion object {
        private const val TAG = "VolumeManagerApp"
        const val ACTION_CLOSE_ALL_VOLUMES = "close_all"
    }

    private val closingServiceIntent by lazy {
        Intent(this, ClosingService::class.java)
    }
    private val keepAliveServiceStartIntent by lazy {
        Intent(this, KeepAliveService::class.java).apply {
            action = KeepAliveService.ACTION_START
        }.putExtra(
            "notification", KeepAliveService.NotificationDetails(
                "KeepAlive",
                getString(R.string.keep_alive_notification_title),
                getString(R.string.keep_alive_notification_text),
                KeepAliveService.NotificationDetails.NotificationAction(
                    R.drawable.icon_lock,
                    getString(R.string.close_all),
                    ACTION_CLOSE_ALL_VOLUMES,
                )
            )
        )
    }
    private val usfBackgroundDelegate = AndroidUtils.LiveBooleanPreference("usf_background", false) { _ ->
        updateServicesStates()
    }
    private val usfBackground by usfBackgroundDelegate
    private val usfKeepOpenDelegate = AndroidUtils.LiveBooleanPreference("usf_keep_open", false) { _ ->
        updateServicesStates()
    }
    private val usfKeepOpen by usfKeepOpenDelegate
    private val lockOnScreenLockDelegate = AndroidUtils.LiveBooleanPreference("lock_on_screen_lock", true)
    private val lockOnScreenLock by lockOnScreenLockDelegate
    var isExporting = false
    @Volatile
    var isStartingExternalApp = false
    @Volatile
    private var externalAppWentBackground = false
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var pendingScreenOffLock = false
    private val externalLaunchResetRunnable = Runnable {
        if (isStartingExternalApp && !externalAppWentBackground) {
            isStartingExternalApp = false
            TemporaryFileProvider.wipeIfInitialized()
        }
    }

    fun markExternalAppLaunched() {
        mainHandler.removeCallbacks(externalLaunchResetRunnable)
        isStartingExternalApp = true
        externalAppWentBackground = false
    }

    fun cancelExternalAppLaunch() {
        mainHandler.removeCallbacks(externalLaunchResetRunnable)
        isStartingExternalApp = false
        externalAppWentBackground = false
    }

    /**
     * Called from BaseActivity.onResume().
     * If QLatch actually went to background for the external app, clear immediately.
     * If it only resumed after dismissing the system chooser/permission dialog, wait
     * briefly for a real onStop(); otherwise clear the stale flag.
     */
    fun onActivityResumedAfterExternalLaunch(): Boolean {
        if (!isStartingExternalApp) return false
        if (externalAppWentBackground) {
            mainHandler.removeCallbacks(externalLaunchResetRunnable)
            isStartingExternalApp = false
            externalAppWentBackground = false
            TemporaryFileProvider.wipeIfInitialized()
            return true
        }
        mainHandler.removeCallbacks(externalLaunchResetRunnable)
        mainHandler.postDelayed(externalLaunchResetRunnable, 800L)
        return false
    }

    /**
     * True while the app is in the foreground (between [onResume] and [onStop] of
     * ProcessLifecycleOwner).
     */
    private var isAppInForeground = false

    /**
     * Number of critical volume operations (volume creation + first import of the
     * source data) currently running.
     *
     * While such an operation is running, the volumes involved must NOT be closed:
     * closing them cancels the import coroutine in the middle, which used to silently
     * kill the whole completion flow (no "delete the original folder?" dialog, no error,
     * half-encrypted volume left in the list). This is a deliberate, short-lived
     * exception to the auto-lock policy: as soon as the last operation finishes, the
     * standard closing rules apply again (immediately if the app is already in background).
     */
    private var volumeOperationCount = 0
    val isVolumeOperationInProgress: Boolean
        get() = synchronized(this) { volumeOperationCount > 0 }

    fun beginVolumeOperation() {
        synchronized(this) {
            volumeOperationCount++
        }
    }

    fun endVolumeOperation() {
        val shouldApply = synchronized(this) {
            if (volumeOperationCount > 0) {
                volumeOperationCount--
            }
            volumeOperationCount == 0
        }
        if (!shouldApply) return

        val applyLock = Runnable {
            if (isVolumeOperationInProgress) return@Runnable
            if (pendingScreenOffLock) {
                pendingScreenOffLock = false
                cancelExternalAppLaunch()
                volumeManager.closeAll()
                TemporaryFileProvider.wipeIfInitialized()
                updateServicesStates()
            } else if (!isAppInForeground) {
                // The operation finished while the app was in background: apply the
                // auto-lock rules that were postponed because of it.
                if (!usfBackground) {
                    volumeManager.closeAll()
                }
                if (!usfBackground || !isExporting) {
                    TemporaryFileProvider.wipeIfInitialized()
                }
                updateServicesStates()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyLock.run()
        } else {
            mainHandler.post(applyLock)
        }
    }
    private val screenLockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF && (lockOnScreenLock || !usfBackground)) {
                if (isVolumeOperationInProgress) {
                    // Do not lose the lock request while a long import is running.
                    pendingScreenOffLock = true
                } else {
                    cancelExternalAppLaunch()
                    volumeManager.closeAll()
                    TemporaryFileProvider.wipeIfInitialized()
                }
            }
        }
    }
    val volumeManager = VolumeManager(this).also {
        it.observe(object : VolumeManager.Observer {
            override fun onVolumeStateChanged(volume: VolumeData) {
                updateServicesStates()
            }

            override fun onAllVolumesClosed() {
                stopKeepAliveService()
                stopService(closingServiceIntent)
                ZipCacheCleaner.clear(this@VolumeManagerApp)
            }
        })
    }

    override fun onCreate() {
        super<Application>.onCreate()
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        ZipCacheCleaner.cleanup(this)
        AndroidUtils.LiveBooleanPreference.init(this, usfBackgroundDelegate, usfKeepOpenDelegate, lockOnScreenLockDelegate)
        ContextCompat.registerReceiver(
            this,
            screenLockReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    fun updateServicesStates() {
        if (usfBackground && volumeManager.getVolumeCount() > 0) {
            if (usfKeepOpen) {
                stopService(closingServiceIntent)
                if (!AndroidUtils.isServiceRunning(this@VolumeManagerApp, KeepAliveService::class.java)) {
                    try {
                        ContextCompat.startForegroundService(this, keepAliveServiceStartIntent)
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not start KeepAliveService", e)
                    }
                }
            } else {
                stopKeepAliveService()
                if (!AndroidUtils.isServiceRunning(this@VolumeManagerApp, ClosingService::class.java)) {
                    try {
                        startService(closingServiceIntent)
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not start ClosingService", e)
                    }
                }
            }
        } else {
            stopService(closingServiceIntent)
            stopKeepAliveService()
        }
    }

    private fun stopKeepAliveService() {
        stopService(Intent(this, KeepAliveService::class.java))
    }

    override fun onResume(owner: LifecycleOwner) {
        isAppInForeground = true
        pendingScreenOffLock = false
        if (externalAppWentBackground) {
            mainHandler.removeCallbacks(externalLaunchResetRunnable)
            isStartingExternalApp = false
            externalAppWentBackground = false
            TemporaryFileProvider.wipeIfInitialized()
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        isAppInForeground = false
        mainHandler.removeCallbacks(externalLaunchResetRunnable)
        if (isStartingExternalApp) {
            externalAppWentBackground = true
            return
        }
        if (isVolumeOperationInProgress) {
            // A volume creation / first import is still running in the file operation
            // service. Closing the volumes now would cancel it halfway. The normal
            // background policy is applied by endVolumeOperation() as soon as it finishes.
            return
        }
        if (!usfBackground) {
            volumeManager.closeAll()
        }
        if (!usfBackground || !isExporting) {
            TemporaryFileProvider.wipeIfInitialized()
        }
    }
}