package com.beamdeck.app.vitron

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import com.beamdeck.app.net.TvAppInfo
import com.beamdeck.app.tv.TvBridgeBus

data class HiddenSettingShortcut(
    val id: String,
    val title: String,
    val subtitle: String,
    val intents: List<Intent>
)

data class SystemHealthSnapshot(
    val totalRamMb: Long,
    val freeRamMb: Long,
    val totalStorageGb: Float,
    val freeStorageGb: Float,
    val isLowRamDevice: Boolean,
    val androidVersion: String,
    val apiLevel: Int,
    val primaryAbi: String,
    val screenRes: String
)

/**
 * Provides all missing Android TV system features for stripped-down Vitron TV ROMs:
 * - Hidden Full Android Settings Hub
 * - Universal App Launcher (shows BOTH Leanback TV apps AND hidden sideloaded phone apps!)
 * - Live RAM / Storage / Hardware Health Monitor
 * - Safe Non-Blocking Night Dimmer & Warm Filter Overlay
 */
object VitronSystemHub {

    fun getHiddenSettingsShortcuts(): List<HiddenSettingShortcut> = listOf(
        HiddenSettingShortcut(
            id = "full_settings",
            title = "Hidden Full Android Settings",
            subtitle = "Bypasses the stripped TV menu to open real AOSP Android Settings",
            intents = listOf(
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings")),
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.homepage.SettingsHomepageActivity")),
                Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.MainSettings")),
                Intent(Settings.ACTION_SETTINGS)
            )
        ),
        HiddenSettingShortcut(
            id = "wifi",
            title = "Wi-Fi & Internet",
            subtitle = "Connect networks, forget passwords, check IP",
            intents = listOf(
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$WifiSettingsActivity")),
                Intent(Settings.ACTION_WIFI_SETTINGS),
                Intent(Settings.ACTION_WIRELESS_SETTINGS)
            )
        ),
        HiddenSettingShortcut(
            id = "bluetooth",
            title = "Bluetooth Devices",
            subtitle = "Pair headphones, speakers, or gamepads",
            intents = listOf(
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$ConnectedDeviceDashboardActivity")),
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.accessories.AddAccessoryActivity"))
            )
        ),
        HiddenSettingShortcut(
            id = "display",
            title = "Display & Picture",
            subtitle = "Resolution, brightness, screen timeout, font size",
            intents = listOf(
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$DisplaySettingsActivity")),
                Intent(Settings.ACTION_DISPLAY_SETTINGS)
            )
        ),
        HiddenSettingShortcut(
            id = "sound",
            title = "Sound & Audio Output",
            subtitle = "Volume levels, speakers, HDMI audio",
            intents = listOf(
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$SoundSettingsActivity")),
                Intent(Settings.ACTION_SOUND_SETTINGS)
            )
        ),
        HiddenSettingShortcut(
            id = "storage",
            title = "Storage & USB Drives",
            subtitle = "Check free space and clear app cache",
            intents = listOf(
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$StorageDashboardActivity")),
                Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
                Intent(Settings.ACTION_MEMORY_CARD_SETTINGS)
            )
        ),
        HiddenSettingShortcut(
            id = "apps",
            title = "Installed Apps Manager",
            subtitle = "Force stop, clear cache, or uninstall apps",
            intents = listOf(
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$ManageApplicationsActivity")),
                Intent(Settings.ACTION_APPLICATION_SETTINGS),
                Intent(Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS),
                Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
            )
        ),
        HiddenSettingShortcut(
            id = "input",
            title = "Keyboards & Language",
            subtitle = "Manage virtual keyboards and language",
            intents = listOf(
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$InputMethodAndLanguageSettingsActivity")),
                Intent(Settings.ACTION_INPUT_METHOD_SETTINGS),
                Intent(Settings.ACTION_LOCALE_SETTINGS)
            )
        ),
        HiddenSettingShortcut(
            id = "accessibility",
            title = "Accessibility",
            subtitle = "Remote services, captions, and display helpers",
            intents = listOf(
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$AccessibilitySettingsActivity")),
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.SubSettings"))
                    .putExtra(":android:show_fragment", "com.android.settings.accessibility.AccessibilitySettings"),
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            )
        ),
        HiddenSettingShortcut(
            id = "datetime",
            title = "Date & Time",
            subtitle = "Fix TV clock and timezone (prevents HTTPS errors)",
            intents = listOf(
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$DateTimeSettingsActivity")),
                Intent(Settings.ACTION_DATE_SETTINGS)
            )
        ),
        HiddenSettingShortcut(
            id = "security",
            title = "Security & Unknown Sources",
            subtitle = "Manage app install permissions",
            intents = listOf(
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$SecurityDashboardActivity")),
                Intent(Settings.ACTION_SECURITY_SETTINGS)
            )
        )
    )

