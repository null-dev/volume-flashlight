package com.nulldev.volumeflashlight

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.RemoteException
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import com.nulldev.volumeflashlight.shizuku.InputEventUserService
import rikka.shizuku.Shizuku

/**
 * Foreground service that owns the screen-off Shizuku UserService binding.
 *
 * Lifecycle:
 *  - Started by MainActivity when the feature is enabled and Shizuku is available.
 *  - Binds to [InputEventUserService] only while the screen is off.
 *  - On [IInputEventCallback.onVolumeLongPress], toggles the torch.
 *  - On stop, unregisters the callback and destroys the UserService.
 */
class FlashlightService : Service() {

    private lateinit var flashlightManager: FlashlightManager
    private val vibrator by lazy { getSystemService(Vibrator::class.java) }
    private val powerManager by lazy { getSystemService(PowerManager::class.java) }
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }

    @Volatile private var inputEventService: IInputEventService? = null
    @Volatile private var shizukuBound = false
    @Volatile private var savedVolume = -1
    @Volatile private var volumeExpiresAt = 0L
    @Volatile private var longPressOccurred = false
    @Volatile private var restoring = false
    private var restoreThread: Thread? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        updateInputSource()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        disconnectShizuku(destroy = false)
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_SCREEN_OFF -> updateInputSource()
            }
        }
    }

    private val callback = object : IInputEventCallback.Stub() {
        override fun onVolumeKeyDown() {
            longPressOccurred = false
            if (savedVolume < 0 || System.currentTimeMillis() > volumeExpiresAt) {
                savedVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            }
        }

        override fun onVolumeKeyUp() {
            stopVolumeRestore()
            if (longPressOccurred) {
                restoreSavedVolume()
                volumeExpiresAt = System.currentTimeMillis() + 1_000L
            } else {
                savedVolume = -1
                volumeExpiresAt = 0L
            }
        }

        override fun onVolumeLongPress() {
            if (isScreenInteractive()) return
            longPressOccurred = true
            flashlightManager.toggle()
            vibrator.vibrate(
                VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE),
                VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ACCESSIBILITY)
            )
            startVolumeRestore()
        }
    }

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(packageName, InputEventUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("input_event")
            .version(BuildConfig.VERSION_CODE)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = IInputEventService.Stub.asInterface(binder) ?: return
            inputEventService = service
            try {
                val savedDevice = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    .getString(PREF_INPUT_DEVICE, null)
                if (savedDevice != null) {
                    service.startListeningOnDevice(savedDevice, callback)
                } else {
                    service.startListening(callback)
                }
            } catch (_: RemoteException) {
                stopSelf()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            inputEventService = null
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        flashlightManager = FlashlightManager(this)
        startForegroundWithNotification()
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        registerReceiver(
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
        )
        updateInputSource()
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        disconnectShizuku(destroy = true)
        flashlightManager.release()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ── private helpers ───────────────────────────────────────────────────────

    private fun startForegroundWithNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Flashlight Service", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateInputSource() {
        if (!isFeatureEnabled()) {
            stopSelf()
            return
        }
        if (isScreenInteractive()) {
            disconnectShizuku(destroy = false)
        } else {
            connectShizuku()
        }
    }

    private fun connectShizuku() {
        if (shizukuBound) return
        if (!Shizuku.pingBinder()) {
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return
        }
        try {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
            shizukuBound = true
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun disconnectShizuku(destroy: Boolean) {
        stopVolumeRestore()
        try { inputEventService?.stopListening() } catch (_: RemoteException) {}
        inputEventService = null
        if (shizukuBound) {
            try { Shizuku.unbindUserService(userServiceArgs, serviceConnection, destroy) } catch (_: Exception) {}
            shizukuBound = false
        }
    }

    private fun startVolumeRestore() {
        stopVolumeRestore()
        restoring = true
        restoreThread = Thread {
            while (restoring) {
                restoreSavedVolume()
                try { Thread.sleep(VOLUME_RESTORE_INTERVAL_MS) } catch (_: InterruptedException) { break }
            }
        }.also {
            it.isDaemon = true
            it.start()
        }
    }

    private fun stopVolumeRestore() {
        restoring = false
        restoreThread?.interrupt()
        restoreThread = null
    }

    private fun restoreSavedVolume() {
        val vol = savedVolume
        if (vol >= 0) audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0)
    }

    private fun isFeatureEnabled(): Boolean {
        return getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .getBoolean(PREF_ENABLED, false)
    }

    private fun isScreenInteractive(): Boolean = powerManager.isInteractive

    companion object {
        @Volatile var isRunning = false

        const val PREFS_NAME        = "app_prefs"
        const val PREF_ENABLED      = "enabled"
        const val PREF_INPUT_DEVICE = "selected_input_device"
        const val PREF_AUTO_START   = "auto_start"

        private const val CHANNEL_ID      = "flashlight_service"
        private const val NOTIFICATION_ID = 1
        private const val VOLUME_RESTORE_INTERVAL_MS = 25L
    }
}
