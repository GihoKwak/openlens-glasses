package io.hyeok.openlens

import android.app.Application
import io.hyeok.openlens.android.data.SecurePreferences
import io.hyeok.openlens.android.data.TimelineDatabase

class OpenLensApplication : Application() {
    lateinit var prefs: SecurePreferences
        private set
    lateinit var timelineDb: TimelineDatabase
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = SecurePreferences(this)
        timelineDb = TimelineDatabase(this)
    }

    companion object {
        lateinit var instance: OpenLensApplication
            private set
    }
}
