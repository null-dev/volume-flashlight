package com.nulldev.volumeflashlight

import android.accessibilityservice.AccessibilityService
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

class VolumeButtonAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val vibrator by lazy { getSystemService(Vibrator::class.java) }
    private val powerManager by lazy { getSystemService(PowerManager::class.java) }
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private var flashlightManager: FlashlightManager? = null
    private var volumeDownHeld = false
    private var longPressTriggered = false

    private val longPressRunnable = Runnable {
        if (!volumeDownHeld || longPressTriggered || !isFeatureEnabled()) return@Runnable
        longPressTriggered = true
        toggleFlashlight()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        flashlightManager = FlashlightManager(this)
    }

    override fun onDestroy() {
        handler.removeCallbacks(longPressRunnable)
        flashlightManager?.release()
        flashlightManager = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return super.onKeyEvent(event)
        if (!powerManager.isInteractive) return false
        if (!isFeatureEnabled()) return false

        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    volumeDownHeld = true
                    longPressTriggered = false
                    handler.postDelayed(longPressRunnable, VolumeButtonShortcut.LONG_PRESS_MS)
                }
                return true
            }
            KeyEvent.ACTION_UP -> {
                volumeDownHeld = false
                handler.removeCallbacks(longPressRunnable)
                if (!longPressTriggered) lowerVolume()
                return true
            }
        }
        return true
    }

    private fun isFeatureEnabled(): Boolean {
        return getSharedPreferences(FlashlightService.PREFS_NAME, MODE_PRIVATE)
            .getBoolean(FlashlightService.PREF_ENABLED, false)
    }

    private fun toggleFlashlight() {
        flashlightManager?.toggle()
        vibrator.vibrate(
            VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE),
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ACCESSIBILITY)
        )
    }

    private fun lowerVolume() {
        audioManager.adjustSuggestedStreamVolume(
            AudioManager.ADJUST_LOWER,
            AudioManager.USE_DEFAULT_STREAM_TYPE,
            AudioManager.FLAG_SHOW_UI
        )
    }
}
