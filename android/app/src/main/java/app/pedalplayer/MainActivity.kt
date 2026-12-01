package app.pedalplayer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.os.Build
import android.provider.Settings
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.pedalplayer.ui.PlayerScreen
import app.pedalplayer.ui.ScreenActions

/**
 * The only screen. It forwards every key event to [PedalInput] before the view
 * hierarchy sees it, keeps the screen on, watches for the pedal connecting and
 * disconnecting, and switches show mode on and off.
 */
class MainActivity : ComponentActivity() {
    private val app get() = application as PedalPlayerApp
    private lateinit var inputManager: InputManager

    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refreshKeyboards()
        override fun onInputDeviceRemoved(deviceId: Int) = refreshKeyboards()
        override fun onInputDeviceChanged(deviceId: Int) = refreshKeyboards()
    }

    private val pickAudio = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        app.engine.importTracks(uris)
    }
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let { app.engine.importFolder(it) }
    }
    private val createBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let { app.engine.exportBackup(it) }
    }
    private val pickBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { app.engine.importBackup(it) }
    }
    private var showRestored = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The pedal only reaches a visible app, so the screen must never turn off by itself.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // If the phone is locked but the screen is on, the player stays visible and keeps getting keys.
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        startForegroundService(Intent(this, PlaybackService::class.java))
        // Notifications (the quiet "running" notice) and "Nearby devices" (pedal reconnect, see PedalLink).
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 1)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (app.state.showMode) {
                    Toast.makeText(this@MainActivity, tr("Leave show mode first", "Zuerst den Show-Modus beenden"), Toast.LENGTH_SHORT).show()
                } else {
                    moveTaskToBack(true) // keep the player alive instead of closing it
                }
            }
        })

        inputManager = getSystemService(InputManager::class.java)
        inputManager.registerInputDeviceListener(deviceListener, null)
        refreshKeyboards()

        // Nothing on screen may take keyboard focus. Otherwise Android uses the first key
        // pressed after a screen touch only to leave "touch mode" and give a button the focus,
        // and that key never reaches dispatchKeyEvent (found in the emulator, 2026-11-28).
        // With no focusable view the pedal key always arrives. Taps still work as usual.
        (window.decorView as ViewGroup).descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS

        setContent {
            PlayerScreen(
                engine = app.engine,
                state = app.state,
                input = app.input,
                actions = ScreenActions(
                    toggleShowMode = { setShowMode(!app.state.showMode) },
                    importFiles = { pickAudio.launch(arrayOf("audio/*")) },
                    importFolder = { pickFolder.launch(null) },
                    backup = { createBackup.launch("PedalPlayer-backup.zip") },
                    restore = { pickBackup.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                    batterySettings = { openBatterySettings() },
                    bluetoothPermission = { requestBluetoothPermission() },
                    openMusicApp = {
                        if (!app.engine.remote.openMusicApp()) {
                            Toast.makeText(this, tr("Spotify is not installed.", "Spotify ist nicht installiert."), Toast.LENGTH_LONG).show()
                        }
                    },
                    bluetoothSettings = { openBluetoothSettings() },
                    quit = ::quit,
                ),
            )
        }
    }

    override fun onResume() {
        super.onResume()
        // Also after a return from the app settings, where "Nearby devices" may have been allowed.
        app.link.update()
        app.engine.remote.restoreIfPending() // a volume left low by an interrupted fade
        // After a restart (also after a crash) the player comes back in show mode if it was in show mode.
        if (!showRestored) {
            showRestored = true
            if (app.state.wasShowMode()) setShowMode(true)
        }
    }

    private fun openBatterySettings() {
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (e: Exception) {
            app.state.showError(tr("The battery settings could not be opened: ${e.message}", "Die Akku-Einstellungen konnten nicht geöffnet werden: ${e.message}"), e)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        app.link.update() // starts the reconnect request once "Nearby devices" is allowed
    }

    /** Asks again for "Nearby devices" (button in the pre-show check). */
    private fun requestBluetoothPermission() {
        if (Build.VERSION.SDK_INT < 31) return
        if (shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT) ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 2)
        } else {
            // Android asks at most twice; after that the permission is only reachable in the app settings.
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)))
            } catch (e: Exception) {
                requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 2)
            }
        }
    }

    private fun openBluetoothSettings() {
        try {
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        } catch (e: Exception) {
            app.state.showError(tr("The Bluetooth settings could not be opened: ${e.message}", "Die Bluetooth-Einstellungen konnten nicht geöffnet werden: ${e.message}"), e)
        }
    }

    override fun onDestroy() {
        inputManager.unregisterInputDeviceListener(deviceListener)
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        app.input.handle(event) || super.dispatchKeyEvent(event)

    /**
     * InputDevice.isExternal() exists from Android 14 (API 34). On older versions a keyboard counts as
     * external when it is not one of the built-in devices of the phone (those have no vendor id).
     */
    private fun isExternalDevice(d: InputDevice): Boolean =
        if (Build.VERSION.SDK_INT >= 34) d.isExternal else d.vendorId != 0 || d.name.contains("bluetooth", ignoreCase = true)

    private fun refreshKeyboards() {
        val names = inputManager.inputDeviceIds.toList()
            .mapNotNull { InputDevice.getDevice(it) }
            .filter { !it.isVirtual && isExternalDevice(it) && it.supportsSource(InputDevice.SOURCE_KEYBOARD) }
            .map { it.name }
            .distinct()
        val state = app.state
        if (names == state.keyboards) return
        if (names.isEmpty() && state.keyboards.isNotEmpty()) {
            state.log("pedal disconnected: ${state.keyboards.joinToString()}")
            state.pedalLostAt = android.os.SystemClock.elapsedRealtime()
            if (state.showMode) state.pedalLost = true
        }
        if (names.isNotEmpty() && state.keyboards.isEmpty()) {
            state.log("pedal connected: ${names.joinToString()}")
            if (state.pedalLostAt > 0) {
                val gone = (android.os.SystemClock.elapsedRealtime() - state.pedalLostAt) / 1000
                state.flash(tr("Pedal connected again (after $gone s)", "Pedal wieder verbunden (nach $gone s)"))
            }
            state.pedalLostAt = 0L
        }
        if (names.isNotEmpty()) state.pedalLost = false
        state.keyboards = names
        state.rememberPedals(names)
        app.link.update()
    }

    private fun setShowMode(on: Boolean) {
        app.state.showMode = on
        app.state.saveShowMode(on)
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        if (on) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
            // Screen pinning: Android asks once for confirmation; afterwards no other app can come to the front.
            try {
                startLockTask()
            } catch (e: Exception) {
                app.state.log("screen pinning not available: ${e.message}")
            }
        } else {
            bars.show(WindowInsetsCompat.Type.systemBars())
            try {
                stopLockTask()
            } catch (_: Exception) {
            }
            app.state.pedalLost = false
        }
    }

    private fun quit() {
        app.engine.stopAll()
        stopService(Intent(this, PlaybackService::class.java))
        finishAndRemoveTask()
    }
}
