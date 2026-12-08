package io.hyeok.openlens.android.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import io.hyeok.openlens.android.data.SecurePreferences

/**
 * Zero-battery OS presence observer (Android 12+ / API 31+ CompanionDeviceManager).
 * Keeps the app completely asleep when glasses are powered off; wakes GlassSessionService
 * automatically the moment the paired glasses appear, and shuts it down when powered off.
 */
@SuppressLint("NewApi")
class GlassCompanionService : CompanionDeviceService() {

    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        val mac = associationInfo.deviceMacAddress?.toString()?.uppercase() ?: return
        Log.i(TAG, "CDM device appeared: $mac")
        val prefs = SecurePreferences(this)
        if (!prefs.autoWakeOnConnect) return
        GlassSessionService.startForDevice(this, mac)
    }

    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        val mac = associationInfo.deviceMacAddress?.toString()?.uppercase() ?: return
        Log.i(TAG, "CDM device disappeared: $mac")
        GlassSessionService.stopIfDevice(this, mac)
    }

    @Deprecated("API 31-32 callback")
    override fun onDeviceAppeared(address: String) {
        Log.i(TAG, "CDM device appeared (legacy): $address")
        val prefs = SecurePreferences(this)
        if (!prefs.autoWakeOnConnect) return
        GlassSessionService.startForDevice(this, address.uppercase())
    }

    @Deprecated("API 31-32 callback")
    override fun onDeviceDisappeared(address: String) {
        Log.i(TAG, "CDM device disappeared (legacy): $address")
        GlassSessionService.stopIfDevice(this, address.uppercase())
    }

    companion object {
        private const val TAG = "GlassCompanionService"
    }
}

/**
 * Secondary auto-wake receiver triggered by Bluetooth Classic ACL connect/disconnect
 * (works even before CompanionDeviceManager association is completed).
 */
class BluetoothAutoWakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = SecurePreferences(context)
        val savedMac = prefs.savedDeviceMac.uppercase()
        if (!prefs.autoWakeOnConnect || savedMac.isBlank()) return

        val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
        val mac = device?.address?.uppercase() ?: return
        if (mac != savedMac) return

        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                Log.i("BluetoothAutoWake", "Saved glasses ACL connected: $mac")
                GlassSessionService.startForDevice(context, mac)
            }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                Log.i("BluetoothAutoWake", "Saved glasses ACL disconnected: $mac")
                GlassSessionService.stopIfDevice(context, mac)
            }
        }
    }
}
