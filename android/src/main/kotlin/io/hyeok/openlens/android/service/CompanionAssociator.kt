package io.hyeok.openlens.android.service

import android.annotation.SuppressLint
import android.app.Activity
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.os.Build
import android.util.Log
import java.util.regex.Pattern

/**
 * Registers the glasses with Android's CompanionDeviceManager so the OS wakes
 * GlassCompanionService automatically when they power on (zero idle battery).
 *
 * The glasses pair as a Bluetooth Classic (DUAL) audio device and, once connected,
 * do not keep broadcasting the BLE control-service UUID. Filtering the association
 * chooser by that advertised UUID therefore hides them entirely, so we match the
 * already-bonded device by its MAC address (or, as a fallback, its advertised name).
 */
@SuppressLint("MissingPermission")
class CompanionAssociator(private val context: Context) {

    private val cdm: CompanionDeviceManager? =
        context.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager

    /** True once this package already holds a CDM association for [mac] (any case). */
    fun isAssociated(mac: String): Boolean {
        val manager = cdm ?: return false
        if (mac.isBlank()) return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.myAssociations.any { it.deviceMacAddress?.toString().equals(mac, ignoreCase = true) }
            } else {
                @Suppress("DEPRECATION")
                manager.associations.any { it.equals(mac, ignoreCase = true) }
            }
        }.getOrDefault(false)
    }

    /**
     * Opens the OS association chooser for the paired glasses.
     * @param savedMac the bonded device MAC (preferred, exact match); may be blank.
     * @param savedName the bonded device name, used to build a name pattern when no MAC is known.
     */
    fun requestAssociation(
        activity: Activity,
        savedMac: String,
        savedName: String,
        onIntentSenderReady: (IntentSender) -> Unit,
        onAssociated: (mac: String) -> Unit,
        onError: (String) -> Unit,
    ) {
        val manager = cdm
        if (manager == null) {
            onError("이 기기는 CompanionDeviceManager를 지원하지 않습니다.")
            return
        }

        val filterBuilder = BluetoothDeviceFilter.Builder()
        when {
            savedMac.isNotBlank() -> filterBuilder.setAddress(savedMac.uppercase())
            savedName.isNotBlank() -> filterBuilder.setNamePattern(Pattern.compile(Pattern.quote(savedName)))
        }

        val request = AssociationRequest.Builder()
            .addDeviceFilter(filterBuilder.build())
            .setSingleDevice(savedMac.isNotBlank())
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            manager.associate(
                request,
                activity.mainExecutor,
                object : CompanionDeviceManager.Callback() {
                    override fun onAssociationPending(intentSender: IntentSender) {
                        onIntentSenderReady(intentSender)
                    }

                    override fun onAssociationCreated(associationInfo: AssociationInfo) {
                        val mac = associationInfo.deviceMacAddress?.toString()?.uppercase().orEmpty()
                        if (mac.isNotEmpty()) {
                            startObserving(mac)
                            onAssociated(mac)
                        } else {
                            onError("등록된 기기의 MAC 주소를 읽지 못했습니다.")
                        }
                    }

                    override fun onFailure(error: CharSequence?) {
                        onError(error?.toString() ?: "컴패니언 기기 등록 실패")
                    }
                }
            )
        } else {
            @Suppress("DEPRECATION")
            manager.associate(
                request,
                object : CompanionDeviceManager.Callback() {
                    override fun onDeviceFound(chooserLauncher: IntentSender) {
                        onIntentSenderReady(chooserLauncher)
                    }

                    override fun onFailure(error: CharSequence?) {
                        onError(error?.toString() ?: "컴패니언 기기 등록 실패")
                    }
                },
                null
            )
        }
    }

    /**
     * Asks the OS to watch for this device's presence. Requires an existing association,
     * so it is only meaningful after [requestAssociation] succeeds.
     * @return true if the OS accepted the request.
     */
    fun startObserving(mac: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val manager = cdm ?: return false
        if (mac.isBlank()) return false
        if (!isAssociated(mac)) {
            Log.w(TAG, "startObserving skipped: no CDM association for $mac")
            return false
        }
        return runCatching {
            @Suppress("DEPRECATION")
            manager.startObservingDevicePresence(mac.uppercase())
            Log.i(TAG, "Observing CDM presence for $mac")
            true
        }.getOrElse {
            Log.w(TAG, "startObservingDevicePresence failed: ${it.message}")
            false
        }
    }

    companion object {
        private const val TAG = "CompanionAssociator"
    }
}
