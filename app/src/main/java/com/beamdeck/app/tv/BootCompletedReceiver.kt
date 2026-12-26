package com.beamdeck.app.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.beamdeck.app.core.DeviceDetector
import com.beamdeck.app.core.PrefsStore

/**
 * Optionally starts TvCompanionService automatically when a TV boots or wakes from fast standby,
 * safely guarded against Android 12+ background FGS restrictions.
 */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON" &&
            action != "com.htc.intent.action.QUICKBOOT_POWERON"
        ) {
            return
        }
        runCatching {
            val prefs = PrefsStore(context)
            if (prefs.autoStartOnBoot && DeviceDetector.isTvMode(context, prefs)) {
                TvCompanionService.start(context)
            }
        }
    }
}