    fun launchShortcut(context: Context, shortcut: HiddenSettingShortcut): ForceLaunchOutcome {
        return VitronPermissionManager.launchFirstWorking(
            context,
            shortcut.intents,
            "Opened ${shortcut.title}."
        )
    }

    /**
     * Loads ALL launchable apps (both Leanback TV apps AND sideloaded phone/tablet apps
     * that Vitron's stock home screen hides).
     */
    fun loadAllLaunchableApps(context: Context): List<TvAppInfo> {
        val pm = context.packageManager
        val byPkg = LinkedHashMap<String, TvAppInfo>()

        // 1. Leanback TV apps
        val leanbackIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        runCatching {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(leanbackIntent, 0)
        }.getOrDefault(emptyList()).forEach { ri ->
            val pkg = ri.activityInfo?.packageName ?: return@forEach
            if (pkg == context.packageName) return@forEach
            val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
            byPkg[pkg] = TvAppInfo(packageName = pkg, label = label, isLeanbackTvApp = true)
        }

        // 2. Standard Android apps (sideloaded phone apps hidden on stock TV launchers)
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        runCatching {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(launcherIntent, 0)
        }.getOrDefault(emptyList()).forEach { ri ->
            val pkg = ri.activityInfo?.packageName ?: return@forEach
            if (pkg == context.packageName) return@forEach
            if (!byPkg.containsKey(pkg)) {
                val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
                byPkg[pkg] = TvAppInfo(packageName = pkg, label = label, isLeanbackTvApp = false)
            }
        }

        return byPkg.values.sortedBy { it.label.lowercase() }
    }

    fun launchApp(context: Context, packageName: String): Boolean {
        val pm = context.packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(packageName)
            ?: pm.getLaunchIntentForPackage(packageName)
            ?: return false
        return runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun openAppInfo(context: Context, packageName: String) {
        runCatching {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    fun requestUninstallApp(context: Context, packageName: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    fun captureSystemHealth(context: Context): SystemHealthSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)

        val totalRamMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(1L)
        val freeRamMb = (memInfo.availMem / (1024L * 1024L)).coerceAtLeast(0L)

        val stat = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
        val totalStorageGb = if (stat != null) {
            (stat.blockCountLong * stat.blockSizeLong).toFloat() / (1024f * 1024f * 1024f)
        } else 0f
        val freeStorageGb = if (stat != null) {
            (stat.availableBlocksLong * stat.blockSizeLong).toFloat() / (1024f * 1024f * 1024f)
        } else 0f

        val dm = context.resources.displayMetrics
        val abi = Build.SUPPORTED_ABIS?.firstOrNull() ?: "armeabi-v7a"

        return SystemHealthSnapshot(
            totalRamMb = totalRamMb,
            freeRamMb = freeRamMb,
            totalStorageGb = totalStorageGb,
            freeStorageGb = freeStorageGb,
            isLowRamDevice = am?.isLowRamDevice == true,
            androidVersion = Build.VERSION.RELEASE.orEmpty(),
            apiLevel = Build.VERSION.SDK_INT,
            primaryAbi = abi,
            screenRes = "${dm.widthPixels}×${dm.heightPixels}"
        )
    }
}

/**
 * System-wide non-blocking Night Dimmer & Warm Filter Overlay for Vitron TVs.
 * - Strictly clamped alpha <= 0.72f so the TV screen is never rendered pitch-black/unusable.
 * - Uses FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE so D-pad and touch input pass right through.
 */
object NightDimmerController {
    private var overlayView: View? = null

    @Volatile
    var isSystemOverlayActive: Boolean = false
        private set

    fun apply(context: Context, level: Float, warmFilter: Boolean): Boolean {
        val clamped = level.coerceIn(0f, 0.72f)
        TvBridgeBus.updateState { it.copy(dimmerLevel = clamped, warmFilter = warmFilter) }

        if (clamped <= 0.01f) {
            remove(context)
            return true
        }

        if (!VitronPermissionManager.canDrawOverlaysCompat(context)) {
            isSystemOverlayActive = false
            return false
        }

        val wm = context.applicationContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return false

        val alphaInt = (clamped * 255).toInt().coerceIn(0, 185)
        val color = if (warmFilter) {
            Color.argb(alphaInt, 28, 12, 0)
        } else {
            Color.argb(alphaInt, 0, 0, 0)
        }

        return runCatching {
            val existing = overlayView
            if (existing != null) {
                existing.setBackgroundColor(color)
                isSystemOverlayActive = true
                true
            } else {
                val view = View(context.applicationContext).apply {
                    setBackgroundColor(color)
                }
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY
                }
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                )
                wm.addView(view, params)
                overlayView = view
                isSystemOverlayActive = true
                true
            }
        }.getOrElse {
            isSystemOverlayActive = false
            false
        }
    }

    fun remove(context: Context) {
        isSystemOverlayActive = false
        val view = overlayView ?: return
        overlayView = null
        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            wm?.removeViewImmediate(view)
        }
    }
}
