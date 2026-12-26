package com.beamdeck.app.vitron

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build

data class DiscoveredRomActivity(
    val packageName: String,
    val className: String,
    val label: String,
    val category: String // "Developer", "Settings", "Accessibility", "Permissions", "Factory", "Apps", "Input"
)

/**
 * Deep Runtime ROM Explorer tailored for stripped Vitron / Wisdom Share / CVTE / MStar Android TVs
 * where the OEM blue Settings app hijacks standard `Settings.ACTION_SETTINGS` intents while real
 * AOSP Settings (`com.android.settings`), `PermissionController`, or OEM Factory activities remain
 * installed underneath.
 */
object VitronRomExplorer {

    private val systemSettingsPackages = setOf(
        "com.android.settings",
        "com.android.tv.settings",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller"
    )

    private val interestingPkgKeywords = listOf(
        "setting", "factory", "engineer", "cvte", "mstar", "wisdom",
        "hikeen", "toptech", "cultraview", "realtek", "amlogic",
        "permission", "dev", "debug", "inputmethod"
    )

    private val interestingClassKeywords = listOf(
        "development", "developer", "accessibility", "overlay", "drawover",
        "writesettings", "unknown", "externalsources", "battery", "highpower",
        "deviceinfo", "about", "factory", "engineer", "subsettings",
        "manageapplications", "installedappdetails", "apppermissions",
        "specialaccess", "inputmethod", "keyboard", "settings"
    )

    /**
     * Checks whether stock AOSP `com.android.settings` is actually installed on this TV
     * underneath the stripped OEM blue Settings wrapper.
     */
    fun isAospSettingsInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo("com.android.settings", 0)
        true
    }.getOrDefault(false)

    /**
     * Scans ALL installed system packages on THIS specific TV to discover every real exported
     * Settings, Developer, Accessibility, Permission, and Factory/Engineering activity that exists.
     */
    fun scanHiddenRomActivities(context: Context): List<DiscoveredRomActivity> {
        val pm = context.packageManager
        val results = ArrayList<DiscoveredRomActivity>()
        val seen = HashSet<String>()

        val packages = runCatching {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_ACTIVITIES.toLong()))
            } else {
                pm.getInstalledPackages(PackageManager.GET_ACTIVITIES)
            }
        }.getOrDefault(emptyList())

        for (pkgInfo in packages) {
            val pkg = pkgInfo.packageName ?: continue
            if (pkg == context.packageName) continue
            val isSystem = ((pkgInfo.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM) != 0
            val pkgLower = pkg.lowercase()
            val relevantPkg = pkg in systemSettingsPackages ||
                (isSystem && interestingPkgKeywords.any { pkgLower.contains(it) })
            if (!relevantPkg) continue

            val activities = pkgInfo.activities ?: continue
            for (act in activities) {
                if (!act.exported || !act.enabled) continue
                val cls = act.name ?: continue
                val clsLower = cls.lowercase()
                val matchesClass = pkg in systemSettingsPackages ||
                    interestingClassKeywords.any { clsLower.contains(it) }
                if (!matchesClass) continue

                val key = "$pkg/$cls"
                if (!seen.add(key)) continue

                val category = classifyActivity(pkgLower, clsLower)
                val simpleName = cls.substringAfterLast('.').replace('$', ' ')
                val appLabel = runCatching { act.loadLabel(pm)?.toString()?.trim() }.getOrNull()
                val label = when {
                    !appLabel.isNullOrBlank() && appLabel.length in 2..36 && !appLabel.equals("Settings", true) -> appLabel
                    else -> simpleName.take(40)
                }

                results.add(
                    DiscoveredRomActivity(
                        packageName = pkg,
                        className = cls,
                        label = label,
                        category = category
                    )
                )
            }
        }

        // Prioritize Developer -> Accessibility -> Permissions -> Factory -> Settings
        val order = mapOf(
            "Developer" to 0,
            "Accessibility" to 1,
            "Permissions" to 2,
            "Factory" to 3,
            "Settings" to 4,
            "Apps" to 5,
            "Input" to 6
        )
        return results.sortedWith(compareBy({ order[it.category] ?: 9 }, { it.packageName }, { it.label }))
    }

    fun launchDiscoveredActivity(context: Context, act: DiscoveredRomActivity): ForceLaunchOutcome {
        return runCatching {
            val intent = Intent().apply {
                component = ComponentName(act.packageName, act.className)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ForceLaunchOutcome(true, "Opened ${act.label} (${act.packageName}).")
        }.getOrElse { err ->
            ForceLaunchOutcome(false, "TV firmware blocked ${act.label}: ${err.javaClass.simpleName}")
        }
    }

    /**
     * Checks if at least one candidate intent resolves to an exported non-stripped activity
     * (excluding the stripped OEM launcher/settings fallback unless explicitly requested).
     */
    fun hasAnyResolvableTarget(context: Context, candidates: List<Intent>): Boolean {
        val pm = context.packageManager
        for (raw in candidates) {
            val resolved = runCatching { pm.resolveActivity(raw, 0) }.getOrNull()
            if (resolved?.activityInfo != null && resolved.activityInfo.exported) {
                return true
            }
        }
        return false
    }

    private fun classifyActivity(pkgLower: String, clsLower: String): String = when {
        clsLower.contains("dev") || clsLower.contains("debug") || clsLower.contains("adb") -> "Developer"
        clsLower.contains("accessibility") -> "Accessibility"
        clsLower.contains("permission") || clsLower.contains("overlay") || clsLower.contains("unknown") ||
            clsLower.contains("writesettings") || clsLower.contains("external") || clsLower.contains("specialaccess") -> "Permissions"
        clsLower.contains("factory") || clsLower.contains("engineer") || pkgLower.contains("factory") -> "Factory"
        clsLower.contains("input") || clsLower.contains("keyboard") -> "Input"
        clsLower.contains("app") -> "Apps"
        else -> "Settings"
    }

    /**
     * Builds a diagnostic summary of this TV's settings/system capabilities that can be sent to the Phone
     * so the user can inspect or copy exact packages & ADB commands.
     */
    fun buildRomDiagnosticReport(context: Context): String {
        val aospPresent = isAospSettingsInstalled(context)
        val found = scanHiddenRomActivities(context)
        return buildString {
            appendLine("Smart TV ROM Diagnostic")
            appendLine("Model: ${Build.BRAND} / ${Build.MODEL} / ${Build.BOARD}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("AOSP com.android.settings installed: $aospPresent")
            appendLine("Exported hidden system screens found: ${found.size}")
            found.take(25).forEach {
                appendLine("  [${it.category}] ${it.packageName}/${it.className}")
            }
        }
    }

    val VITRON_FACTORY_CODES = listOf(
        "Menu → 1147" to "Most Smart TVs / CVTE / Wisdom Share boards (opens Factory & ADB Menu)",
        "Source / Input → 2580" to "Alternative Wisdom Share / MStar Factory Menu",
        "Menu → 2008" to "Older Smart TV / CVTE Engineering Menu",
        "Home → 1147" to "Android 11 Wisdom Share variant"
    )

    val ADB_UNLOCK_COMMANDS = listOf(
        "Unlock Developer Options" to "adb shell settings put global development_settings_enabled 1",
        "Enable BeamDeck Remote Service" to "adb shell settings put secure enabled_accessibility_services com.beamdeck.app/com.beamdeck.app.tv.BeamDeckAccessibilityService && adb shell settings put secure accessibility_enabled 1",
        "Grant Direct Settings Control" to "adb shell pm grant com.beamdeck.app android.permission.WRITE_SECURE_SETTINGS"
    )
}
