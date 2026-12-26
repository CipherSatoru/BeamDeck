package com.beamdeck.app.vitron

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.beamdeck.app.tv.BeamDeckAccessibilityService
import com.beamdeck.app.tv.BeamDeckImeService

enum class VitronPermId {
    KEYBOARD_IME,
    ACCESSIBILITY_REMOTE,
    OVERLAY_DIMMER,
    INSTALL_UNKNOWN_APPS,
    MEDIA_STORAGE,
    WRITE_SYSTEM_SETTINGS,
    BATTERY_UNRESTRICTED,
    NOTIFICATIONS
}

data class VitronPermissionItem(
    val id: VitronPermId,
    val title: String,
    val subtitle: String,
    val isEssential: Boolean,
    val isGranted: Boolean,
    val supportedByRom: Boolean = true,
    val builtInWorkaround: String? = null,
    val secondaryActionLabel: String? = null,
    val guidanceHint: String? = null
)

data class ForceLaunchOutcome(
    val opened: Boolean,
    val message: String
)

/**
 * Forced Permission Rescue Engine hardened specifically for stripped Vitron / Wisdom Share / CVTE
 * Android 11 (1 GB RAM) TVs where the blue OEM Settings app hijacks `Settings.ACTION_SETTINGS`
 * and omits Accessibility, Overlay, Unknown Sources, Write Settings, and Battery screens.
 *
 * Strategy:
 * 1. Target explicit AOSP `com.android.settings` Android 11 activities & `SubSettings` fragments
 *    and `PermissionController` FIRST so we bypass the stripped blue OEM Settings wrapper.
 * 2. Probe `PackageManager` honestly so we NEVER pretend a stripped ROM menu works—instead
 *    clearly telling the user which features already work built-in without extra permissions!
 */
object VitronPermissionManager {

    fun isImeEnabled(context: Context): Boolean {
        return runCatching {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.enabledInputMethodList?.any { it.packageName == context.packageName } == true
        }.getOrDefault(false)
    }

