package com.beamdeck.app.vitron

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import com.beamdeck.app.core.PrefsStore
import com.beamdeck.app.core.VitronDetector

data class DevOptionsStatus(
    val developerOptionsEnabled: Boolean,
    val adbDebuggingEnabled: Boolean,
    val hasWriteSecureSettings: Boolean,
    val aospSettingsInstalled: Boolean,
    val discoveredDevActivities: List<DiscoveredRomActivity>,
    val discoveredFactoryActivities: List<DiscoveredRomActivity>
)

/**
 * Hidden Developer Options Unlocker & Launcher — EXCLUSIVELY enabled on Vitron TVs.
 * Targets Android 11 AOSP `DevelopmentSettingsDashboardActivity`, `SubSettings` fragments,
 * `MyDeviceInfoActivity`, and dynamically discovered ROM / Factory activities — bypassing
 * Wisdom Share's stripped blue System Info screen.
 */
object VitronDevOptionsUnlocker {

    fun inspectStatus(context: Context, prefs: PrefsStore): DevOptionsStatus {
        if (!VitronDetector.isVitronSuiteEnabled(context, prefs)) {
            return DevOptionsStatus(false, false, false, false, emptyList(), emptyList())
        }
        val devEnabled = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        }.getOrDefault(false)

        val adbEnabled = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
        }.getOrDefault(false)

        val hasSecure = context.checkCallingOrSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

        val allScanned = VitronRomExplorer.scanHiddenRomActivities(context)
        val devActs = allScanned.filter { it.category == "Developer" }
        val factoryActs = allScanned.filter { it.category == "Factory" }

        return DevOptionsStatus(
            developerOptionsEnabled = devEnabled,
            adbDebuggingEnabled = adbEnabled,
            hasWriteSecureSettings = hasSecure,
            aospSettingsInstalled = VitronRomExplorer.isAospSettingsInstalled(context),
            discoveredDevActivities = devActs,
            discoveredFactoryActivities = factoryActs
        )
    }

    fun openHiddenDeveloperOptions(context: Context, prefs: PrefsStore): ForceLaunchOutcome {
        if (!VitronDetector.isVitronSuiteEnabled(context, prefs)) {
            return ForceLaunchOutcome(false, "Developer Options Unlocker is available only on Smart TVs.")
        }

        val status = inspectStatus(context, prefs)
        val candidates = buildList {
            // Android 10-14 real AOSP Developer Options activity FIRST (bypasses stripped OEM Settings!)
            add(Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$DevelopmentSettingsDashboardActivity")))
            add(
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.SubSettings"))
                    .putExtra(":android:show_fragment", "com.android.settings.development.DevelopmentSettingsDashboardFragment")
            )
            add(Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$DevelopmentSettingsActivity")))
            add(Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.DevelopmentSettings")))
            add(
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.SubSettings"))
                    .putExtra(":android:show_fragment", "com.android.settings.DevelopmentSettings")
            )
            add(Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.system.development.DevelopmentActivity")))
            add(Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.development.DevelopmentActivity")))
            add(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            status.discoveredDevActivities.forEach { act ->
                add(Intent().setComponent(ComponentName(act.packageName, act.className)))
            }
        }

        val outcome = VitronPermissionManager.launchFirstWorking(
            context,
            candidates,
            if (status.developerOptionsEnabled) {
                "Opened Hidden Android Developer Options."
            } else {
                "Opened Developer screen. If it closed right away, use Step 1 (About TV → Build 7×) or the TV Factory Menu code (Menu → 1147) below."
            }
        )
        return if (outcome.opened) outcome else ForceLaunchOutcome(
            false,
            "This TV firmware removed Android's Developer Options UI. Use your TV remote's Factory Menu code (Menu → 1147 or Source → 2580) to turn on ADB, or check Hidden ROM Screens below."
        )
    }

    /**
     * Explicitly targets AOSP `com.android.settings` About / MyDeviceInfo FIRST so we bypass
     * Wisdom Share's stripped blue `System Info` screen (which has no Build Number to tap!).
     */
    fun openBuildNumberAboutScreen(context: Context, prefs: PrefsStore): ForceLaunchOutcome {
        if (!VitronDetector.isVitronSuiteEnabled(context, prefs)) {
            return ForceLaunchOutcome(false, "Available only on Smart TVs.")
        }
        val candidates = listOf(
            Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$MyDeviceInfoActivity")),
            Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.SubSettings"))
                .putExtra(":android:show_fragment", "com.android.settings.deviceinfo.aboutphone.MyDeviceInfoFragment"),
            Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.DeviceInfoSettings")),
            Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$DeviceInfoSettingsActivity")),
            Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.about.AboutActivity")),
            Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
        )
        val outcome = VitronPermissionManager.launchFirstWorking(
            context,
            candidates,
            "Opened Android About TV — scroll to Build Number and press OK 7 times, then come back here."
        )
        return if (outcome.opened) outcome else ForceLaunchOutcome(
            false,
            "No About TV / Build Number screen exists in this TV firmware. Use TV Remote Factory Menu (Menu → 1147) to enable ADB Debugging."
        )
    }

    fun setDirectDeveloperMode(context: Context, prefs: PrefsStore, enable: Boolean): ForceLaunchOutcome {
        if (!VitronDetector.isVitronSuiteEnabled(context, prefs)) {
            return ForceLaunchOutcome(false, "Available only on Smart TVs.")
        }
        return try {
            val value = if (enable) 1 else 0
            Settings.Global.putInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, value)
            if (enable) {
                runCatching {
                    Settings.Global.putInt(context.contentResolver, Settings.Global.ADB_ENABLED, 1)
                }
            }
            ForceLaunchOutcome(
                true,
                if (enable) "Developer Options & ADB enabled directly on this TV!" else "Developer Options disabled."
            )
        } catch (_: SecurityException) {
            ForceLaunchOutcome(
                false,
                "Direct toggle requires one-time ADB permission (see Advanced ADB section below)."
            )
        } catch (t: Throwable) {
            ForceLaunchOutcome(false, "Could not modify developer flag: ${t.localizedMessage ?: "blocked by ROM"}")
        }
    }

    const val ADB_GRANT_COMMAND =
        "adb shell pm grant com.beamdeck.app android.permission.WRITE_SECURE_SETTINGS"
}
