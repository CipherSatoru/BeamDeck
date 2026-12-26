package com.beamdeck.app

import android.app.Application
import com.beamdeck.app.core.PrefsStore

class BeamDeckApp : Application() {
    lateinit var prefs: PrefsStore
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = PrefsStore(this)
    }

    companion object {
        @Volatile
        lateinit var instance: BeamDeckApp
            private set
    }
}
