package com.beamdeck.app.cast

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicLong

enum class MirrorQuality(
    val id: String,
    val label: String,
    val maxDim: Int,
    val jpegQuality: Int,
    val targetFps: Int
) {
    AUTO("auto", "Auto", 960, 58, 25),
    FAST("360p", "360p", 640, 52, 28),
    SMOOTH("540p", "540p", 960, 60, 25),
    HD("720p", "720p", 1280, 66, 20),
    SHARP("1080p", "1080p", 1600, 72, 15);

    companion object {
        fun fromId(id: String?): MirrorQuality =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}

data class MirrorFrame(
    val seq: Long,
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int
)

data class MirrorHostState(
    val active: Boolean = false,
    val quality: MirrorQuality = MirrorQuality.AUTO,
    val captureFps: Int = 0,
    val audioActive: Boolean = false,
    val streamUrl: String? = null,
    val error: String? = null
)

/**
 * Thread-safe zero-drift handoff between PhoneScreenMirrorService (Video + Internal Audio producer)
 * and LanMediaServer (/mirror/<token> multiplexed binary stream consumer).
 * - Video: always delivers newest frame (never drifts behind real-time!)
 * - Audio: bounded 24-chunk PCM ring (24 kHz 16-bit mono, drops oldest on Wi-Fi congestion)
 */
object ScreenMirrorBus {
    /** Android CDD-guaranteed 44.1 kHz 16-bit mono PCM (~88 KB/s on LAN, supported on all Smart TV HALs). */
    const val AUDIO_SAMPLE_RATE = 44_100

    private val frameLock = Object()
    private val seqGen = AtomicLong(1L)
    private val audioQueue = ArrayBlockingQueue<ByteArray>(24)

    @Volatile
    private var latestFrame: MirrorFrame? = null

    @Volatile
    var onExternalStop: (() -> Unit)? = null

    private val _state = MutableStateFlow(MirrorHostState())
    val state: StateFlow<MirrorHostState> = _state.asStateFlow()

    val isActive: Boolean
        get() = _state.value.active

    fun setState(transform: (MirrorHostState) -> MirrorHostState) {
        _state.value = transform(_state.value)
        if (!_state.value.active) {
            synchronized(frameLock) {
                latestFrame = null
                audioQueue.clear()
                frameLock.notifyAll()
            }
        }
    }

    fun publishFrame(jpegBytes: ByteArray, width: Int, height: Int) {
        val frame = MirrorFrame(
            seq = seqGen.getAndIncrement(),
            jpegBytes = jpegBytes,
            width = width,
            height = height
        )
        synchronized(frameLock) {
            latestFrame = frame
            frameLock.notifyAll()
        }
    }

    fun publishAudioPcm(pcmBytes: ByteArray) {
        if (!isActive || pcmBytes.isEmpty()) return
        synchronized(frameLock) {
            while (!audioQueue.offer(pcmBytes)) {
                audioQueue.poll() // Drop oldest audio packet to prevent latency drift
            }
            frameLock.notifyAll()
        }
    }

    fun drainAudioChunks(dest: MutableList<ByteArray>) {
        audioQueue.drainTo(dest)
    }

    fun getLatestFrame(): MirrorFrame? = synchronized(frameLock) { latestFrame }

    /**
     * Waits until either a new video frame (seq > afterSeq) OR an audio PCM chunk is ready.
     */
    fun waitForMedia(afterSeq: Long, timeoutMs: Long, audioOut: MutableList<ByteArray>): MirrorFrame? {
        synchronized(frameLock) {
            audioQueue.drainTo(audioOut)
            val current = latestFrame
            if (audioOut.isNotEmpty() || (current != null && current.seq > afterSeq)) {
                return if (current != null && current.seq > afterSeq) current else null
            }
            if (!isActive) return null
            runCatching { frameLock.wait(timeoutMs) }
            audioQueue.drainTo(audioOut)
            val updated = latestFrame
            return if (updated != null && updated.seq > afterSeq) updated else null
        }
    }

    fun wakeAllWaiters() {
        synchronized(frameLock) {
            frameLock.notifyAll()
        }
    }
}
