package io.hyeok.openlens.android.service

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.core.content.ContextCompat

/**
 * Invisible one-shot activity. A foreground service that was started from the background (the
 * glasses appeared while the app was closed) is not allowed the microphone, so the phone
 * microphone used during live vision would only record silence while the screen is off. Android
 * lets the app of an associated companion device open an activity in response to something the
 * user did on that device; a start command sent from that activity lets the running service add
 * the `microphone` foreground-service type. Nothing is drawn and the activity ends at once.
 */
class MicGrantActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching {
            ContextCompat.startForegroundService(
                this,
                Intent(this, GlassSessionService::class.java).setAction(GlassSessionService.ACTION_REFRESH_CONFIG),
            )
        }
        finish()
    }
}
