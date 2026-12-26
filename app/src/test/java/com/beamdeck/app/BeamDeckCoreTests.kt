package com.beamdeck.app

import com.beamdeck.app.core.DeviceDetector
import com.beamdeck.app.core.HardwareProfile
import com.beamdeck.app.core.VitronDetector
import com.beamdeck.app.net.CastMediaType
import com.beamdeck.app.net.CastPlaybackState
import com.beamdeck.app.net.HttpRangeParser
import com.beamdeck.app.net.PairingQrCodec
import com.beamdeck.app.net.PinRateLimiter
import com.beamdeck.app.net.ProtocolJson
import com.beamdeck.app.net.RangeParseResult
import com.beamdeck.app.net.TvAppInfo
import com.beamdeck.app.net.TvStatusSnapshot
import com.beamdeck.app.net.UrlSafety
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BeamDeckCoreTests {

    @Test
    fun httpRangeParser_handles40Gb4kFilesAndRfc7233EdgeCases() {
        val fortyGb = 40L * 1024L * 1024L * 1024L // 42,949,672,960 bytes (> Int.MAX_VALUE)

        // Open-ended range deep inside a 40 GB 4K MKV
        val deepSeek = HttpRangeParser.parse("bytes=25000000000-", fortyGb)
        assertEquals(RangeParseResult.Partial(25_000_000_000L, fortyGb - 1L), deepSeek)

        // Clamp END >= TOTAL to TOTAL - 1 (ExoPlayer probe on small file)
        val clamped = HttpRangeParser.parse("bytes=0-1048575", 500_000L)
        assertEquals(RangeParseResult.Partial(0L, 499_999L), clamped)

        // Suffix range
        val suffix = HttpRangeParser.parse("bytes=-1024", 10_000L)
        assertEquals(RangeParseResult.Partial(8_976L, 9_999L), suffix)

        // Multi-range safely serves first range without throwing
        val multi = HttpRangeParser.parse("bytes=0-99, 200-299", 1_000L)
        assertEquals(RangeParseResult.Partial(0L, 99L), multi)

        // Out-of-bounds returns 416 Unsatisfiable
        val oob = HttpRangeParser.parse("bytes=1000-2000", 1_000L)
        assertEquals(RangeParseResult.Unsatisfiable, oob)

        // Inverted range returns Unsatisfiable
        val inv = HttpRangeParser.parse("bytes=500-100", 1_000L)
        assertEquals(RangeParseResult.Unsatisfiable, inv)
    }

    @Test
    fun deviceAndVitronDetector_detects32Inch720pVitronAndHardBlocksPhones() {
        val vitron32 = HardwareProfile(
            uiModeTelevision = false,
            hasLeanback = false, // Old AOSP Vitron TV lacking Leanback!
            hasTelevisionFeature = false,
            hasTouchscreen = true,
            hasCellularTelephony = false,
            buildCharacteristics = "default",
            widthPx = 1280,
            heightPx = 720,
            screenWidthDp = 640, // 32" 720p xhdpi TV!
            manufacturer = "Vitron",
            brand = "VITRON",
            model = "HTC3218S",
            product = "vitron_tv",
            device = "mstar",
            board = "cvte",
            hardware = "mt5862",
            fingerprint = "Vitron/HTC3218S:9",
            displayId = "VITRON-9.0",
            extraProps = emptyMap()
        )
        assertTrue(DeviceDetector.isPhysicalTvCandidate(vitron32))
        assertTrue(VitronDetector.isAutoDetectedVitron(vitron32))
        assertTrue(VitronDetector.isVitronSuiteEnabled(vitron32, manualConfirmed = false))

        // Real CVT_NULL SMART_TV (Wisdom Share / CVTE Vitron board) MUST auto-detect silently!
        val cvtNullVitron = vitron32.copy(
            manufacturer = "CVT_NULL",
            brand = "CVT_NULL",
            model = "SMART_TV",
            product = "cvt_null",
            device = "cvt_null",
            board = "cvte",
            fingerprint = "CVT_NULL/SMART_TV:11",
            displayId = "CVTE-11"
        )
        assertTrue(DeviceDetector.isPhysicalTvCandidate(cvtNullVitron))
        assertTrue(VitronDetector.isAutoDetectedVitron(cvtNullVitron))
        assertTrue(VitronDetector.isVitronSuiteEnabled(cvtNullVitron, manualConfirmed = false))

        // Standard Sony Google/Android TV MUST NOT auto-enable stripped-TV suite unless user opts in
        val sonyAndroidTv = vitron32.copy(
            uiModeTelevision = true,
            hasLeanback = true,
            hasTelevisionFeature = true,
            manufacturer = "Sony",
            brand = "Sony",
            model = "BRAVIA 4K",
            product = "BRAVIA_ATV3",
            device = "BRAVIA",
            board = "mt5895_sony",
            hardware = "mt5895",
            fingerprint = "Sony/BRAVIA:12",
            displayId = "SONY-12"
        )
        assertTrue(DeviceDetector.isPhysicalTvCandidate(sonyAndroidTv))
        assertFalse(VitronDetector.isAutoDetectedVitron(sonyAndroidTv))
        assertFalse(VitronDetector.isVitronSuiteEnabled(sonyAndroidTv, manualConfirmed = false))
        assertTrue(VitronDetector.isVitronSuiteEnabled(sonyAndroidTv, manualConfirmed = true))

        // Handheld Phone MUST NEVER unlock Vitron Suite even if manualConfirmed is forced true!
        val phone = HardwareProfile(
            uiModeTelevision = false,
            hasLeanback = false,
            hasTelevisionFeature = false,
            hasTouchscreen = true,
            hasCellularTelephony = true,
            buildCharacteristics = "phone",
            widthPx = 1080,
            heightPx = 2400,
            screenWidthDp = 411,
            manufacturer = "Samsung",
            brand = "samsung",
            model = "SM-A546E",
            product = "a54x",
            device = "a54x",
            board = "s5e8835",
            hardware = "exynos",
            fingerprint = "samsung/a54x:14",
            displayId = "UP1A",
            extraProps = emptyMap()
        )
        assertFalse(DeviceDetector.isPhysicalTvCandidate(phone))
        assertFalse(VitronDetector.isHardwareEligibleForVitron(phone))
        assertFalse(VitronDetector.isVitronSuiteEnabled(phone, manualConfirmed = true))
    }

    @Test
    fun urlSafetyAndFilenameSanitization_blocksUnsafeSchemesAndTraversal() {
        assertTrue(UrlSafety.isSafeWebUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(UrlSafety.isSafeWebUrl("http://192.168.1.20:48723/media/tok/1"))
        assertFalse(UrlSafety.isSafeWebUrl("file:///etc/passwd"))
        assertFalse(UrlSafety.isSafeWebUrl("javascript:alert(1)"))
        assertFalse(UrlSafety.isSafeWebUrl("intent://scan/#Intent;end"))
        assertFalse(UrlSafety.isSafeWebUrl("content://com.example/secret"))

        assertEquals("https://example.com/movie.mp4", UrlSafety.normalizeWebUrl("example.com/movie.mp4"))
        assertTrue(UrlSafety.isLikelyDirectVideoUrl("http://192.168.1.5/test.mkv?token=123"))

        val clean = UrlSafety.sanitizeFileName("../../evil/my app.apk")
        assertFalse(clean.contains(".."))
        assertFalse(clean.contains("/"))
        assertEquals("my app.apk", clean)
    }

    @Test
    fun pairingQrCodec_roundTripsCleanly() {
        val encoded = PairingQrCodec.encode("192.168.1.44", 48722, "4829", "Living Room Vitron")
        val decoded = PairingQrCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals("192.168.1.44", decoded!!.ip)
        assertEquals(48722, decoded.port)
        assertEquals("4829", decoded.pin)
        assertEquals("Living Room Vitron", decoded.name)
        assertNull(PairingQrCodec.decode("https://not-beamdeck.example.com"))
    }

    @Test
    fun pinRateLimiter_locksOutAfterFiveFailures() {
        var now = 1_000L
        val limiter = PinRateLimiter(maxFailures = 5, lockoutMs = 30_000L) { now }
        repeat(4) {
            assertEquals(0, limiter.recordFailure("192.168.1.9"))
        }
        assertTrue(limiter.recordFailure("192.168.1.9") >= 29)
        assertTrue(limiter.remainingLockoutSeconds("192.168.1.9") >= 29)

        // After 31 seconds lockout expires
        now += 31_000L
        assertEquals(0, limiter.remainingLockoutSeconds("192.168.1.9"))
    }

    @Test
    fun protocolJson_roundTripsDiscoveryStatusCastAndApps() {
        val raw = ProtocolJson.buildDiscoverReply("Vitron 43", "192.168.1.8", 48722, true, "HTC43", "11")
        val tv = ProtocolJson.parseDiscoverReply(raw, "192.168.1.99")
        assertNotNull(tv)
        assertEquals("Vitron 43", tv!!.name)
        assertEquals("192.168.1.8", tv.ip)
        assertTrue(tv.isVitronTv)

        val status = TvStatusSnapshot("Vitron 43", isVitronTv = true, imeEnabled = true, imeSelected = true)
        assertEquals(status, ProtocolJson.decodeStatus(ProtocolJson.encodeStatus(status)))

        val cast = CastPlaybackState(active = true, playing = true, title = "Dune 4K", mediaType = CastMediaType.VIDEO, width = 3840, height = 2160)
        val decodedCast = ProtocolJson.decodeCastState(ProtocolJson.encodeCastState(cast))
        assertEquals("4K · Direct Wi-Fi", decodedCast.qualityBadgePlain)
        assertEquals(3840, decodedCast.width)

        val apps = listOf(TvAppInfo("com.google.android.youtube.tv", "YouTube", true))
        assertEquals(apps, ProtocolJson.decodeAppsList(ProtocolJson.encodeAppsList(apps)))
    }

    @Test
    fun googleDriveResolver_extractsIdsAndConfirmForms() {
        assertEquals(
            "1TSfZn4OhhdpgONftQ8-NjswtTqRZ7ScC",
            com.beamdeck.app.cast.GoogleDriveResolver.extractFileId(
                "https://drive.google.com/file/d/1TSfZn4OhhdpgONftQ8-NjswtTqRZ7ScC/view?usp=sharing"
            )
        )
        assertEquals(
            "1AbCdEfGhIjKlMnOpQr",
            com.beamdeck.app.cast.GoogleDriveResolver.extractFileId(
                "https://drive.google.com/open?id=1AbCdEfGhIjKlMnOpQr"
            )
        )
        assertEquals(
            "1AbCdEfGhIjKlMnOpQr",
            com.beamdeck.app.cast.GoogleDriveResolver.extractFileId(
                "https://drive.usercontent.google.com/download?id=1AbCdEfGhIjKlMnOpQr&export=download"
            )
        )
        assertNull(com.beamdeck.app.cast.GoogleDriveResolver.extractFileId("https://youtube.com/watch?v=12345678901"))

        val fakeHtml = """
            <html><head><title>Google Drive - Virus scan warning</title></head><body>
            <span class="uc-name-size"><a href="#">Interstellar_4K.mkv</a></span>
            <form id="download-form" action="https://drive.usercontent.google.com/download" method="get">
              <input type="hidden" name="id" value="1AbCdEfGhIjKlMnOpQr">
              <input type="hidden" name="export" value="download">
              <input type="hidden" name="confirm" value="t">
              <input type="hidden" name="uuid" value="abcd-1234-ef56">
            </form></body></html>
        """.trimIndent()
        val (confirmUrl, title) = com.beamdeck.app.cast.GoogleDriveResolver.parseConfirmForm(fakeHtml, "1AbCdEfGhIjKlMnOpQr")
        assertNotNull(confirmUrl)
        assertTrue(confirmUrl!!.contains("uuid=abcd-1234-ef56"))
        assertTrue(confirmUrl.contains("confirm=t"))
        assertEquals("Interstellar_4K.mkv", title)

        assertEquals(
            "My Movie 1080p.mp4",
            com.beamdeck.app.cast.GoogleDriveResolver.parseContentDispositionFilename(
                """attachment; filename="My Movie 1080p.mp4"; filename*=UTF-8''My%20Movie%201080p.mp4"""
            )
        )

        val fmtMap = "18|https://r1.googlevideo.com/v18\\u0026itag\\u003d18,22|https://r1.googlevideo.com/v22\\u0026itag\\u003d22,37|https://r1.googlevideo.com/v37\\u0026itag\\u003d37"
        val variants = com.beamdeck.app.cast.GoogleDriveResolver.parseFmtStreamMap(fmtMap)
        assertEquals(3, variants.size)
        assertEquals("1080p", variants[0].label)
        assertEquals("720p", variants[1].label)
        assertEquals("360p", variants[2].label)
        assertTrue(variants[0].url.contains("itag=37"))

        // Double-escaped JSON unicode (\\u003d / \\u0026) + itag 38 (1440p) + url_encoded_fmt_stream_map fallback
        val doubleEscaped = "38|https://r2.googlevideo.com/v38\\\\u0026itag\\\\u003d38,59|https://r2.googlevideo.com/v59\\\\u0026itag\\\\u003d59"
        val v2 = com.beamdeck.app.cast.GoogleDriveResolver.parseFmtStreamMap(doubleEscaped)
        assertEquals(2, v2.size)
        assertEquals("1440p", v2[0].label)
        assertEquals("480p", v2[1].label)
        assertTrue(v2[0].url.contains("itag=38"))

        val urlEncodedMap = "itag=22&url=https%3A%2F%2Fr3.googlevideo.com%2Fvideoplayback%3Fid%3Dabc%26itag%3D22,itag=18&url=https%3A%2F%2Fr3.googlevideo.com%2Fvideoplayback%3Fid%3Dabc%26itag%3D18"
        val v3 = com.beamdeck.app.cast.GoogleDriveResolver.parseFmtStreamMap(urlEncodedMap)
        assertEquals(2, v3.size)
        assertEquals("720p", v3[0].label)
        assertEquals("360p", v3[1].label)
        assertTrue(v3[0].url.startsWith("https://r3.googlevideo.com/videoplayback"))
    }

    @Test
    fun appUpdater_semVerAndReleaseJsonValidation() {
        assertTrue(com.beamdeck.app.update.SemVerComparator.isNewer("v1.0.4", "1.0.3"))
        assertTrue(com.beamdeck.app.update.SemVerComparator.isNewer("1.1.0", "1.0.9"))
        assertTrue(com.beamdeck.app.update.SemVerComparator.isNewer("2.0", "1.9.9"))
        assertFalse(com.beamdeck.app.update.SemVerComparator.isNewer("v1.0.3", "1.0.3"))
        assertFalse(com.beamdeck.app.update.SemVerComparator.isNewer("v1.0.2", "1.0.3"))
        assertFalse(com.beamdeck.app.update.SemVerComparator.isNewer("v1.0.4-beta", "1.0.3"))
        assertFalse(com.beamdeck.app.update.SemVerComparator.isNewer("invalid", "1.0.3"))

        assertTrue(com.beamdeck.app.update.AppUpdateManager.isAllowedGitHubHttpsUrl("https://github.com/CipherSatoru/BeamDeck/releases/download/v1.0.4/BeamDeck-universal-v1.0.4.apk"))
        assertTrue(com.beamdeck.app.update.AppUpdateManager.isAllowedGitHubHttpsUrl("https://objects.githubusercontent.com/github-production-release-asset/foo.apk"))
        assertFalse(com.beamdeck.app.update.AppUpdateManager.isAllowedGitHubHttpsUrl("http://github.com/CipherSatoru/BeamDeck/foo.apk"))
        assertFalse(com.beamdeck.app.update.AppUpdateManager.isAllowedGitHubHttpsUrl("https://evil.example.com/github.com/foo.apk"))

        val fakeRelease = """
            {
              "tag_name": "v1.0.4",
              "name": "BeamDeck v1.0.4",
              "body": "Faster casting and bug fixes.",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/CipherSatoru/BeamDeck/releases/tag/v1.0.4",
              "assets": [
                {
                  "name": "BeamDeck-universal-v1.0.4.apk",
                  "size": 14500000,
                  "browser_download_url": "https://github.com/CipherSatoru/BeamDeck/releases/download/v1.0.4/BeamDeck-universal-v1.0.4.apk"
                }
              ]
            }
        """.trimIndent()
        val parsed = com.beamdeck.app.update.AppUpdateManager.parseReleaseJson(fakeRelease)
        assertNotNull(parsed)
        assertEquals("1.0.4", parsed!!.versionName)
        assertEquals(14_500_000L, parsed.sizeBytes)
        assertEquals("BeamDeck-universal-v1.0.4.apk", parsed.apkFileName)
    }

    @Test
    fun castPlaybackState_roundTripsBufferedProgressAndQualityOptions() {
        val state = CastPlaybackState(
            active = true,
            playing = true,
            title = "Drive Movie",
            mediaType = CastMediaType.VIDEO,
            positionMs = 45_000L,
            bufferedPositionMs = 95_000L,
            durationMs = 3_600_000L,
            width = 1920,
            height = 1080,
            selectedQuality = "720p",
            availableQualities = listOf("Auto", "Original", "1080p", "720p", "360p"),
            bufferMode = "ANTI_BUFFER",
            isNetworkStream = true
        )
        val decoded = ProtocolJson.decodeCastState(ProtocolJson.encodeCastState(state))
        assertEquals(95_000L, decoded.bufferedPositionMs)
        assertEquals("720p", decoded.selectedQuality)
        assertEquals(listOf("Auto", "Original", "1080p", "720p", "360p"), decoded.availableQualities)
        assertEquals("ANTI_BUFFER", decoded.bufferMode)
        assertTrue(decoded.isNetworkStream)
        assertEquals("1080p · Stream", decoded.qualityBadgePlain)
    }

    @Test
    fun driveOAuthManager_pkceAndValidation() {
        assertTrue(com.beamdeck.app.cast.DriveOAuthManager.isValidDriveFileId("1TSfZn4OhhdpgONftQ8-NjswtTqRZ7ScC"))
        assertFalse(com.beamdeck.app.cast.DriveOAuthManager.isValidDriveFileId("../../etc/passwd"))
        assertFalse(com.beamdeck.app.cast.DriveOAuthManager.isValidDriveFileId("short"))

        // RFC 7636 PKCE S256 test vector
        val challenge = com.beamdeck.app.cast.DriveOAuthManager.generatePkceChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", challenge)

        val params = com.beamdeck.app.cast.DriveOAuthManager.parseOAuthCallbackQuery(
            "GET /oauth2callback?state=abc123&code=4%2F0AfJohX_test HTTP/1.1"
        )
        assertEquals("abc123", params["state"])
        assertEquals("4/0AfJohX_test", params["code"])
    }
}
