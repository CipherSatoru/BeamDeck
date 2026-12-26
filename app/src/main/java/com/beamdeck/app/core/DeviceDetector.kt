package com.beamdeck.app.core

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class HardwareProfile(
    val uiModeTelevision: Boolean,
    val hasLeanback: Boolean,
    val hasTelevisionFeature: Boolean,
    val hasTouchscreen: Boolean,
    val hasCellularTelephony: Boolean,
    val buildCharacteristics: String,
    val widthPx: Int,
    val heightPx: Int,
    val screenWidthDp: Int,
    val manufacturer: String,
    val brand: String,
    val model: String,
    val product: String,
    val device: String,
    val board: String,
    val hardware: String,
    val fingerprint: String,
    val displayId: String,
    val extraProps: Map<String, String>
) {
    fun allDeviceStringsLower(): String = buildString {
        append(manufacturer).append(' ')
        append(brand).append(' ')
        append(model).append(' ')
        append(product).append(' ')
        append(device).append(' ')
        append(board).append(' ')
        append(hardware).append(' ')
        append(fingerprint).append(' ')
        append(displayId).append(' ')
        append(buildCharacteristics).append(' ')
        extraProps.values.forEach { append(it).append(' ') }
    }.lowercase()
}

object SystemPropReader {
    private val propKeys = listOf(
        "ro.build.characteristics",
        "ro.product.brand",
        "ro.product.manufacturer",
        "ro.product.model",
        "ro.product.vendor.brand",
        "ro.product.odm.brand",
        "ro.product.board",
        "ro.board.platform",
        "ro.hardware",
        "ro.build.product",
        "ro.build.display.id",
        "ro.customer.name",
        "ro.tv.brand"
    )

    // All inspected ro.* properties are immutable for the boot session — cache once!
    private val cachedProps: Map<String, String> by lazy {
        val map = LinkedHashMap<String, String>()
        for (key in propKeys) {
            val value = getProp(key)
            if (value.isNotEmpty()) {
                map[key] = value
            }
        }
        map
    }

    fun readAll(): Map<String, String> = cachedProps

    fun getProp(key: String): String {
        // Strategy 1: Guarded reflection on android.os.SystemProperties
        val reflected = try {
            val cls = Class.forName("android.os.SystemProperties")
            val method = cls.getMethod("get", String::class.java, String::class.java)
            (method.invoke(null, key, "") as? String).orEmpty().trim()
        } catch (_: Throwable) {
            ""
        }
        if (reflected.isNotEmpty()) return reflected

        // Strategy 2: Safe getprop subprocess with guaranteed cleanup
        var process: Process? = null
        return try {
            process = ProcessBuilder("/system/bin/getprop", key)
                .redirectErrorStream(true)
                .start()
            val finished = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                process.waitFor(250, TimeUnit.MILLISECONDS)
            } else {
                true
            }
            if (!finished) {
                ""
            } else {
                BufferedReader(InputStreamReader(process.inputStream)).use {
                    it.readLine()?.trim().orEmpty()
                }
            }
        } catch (_: Throwable) {
            ""
        } finally {
            runCatching { process?.destroy() }
        }
    }
}

object DeviceDetector {
    // Unambiguous TV / Smart TV OEM board tokens (avoids phone false positives like "alps" or "atv")
    private val tvOemTokens = listOf(
        "vitron", "mstar", "cvte", "cvt_null", "cvt", "toptech", "cultraview",
        "hi3751", "hi3798", "amlogic", "realtek", "mt58", "mt96",
        "smarttv", "smart_tv", "androidtv", "android_tv",
        "tvbox", "mibox", "skyworth", "changhong", "konka",
        "hisense", "tcl", "wisdom"
    )

    fun captureProfile(context: Context): HardwareProfile {
        val pm = context.packageManager
        val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val uiModeTv = uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        val hasLeanback = pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        @Suppress("DEPRECATION")
        val hasTvFeature = pm.hasSystemFeature(PackageManager.FEATURE_TELEVISION)
        val hasTouch = pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        // Check physical cellular telephony feature directly (independent of SIM/radio power state)
        val hasTelephony = pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)

        val dm = context.resources.displayMetrics
        val config = context.resources.configuration
        val props = SystemPropReader.readAll()

