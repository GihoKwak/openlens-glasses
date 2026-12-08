package io.hyeok.openlens.android.service

import android.annotation.SuppressLint
import android.app.Activity
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import io.hyeok.openlens.core.protocol.BleUuids
import java.util.UUID

/**
 * Registers the glasses with Android's CompanionDeviceManager so the OS wakes
 * GlassCompanionService automatically when the glasses power on (zero idle battery).
 */
@SuppressLint("MissingPermission")
class CompanionAssociator(private val context: Context) {

    private val cdm: CompanionDeviceManager? =
        context.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager

    fun requestAssociation(
        activity: Activity,
        onIntentSenderReady: (IntentSender) -> Unit,
        onAssociated: (mac: String) -> Unit,
        onError: (String) -> Unit,
    ) {
        val manager = cdm
        if (manager == null) {
            onError("이 기기는 CompanionDeviceManager를 지원하지 않습니다.")
            return
        }
        val filter = BluetoothLeDeviceFilter.Builder()
            .setScanFilter(
                android.bluetooth.le.ScanFilter.Builder()
                    .setServiceUuid(ParcelUuid(UUID.fromString(BleUuids.CONTROL_SERVICE)))
                    .build()
            )
            .build()

        val request = AssociationRequest.Builder()
            .addDeviceFilter(filter)
            .setSingleDevice(false)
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

    fun startObserving(mac: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val manager = cdm ?: return
        runCatching {
            @Suppress("DEPRECATION")
            manager.startObservingDevicePresence(mac.uppercase())
            Log.i(TAG, "Observing CDM presence for $mac")
        }.onFailure {
            Log.w(TAG, "startObservingDevicePresence failed: ${it.message}")
        }
    }

    companion object {
        private const val TAG = "CompanionAssociator"
    }
}
