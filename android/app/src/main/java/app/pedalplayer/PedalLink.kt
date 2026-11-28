package app.pedalplayer

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Helps the pedal (a Bluetooth LE keyboard, for example the M-VAVE Chocolate in a keyboard mode)
 * to reconnect by itself after its Bluetooth link dropped.
 *
 * How: for every paired Bluetooth device that is a known pedal, the player keeps one Bluetooth LE
 * connection request open in "auto connect" mode (BluetoothDevice.connectGatt with autoConnect =
 * true). Android then reconnects the device as soon as it is reachable again, without a scan
 * started by the app, and the keyboard part of the pedal (HID, "human interface device") comes
 * back with the link. After every loss of the link the request is renewed (BluetoothGatt.connect).
 * The app reads and writes nothing on the pedal; it only holds the link request.
 *
 * Limits (state 2026-11-28):
 * - An app cannot force the keyboard connection itself; that needs a system permission. If the
 *   pedal is switched off, asleep, out of battery or out of range, nothing reconnects until it is
 *   back. The player then shows a red banner, and the on-screen buttons keep working.
 * - A pedal that uses classic Bluetooth instead of Bluetooth LE is not covered.
 * - It needs the "Nearby devices" permission (BLUETOOTH_CONNECT, Android 12 and later).
 *
 * Effect on playback: none of this runs on the audio path. While the pedal is connected there is
 * no extra radio traffic; while it is missing, the Bluetooth chip listens for it at a low duty
 * cycle, as it does for any paired device that reconnects by itself.
 *
 * A pedal is "known" when the player has seen it as a keyboard once ([AppState.knownPedals]) or
 * when its name contains "chocolate", "m-vave" or "footctrl".
 */
@SuppressLint("MissingPermission") // every call is guarded by hasPermission()
class PedalLink(private val context: Context, private val state: AppState) {
    private val main = Handler(Looper.getMainLooper())
    private val gatts = HashMap<String, BluetoothGatt>() // device address -> open link request
    private val adapter: BluetoothAdapter? get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    fun hasPermission(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> {
                    state.bluetoothOn = true
                    state.log("Bluetooth switched on")
                    closeAll()
                    main.postDelayed({ update() }, 1500)
                }
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    if (state.bluetoothOn) state.log("Bluetooth switched off")
                    state.bluetoothOn = false
                    closeAll()
                }
            }
        }
    }

    init {
        state.bluetoothOn = adapter?.isEnabled == true
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(btStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(btStateReceiver, filter)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            main.post { onLinkState(gatt, status, newState) }
        }
    }

    private fun onLinkState(gatt: BluetoothGatt, status: Int, newState: Int) {
        val address = gatt.device.address
        if (gatts[address] !== gatt) return // closed in the meantime
        val name = nameOf(gatt.device)
        when (newState) {
            BluetoothProfile.STATE_CONNECTED -> state.log("pedal link: Bluetooth link to \"$name\" is up")
            BluetoothProfile.STATE_DISCONNECTED -> {
                state.log("pedal link: Bluetooth link to \"$name\" lost (status $status); waiting for it to come back")
                // Renew the request after a short pause; connect() on an auto-connect request waits
                // in the background until the device is reachable.
                main.postDelayed({
                    if (gatts[address] === gatt) {
                        try {
                            gatt.connect()
                        } catch (e: Exception) {
                            state.log("pedal link: renewing the request failed: ${e.message}")
                        }
                    }
                }, 1000)
            }
        }
        refreshStatus()
    }

    /** Called at start, when keyboards come or go, and when the setting or the permission changes. */
    fun update() {
        try {
            doUpdate()
        } catch (t: Throwable) {
            // Bluetooth trouble must never reach the player.
            state.log("pedal link: ${t.javaClass.simpleName}: ${t.message}")
        }
        refreshStatus()
    }

    private fun doUpdate() {
        if (!state.settings.autoReconnect || !hasPermission()) {
            closeAll()
            return
        }
        val a = adapter ?: return
        if (!a.isEnabled) return
        val known = state.knownPedals.map { it.lowercase() }.toSet()
        for (dev in a.bondedDevices.orEmpty()) {
            val name = nameOf(dev)
            val lower = name.lowercase()
            val isPedal = lower in known || HINTS.any { it in lower }
            if (!isPedal || dev.type == BluetoothDevice.DEVICE_TYPE_CLASSIC) continue
            if (gatts.containsKey(dev.address)) continue
            val gatt = dev.connectGatt(context, /* autoConnect = */ true, callback, BluetoothDevice.TRANSPORT_LE) ?: continue
            gatts[dev.address] = gatt
            state.log("pedal link: keeps an automatic reconnect request open for \"$name\"")
        }
    }

    private fun closeAll() {
        for (g in gatts.values) {
            try {
                g.close()
            } catch (_: Exception) {
            }
        }
        gatts.clear()
        refreshStatus()
    }

    private fun refreshStatus() {
        state.reconnectWatching = gatts.values.map { nameOf(it.device) }
    }

    private fun nameOf(dev: BluetoothDevice): String = try {
        dev.name ?: dev.address
    } catch (_: SecurityException) {
        "?"
    }

    companion object {
        private val HINTS = listOf("chocolate", "m-vave", "footctrl")
    }
}