        return HardwareProfile(
            uiModeTelevision = uiModeTv,
            hasLeanback = hasLeanback,
            hasTelevisionFeature = hasTvFeature,
            hasTouchscreen = hasTouch,
            hasCellularTelephony = hasTelephony,
            buildCharacteristics = props["ro.build.characteristics"].orEmpty(),
            widthPx = dm.widthPixels,
            heightPx = dm.heightPixels,
            screenWidthDp = config.screenWidthDp,
            manufacturer = Build.MANUFACTURER.orEmpty(),
            brand = Build.BRAND.orEmpty(),
            model = Build.MODEL.orEmpty(),
            product = Build.PRODUCT.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            board = Build.BOARD.orEmpty(),
            hardware = Build.HARDWARE.orEmpty(),
            fingerprint = Build.FINGERPRINT.orEmpty(),
            displayId = Build.DISPLAY.orEmpty(),
            extraProps = props
        )
    }

    /**
     * Pure deterministic check (unit-testable) for whether physical hardware is a TV / TV box.
     * Supports 32" 720p/1366x768 Vitron TVs (screenWidthDp = 640-683dp) and generic AOSP boards.
     */
    fun isPhysicalTvCandidate(profile: HardwareProfile): Boolean {
        if (profile.uiModeTelevision || profile.hasLeanback || profile.hasTelevisionFeature) {
            return true
        }
        if (!profile.hasTouchscreen) {
            return true
        }
        if (profile.buildCharacteristics.lowercase().contains("tv")) {
            return true
        }
        val allLower = profile.allDeviceStringsLower()
        val hasTvOemSignature = tvOemTokens.any { allLower.contains(it) }
        val isLandscapeTvViewport =
            profile.widthPx > profile.heightPx &&
                (profile.screenWidthDp >= 600 || profile.widthPx >= 1200)

        if (isLandscapeTvViewport && !profile.hasCellularTelephony && hasTvOemSignature) {
            return true
        }
        return false
    }

    fun isTvMode(context: Context, prefs: PrefsStore): Boolean {
        return when (prefs.deviceModeOverride) {
            DeviceModeOverride.FORCE_TV -> true
            DeviceModeOverride.FORCE_PHONE -> false
            DeviceModeOverride.AUTO -> isPhysicalTvCandidate(captureProfile(context))
        }
    }
}

object VitronDetector {
    private val autoSuiteSignatures = listOf(
        "vitron", "cvt_null", "cvte", "cultraview", "wisdom", "toptech",
        "mstar", "hi3751", "mt5862", "rtd28"
    )

    /**
     * Strict TV hardware gate (unit-testable).
     * Hard-rejects handheld phones (even if user switches UI preview to FORCE_TV).
     */
    fun isHardwareEligibleForVitron(profile: HardwareProfile): Boolean {
        if (profile.hasTouchscreen && profile.hasCellularTelephony &&
            !profile.uiModeTelevision && !profile.hasLeanback && !profile.hasTelevisionFeature &&
            !profile.buildCharacteristics.lowercase().contains("tv")
        ) {
            return false
        }
        return DeviceDetector.isPhysicalTvCandidate(profile)
    }

    /**
     * Silently auto-detects Vitron / CVTE / Wisdom Share / stripped AOSP Smart TVs
     * without requiring manual brand confirmation.
     */
    fun isAutoDetectedVitron(profile: HardwareProfile): Boolean {
        if (!isHardwareEligibleForVitron(profile)) return false
        val allLower = profile.allDeviceStringsLower()
        if (autoSuiteSignatures.any { allLower.contains(it) }) return true
        // Stripped AOSP Smart TV boards (no Google Leanback, reporting SMART_TV / Smart TV)
        if (!profile.hasLeanback && (allLower.contains("smart_tv") || allLower.contains("smart tv"))) {
            return true
        }
        return false
    }

    fun isVitronSuiteEnabled(profile: HardwareProfile, manualConfirmed: Boolean): Boolean {
        if (!isHardwareEligibleForVitron(profile)) return false
        return isAutoDetectedVitron(profile) || manualConfirmed
    }

    fun isVitronSuiteEnabled(context: Context, prefs: PrefsStore): Boolean {
        val profile = DeviceDetector.captureProfile(context)
        return isVitronSuiteEnabled(profile, prefs.vitronManualConfirmed)
    }

    fun canOfferManualVitronConfirmation(context: Context, prefs: PrefsStore): Boolean {
        val profile = DeviceDetector.captureProfile(context)
        return isHardwareEligibleForVitron(profile) && !isAutoDetectedVitron(profile)
    }
}