    fun isImeSelected(context: Context): Boolean {
        return runCatching {
            val current = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.DEFAULT_INPUT_METHOD
            ).orEmpty()
            current.contains(context.packageName) ||
                current.contains(BeamDeckImeService::class.java.simpleName)
        }.getOrDefault(false)
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        if (com.beamdeck.app.tv.TvBridgeBus.activeAccessibilityInstance != null) return true
        return runCatching {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            val expected = ComponentName(context, BeamDeckAccessibilityService::class.java).flattenToString()
            val expectedShort = ComponentName(context, BeamDeckAccessibilityService::class.java).flattenToShortString()
            enabled.contains(expected, ignoreCase = true) || enabled.contains(expectedShort, ignoreCase = true)
        }.getOrDefault(false)
    }

    fun canDrawOverlaysCompat(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        } else {
            true
        }
    }

    fun isLowRamOverlayRestricted(context: Context): Boolean {
        if (canDrawOverlaysCompat(context)) return false
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && am?.isLowRamDevice == true
    }

    fun canWriteSettingsCompat(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching { Settings.System.canWrite(context) }.getOrDefault(false)
        } else {
            true
        }
    }

    fun canInstallUnknownAppsCompat(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
        } else {
            true
        }
    }

    fun isIgnoringBatteryOptimizationsCompat(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                pm?.isIgnoringBatteryOptimizations(context.packageName) == true
            }.getOrDefault(false)
        } else {
            true
        }
    }

    fun hasMediaStoragePermission(context: Context): Boolean {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> {
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            }
            else -> true
        }
    }

    fun hasNotificationsPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun buildAccessibilityCandidates(): List<Intent> = listOf(
        Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$AccessibilitySettingsActivity")),
        Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.SubSettings"))
            .putExtra(":android:show_fragment", "com.android.settings.accessibility.AccessibilitySettings"),
        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.accessibility.AccessibilityActivity")),
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    )

    private fun buildOverlayCandidates(pkgUri: Uri): List<Intent> = buildList {
        add(Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$OverlaySettingsActivity")).setData(pkgUri))
        add(Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$OverlaySettingsActivity")))
        add(Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.SubSettings"))
            .putExtra(":android:show_fragment", "com.android.settings.applications.appinfo.DrawOverlayDetails"))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            add(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri))
            add(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    private fun buildInstallUnknownCandidates(pkgUri: Uri): List<Intent> = buildList {
        add(Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$ManageExternalSourcesActivity")).setData(pkgUri))
        add(Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$ManageExternalSourcesActivity")))
        add(Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.SubSettings"))
            .putExtra(":android:show_fragment", "com.android.settings.applications.appinfo.ExternalSourcesDetails"))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            add(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri))
            add(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))
        }
    }

    private fun buildWriteSettingsCandidates(pkgUri: Uri): List<Intent> = buildList {
        add(Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$WriteSettingsActivity")).setData(pkgUri))
        add(Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$WriteSettingsActivity")))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            add(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkgUri))
            add(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS))
        }
    }

    private fun buildBatteryCandidates(pkgUri: Uri): List<Intent> = buildList {
        add(Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$HighPowerApplicationsActivity")))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            add(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri))
            add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    /**
     * Returns permissions applicable to THIS exact TV, honestly flagging items whose Settings
     * screen was physically removed by Vitron's stripped firmware and explaining built-in workarounds.
     */
    fun getAllApplicablePermissions(context: Context): List<VitronPermissionItem> {
        val list = ArrayList<VitronPermissionItem>()
        val pkgUri = Uri.parse("package:${context.packageName}")

        // ESSENTIAL 1: Phone-to-TV Typing (2-step Android IME setup: Enable first, then Switch!)
        val imeEnabled = isImeEnabled(context)
        val imeSelected = isImeSelected(context)
        val imeHint = when {
            imeSelected -> null
            imeEnabled -> "Step 2 of 2: BeamDeck Keyboard is enabled! Tap 'Switch Keyboard' and select BeamDeck TV Keyboard."
            else -> "Step 1 of 2: Turn ON 'BeamDeck TV Keyboard' in Manage Keyboards first (it only appears in the switch list after turning it on)."
        }
        list.add(
            VitronPermissionItem(
                id = VitronPermId.KEYBOARD_IME,
                title = "Phone-to-TV Typing",
                subtitle = if (!imeEnabled) {
                    "Step 1: Enable BeamDeck TV Keyboard · Step 2: Switch to it"
                } else {
                    "Lets your phone type and paste directly into YouTube, Browser, and search bars"
                },
                isEssential = true,
                isGranted = imeEnabled && imeSelected,
                supportedByRom = true,
                secondaryActionLabel = if (imeEnabled && !imeSelected) "Switch Keyboard" else null,
                guidanceHint = imeHint
            )
        )

        // ESSENTIAL 2: Storage & Media Access (runtime prompt — works on ALL Android TVs!)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            list.add(
                VitronPermissionItem(
                    id = VitronPermId.MEDIA_STORAGE,
                    title = "Storage & Media Files",
                    subtitle = "Access saved movies, downloads, and USB storage on this TV",
                    isEssential = true,
                    isGranted = hasMediaStoragePermission(context),
                    supportedByRom = true
                )
            )
        }

        // OPTIONAL 1: Remote Control Everywhere (Accessibility — often stripped on Wisdom Share 1 GB ROMs!)
        val accReady = isAccessibilityEnabled(context)
        val accSupported = accReady || VitronRomExplorer.hasAnyResolvableTarget(context, buildAccessibilityCandidates())
        val accHint = when {
            accReady -> null
            !accSupported -> "Your TV firmware removed the Accessibility menu. Volume, Media, Typing, Casting, and in-app Remote STILL work automatically! For global D-pad in other apps, see the Developer tab → Factory Menu."
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                "On Android 13+, if toggle is grayed out: open App Info -> 3-dot menu -> Allow restricted settings."
            else -> null
        }
        list.add(
            VitronPermissionItem(
                id = VitronPermId.ACCESSIBILITY_REMOTE,
                title = "Remote Control in Other Apps",
                subtitle = "Optional: lets your phone navigate menus outside BeamDeck (Volume, Typing & Casting already work without this)",
                isEssential = false,
                isGranted = accReady,
                supportedByRom = accSupported,
                builtInWorkaround = if (!accSupported) "Handled Built-In for BeamDeck, Volume, Media & Typing" else null,
                secondaryActionLabel = if (!accReady && accSupported && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) "Open App Info" else null,
                guidanceHint = accHint
            )
        )

        // OPTIONAL 2: Screen Dimmer Overlay (Android 11 1GB Go disables global overlays -> BeamDeck uses built-in dimmer!)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val overlayGranted = canDrawOverlaysCompat(context)
            val lowRamBlocked = isLowRamOverlayRestricted(context)
            val overlaySupported = !lowRamBlocked && (overlayGranted || VitronRomExplorer.hasAnyResolvableTarget(context, buildOverlayCandidates(pkgUri)))
            list.add(
                VitronPermissionItem(
                    id = VitronPermId.OVERLAY_DIMMER,
                    title = "Global Screen Dimmer Overlay",
                    subtitle = "Optional: dims other apps too (BeamDeck's built-in Night Dimmer already works in Comfort & Movie Player)",
                    isEssential = false,
                    isGranted = overlayGranted,
                    supportedByRom = overlaySupported,
                    builtInWorkaround = if (!overlaySupported) "Built-in Night Dimmer active (Android 11 1GB restricts global overlay)" else null
                )
            )
        }

        // OPTIONAL 3: Install Apps Sent from Phone
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val installGranted = canInstallUnknownAppsCompat(context)
            val installSupported = installGranted || VitronRomExplorer.hasAnyResolvableTarget(context, buildInstallUnknownCandidates(pkgUri))
            list.add(
                VitronPermissionItem(
                    id = VitronPermId.INSTALL_UNKNOWN_APPS,
                    title = "Install Apps Sent from Phone",
                    subtitle = "Lets you send an app file from your phone and install it on this TV",
                    isEssential = false,
                    isGranted = installGranted,
                    supportedByRom = installSupported,
                    builtInWorkaround = if (!installSupported) "Files still save to TV Downloads — open with TV File Manager to install" else null
                )
            )
        }

        // OPTIONAL 4: Modify System Settings
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val writeGranted = canWriteSettingsCompat(context)
            val writeSupported = writeGranted || VitronRomExplorer.hasAnyResolvableTarget(context, buildWriteSettingsCandidates(pkgUri))
            if (writeSupported || writeGranted) {
                list.add(
                    VitronPermissionItem(
                        id = VitronPermId.WRITE_SYSTEM_SETTINGS,
                        title = "Display & Sleep Controls",
                        subtitle = "Allows system sleep timeout adjustments on this TV",
                        isEssential = false,
                        isGranted = writeGranted,
                        supportedByRom = writeSupported
                    )
                )
            }
        }

        // OPTIONAL 5: Battery Optimization
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val battGranted = isIgnoringBatteryOptimizationsCompat(context)
            val battSupported = battGranted || VitronRomExplorer.hasAnyResolvableTarget(context, buildBatteryCandidates(pkgUri))
            if (battSupported || battGranted) {
                list.add(
                    VitronPermissionItem(
                        id = VitronPermId.BATTERY_UNRESTRICTED,
                        title = "Stay Ready in Background",
                        subtitle = "Stops the TV from closing BeamDeck while you watch other apps",
                        isEssential = false,
                        isGranted = battGranted,
                        supportedByRom = battSupported
                    )
                )
            }
        }

        // OPTIONAL 6: Notifications (ONLY API 33+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(
                VitronPermissionItem(
                    id = VitronPermId.NOTIFICATIONS,
                    title = "Status Alerts",
                    subtitle = "Shows a quiet notification when a phone connects or casts a video",
                    isEssential = false,
                    isGranted = hasNotificationsPermission(context),
                    supportedByRom = true
                )
            )
        }

        return list
    }

    fun showInputMethodPicker(context: Context): ForceLaunchOutcome {
        return runCatching {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showInputMethodPicker()
            ForceLaunchOutcome(true, "Opened keyboard picker — select BeamDeck TV Keyboard.")
        }.getOrElse {
            ForceLaunchOutcome(false, "Could not open keyboard picker directly. Open TV Settings → Common → Input Method.")
        }
    }

    fun openAppDetails(context: Context): ForceLaunchOutcome {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val candidates = listOf(
            Intent("android.intent.action.MANAGE_APP_PERMISSIONS").putExtra(Intent.EXTRA_PACKAGE_NAME, context.packageName),
            Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.applications.InstalledAppDetails")).setData(pkgUri),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
            Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$ManageApplicationsActivity")),
            Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
        )
        return launchFirstWorking(context, candidates, "Opened BeamDeck App Permissions / Info.")
    }

    /**
     * Multi-Strategy Force-Prompt Cascade bypassing Vitron's stripped blue Settings app.
     * NEVER silently dumps the user into generic `ACTION_SETTINGS` when the target menu is missing.
     */
    fun forceRequestPermission(
        context: Context,
        id: VitronPermId,
        activity: Activity? = context as? Activity
    ): ForceLaunchOutcome {
        val pkgUri = Uri.parse("package:${context.packageName}")
        return when (id) {
            VitronPermId.KEYBOARD_IME -> {
                if (activity != null && isImeEnabled(context) && !isImeSelected(context)) {
                    showInputMethodPicker(context)
                } else {
                    // Step 1: Land directly on Manage Virtual Keyboards so user can toggle BeamDeck TV Keyboard ON
                    val intents = listOf(
                        Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$AvailableVirtualKeyboardActivity")),
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.inputmethod.KeyboardActivity")),
                        Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.system.KeyboardActivity")),
                        Intent(Settings.ACTION_INPUT_METHOD_SETTINGS),
                        Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.SubSettings"))
                            .putExtra(":android:show_fragment", "com.android.settings.inputmethod.AvailableVirtualKeyboardFragment"),
                        Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$InputMethodAndLanguageSettingsActivity")),
                        Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.LanguageSettings"))
                    )
                    val res = launchFirstWorking(
                        context,
                        intents,
                        "Turn ON 'BeamDeck TV Keyboard' under Manage Keyboards, then return and tap Switch Keyboard."
                    )
                    if (!res.opened && activity != null) showInputMethodPicker(context) else res
                }
            }

            VitronPermId.ACCESSIBILITY_REMOTE -> {
                val res = launchFirstWorking(
                    context,
                    buildAccessibilityCandidates(),
                    "Opened Accessibility — turn on BeamDeck TV Remote."
                )
                if (res.opened) res else ForceLaunchOutcome(
                    false,
                    "This TV firmware removed Accessibility Settings. Open TV Settings → Hidden System Screens, or Developer → Factory Menu (Menu → 1147)."
                )
            }

            VitronPermId.OVERLAY_DIMMER -> {
                if (isLowRamOverlayRestricted(context)) {
                    return ForceLaunchOutcome(
                        false,
                        "Android 11 (1 GB RAM) disables global overlay on this TV — BeamDeck's built-in Night Dimmer already works inside BeamDeck & Movie Player!"
                    )
                }
                val res = launchFirstWorking(
                    context,
                    buildOverlayCandidates(pkgUri),
                    "Opened Display Over Apps — allow BeamDeck."
                )
                if (res.opened) res else ForceLaunchOutcome(
                    false,
                    "This TV firmware does not expose Display Over Apps. Built-in Night Dimmer still works inside BeamDeck & Movie Player."
                )
            }

            VitronPermId.INSTALL_UNKNOWN_APPS -> {
                val res = launchFirstWorking(
                    context,
                    buildInstallUnknownCandidates(pkgUri),
                    "Opened Install Unknown Apps — allow BeamDeck."
                )
                if (res.opened) res else openAppDetails(context)
            }

            VitronPermId.MEDIA_STORAGE -> {
                if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val perms = when {
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                            Manifest.permission.READ_MEDIA_VIDEO,
                            Manifest.permission.READ_MEDIA_IMAGES,
                            Manifest.permission.READ_MEDIA_AUDIO,
                            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
                        )
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                            Manifest.permission.READ_MEDIA_VIDEO,
                            Manifest.permission.READ_MEDIA_IMAGES,
                            Manifest.permission.READ_MEDIA_AUDIO
                        )
                        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                    }
                    val ran = runCatching {
                        ActivityCompat.requestPermissions(activity, perms, 5101)
                        true
                    }.getOrDefault(false)
                    if (ran) {
                        return ForceLaunchOutcome(true, "Triggered storage permission popup.")
                    }
                }
                openAppDetails(context)
            }

            VitronPermId.WRITE_SYSTEM_SETTINGS -> {
                launchFirstWorking(
                    context,
                    buildWriteSettingsCandidates(pkgUri),
                    "Opened Modify System Settings — allow BeamDeck."
                )
            }

            VitronPermId.BATTERY_UNRESTRICTED -> {
                launchFirstWorking(
                    context,
                    buildBatteryCandidates(pkgUri),
                    "Opened Background Settings — allow unrestricted running."
                )
            }

            VitronPermId.NOTIFICATIONS -> {
                if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val ran = runCatching {
                        ActivityCompat.requestPermissions(
                            activity,
                            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                            5102
                        )
                        true
                    }.getOrDefault(false)
                    if (ran) {
                        return ForceLaunchOutcome(true, "Triggered notification permission popup.")
                    }
                }
                openAppDetails(context)
            }
        }
    }

    internal fun launchFirstWorking(
        context: Context,
        candidates: List<Intent>,
        successMessage: String
    ): ForceLaunchOutcome {
        val pm = context.packageManager
        for (rawIntent in candidates) {
            val intent = Intent(rawIntent).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val resolved = runCatching { pm.resolveActivity(intent, 0) }.getOrNull()
            if (resolved?.activityInfo != null && resolved.activityInfo.exported) {
                val launched = runCatching {
                    context.startActivity(intent)
                    true
                }.getOrDefault(false)
                if (launched) {
                    return ForceLaunchOutcome(true, successMessage)
                }
            }
        }
        return ForceLaunchOutcome(
            false,
            "This TV firmware does not have that Android settings screen. Try the TV Settings tab or the Developer tab."
        )
    }
}
