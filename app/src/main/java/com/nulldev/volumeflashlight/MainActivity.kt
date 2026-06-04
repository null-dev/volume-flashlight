package com.nulldev.volumeflashlight

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast
import com.nulldev.volumeflashlight.shizuku.InputEventUserService
import rikka.shizuku.Shizuku

/**
 * Minimal UI: shows accessibility/Shizuku status and a single Start/Stop toggle.
 * Persistent screen-off work lives in [FlashlightService]; screen-on key filtering lives
 * in [VolumeButtonAccessibilityService].
 */
class MainActivity : Activity() {

    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var tvShizukuStatus: TextView
    private lateinit var tvServiceStatus: TextView
    private lateinit var btnToggle: Button
    private lateinit var btnAccessibilitySettings: Button
    private lateinit var btnEvdevMonitor: Button
    private lateinit var btnPickDevice: Button
    private lateinit var cbAutoStart: CheckBox

    private val handler = Handler(Looper.getMainLooper())
    private var shizukuPermissionRequested = false

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(packageName, InputEventUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("input_event")
            .version(BuildConfig.VERSION_CODE)
    }

    // One-shot connection used only to fetch the device list for the picker dialog.
    private val devicePickerConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = IInputEventService.Stub.asInterface(binder) ?: return
            val devices = try { svc.getInputDevices() } catch (_: Exception) { emptyList() }
            try { Shizuku.unbindUserService(userServiceArgs, this, false) } catch (_: Exception) {}
            showDeviceDialog(devices)
        }
        override fun onServiceDisconnected(name: ComponentName?) {}
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, _ ->
        syncScreenOffService()
        updateUi()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvAccessibilityStatus = findViewById(R.id.tv_accessibility_status)
        tvShizukuStatus = findViewById(R.id.tv_shizuku_status)
        tvServiceStatus = findViewById(R.id.tv_service_status)
        btnToggle = findViewById(R.id.btn_toggle)
        btnAccessibilitySettings = findViewById(R.id.btn_accessibility_settings)
        btnEvdevMonitor = findViewById(R.id.btn_evdev_monitor)
        btnPickDevice = findViewById(R.id.btn_pick_device)
        cbAutoStart = findViewById(R.id.cb_auto_start)

        btnToggle.setOnClickListener { onToggleClicked() }
        btnAccessibilitySettings.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        btnEvdevMonitor.setOnClickListener {
            startActivity(Intent(this, EvdevMonitorActivity::class.java))
        }
        btnPickDevice.setOnClickListener { showPickDeviceDialog() }
        cbAutoStart.setOnClickListener {
            getSharedPreferences(FlashlightService.PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putBoolean(FlashlightService.PREF_AUTO_START, cbAutoStart.isChecked)
                .apply()
        }
        Shizuku.addRequestPermissionResultListener(permissionListener)
    }

    override fun onResume() {
        super.onResume()
        maybeRequestShizukuForEnabledFeature()
        syncScreenOffService()
        updateUi()
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(permissionListener)
    }

    // ── UI helpers ────────────────────────────────────────────────────────────

    private fun updateUi() {
        val shizukuRunning = Shizuku.pingBinder()
        val shizukuReady = isShizukuReady()
        val accessibilityReady = AccessibilityStatus.isVolumeButtonServiceEnabled(this)
        val prefs = getSharedPreferences(FlashlightService.PREFS_NAME, MODE_PRIVATE)
        val featureEnabled = prefs.getBoolean(FlashlightService.PREF_ENABLED, false)

        tvAccessibilityStatus.text = if (accessibilityReady)
            getString(R.string.accessibility_ready)
        else
            getString(R.string.accessibility_not_enabled)

        tvShizukuStatus.text = when {
            !shizukuRunning -> getString(R.string.shizuku_not_running)
            !shizukuReady   -> getString(R.string.shizuku_no_permission)
            else            -> getString(R.string.shizuku_ready)
        }

        tvServiceStatus.text = when {
            !featureEnabled -> getString(R.string.service_inactive)
            accessibilityReady && shizukuReady -> getString(R.string.service_active_full)
            accessibilityReady -> getString(R.string.service_active_screen_on)
            shizukuReady -> getString(R.string.service_active_screen_off)
            else -> getString(R.string.service_waiting_for_accessibility)
        }

        btnToggle.text = if (featureEnabled) getString(R.string.btn_stop)
                         else getString(R.string.btn_start)
        btnEvdevMonitor.isEnabled = shizukuRunning
        btnPickDevice.isEnabled = shizukuRunning

        cbAutoStart.isChecked = prefs.getBoolean(FlashlightService.PREF_AUTO_START, false)
    }

    private fun showPickDeviceDialog() {
        if (!Shizuku.pingBinder()) {
            Toast.makeText(this, R.string.shizuku_not_running, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            Shizuku.bindUserService(userServiceArgs, devicePickerConnection)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.shizuku_no_permission, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showDeviceDialog(devices: List<String>) {
        val prefs = getSharedPreferences(FlashlightService.PREFS_NAME, MODE_PRIVATE)
        val saved = prefs.getString(FlashlightService.PREF_INPUT_DEVICE, null)

        val options = arrayOf(getString(R.string.pick_device_auto)) +
                devices.map { it.substringAfterLast("/") }.toTypedArray()
        val checked = if (saved == null) 0
                      else devices.indexOfFirst { it == saved }.let { if (it < 0) 0 else it + 1 }

        AlertDialog.Builder(this)
            .setTitle(R.string.pick_device_title)
            .setSingleChoiceItems(options, checked) { dialog, which ->
                val selected = if (which == 0) null else devices[which - 1]
                prefs.edit().putString(FlashlightService.PREF_INPUT_DEVICE, selected).apply()
                dialog.dismiss()
            }
            .show()
    }

    private fun onToggleClicked() {
        val prefs = getSharedPreferences(FlashlightService.PREFS_NAME, MODE_PRIVATE)
        val enabled = prefs.getBoolean(FlashlightService.PREF_ENABLED, false)

        if (enabled) {
            prefs.edit().putBoolean(FlashlightService.PREF_ENABLED, false).apply()
            stopService(Intent(this, FlashlightService::class.java))
            handler.postDelayed(::updateUi, 300)
            updateUi()
            return
        }

        prefs.edit().putBoolean(FlashlightService.PREF_ENABLED, true).apply()

        val accessibilityReady = AccessibilityStatus.isVolumeButtonServiceEnabled(this)
        if (!accessibilityReady) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } else {
            maybeRequestShizukuForEnabledFeature()
        }

        syncScreenOffService()

        // Service state updates asynchronously; refresh after a short delay.
        handler.postDelayed(::updateUi, 300)
        updateUi()
    }

    private fun syncScreenOffService() {
        val prefs = getSharedPreferences(FlashlightService.PREFS_NAME, MODE_PRIVATE)
        val intent = Intent(this, FlashlightService::class.java)
        if (prefs.getBoolean(FlashlightService.PREF_ENABLED, false) && isShizukuReady()) {
            startForegroundService(intent)
        } else {
            stopService(intent)
        }
    }

    private fun isShizukuReady(): Boolean {
        return Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }

    private fun maybeRequestShizukuForEnabledFeature() {
        val featureEnabled = getSharedPreferences(FlashlightService.PREFS_NAME, MODE_PRIVATE)
            .getBoolean(FlashlightService.PREF_ENABLED, false)
        if (!featureEnabled) return
        if (!AccessibilityStatus.isVolumeButtonServiceEnabled(this)) return
        if (shizukuPermissionRequested) return
        if (Shizuku.pingBinder() &&
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            shizukuPermissionRequested = true
            Shizuku.requestPermission(SHIZUKU_PERMISSION_CODE)
        }
    }

    companion object {
        private const val SHIZUKU_PERMISSION_CODE = 100
    }
}
