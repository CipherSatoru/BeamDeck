package com.beamdeck.app.cast

import android.app.ActivityManager
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/**
 * Persistent On-Disk Media3 Video Cache (`SimpleCache`):
 * - Keeps already-loaded chunks on disk (up to 180 MB on 1 GB TVs, 360 MB on 2 GB+ TVs,
 *   dynamically bounded to <= 1/3 of free cache space so TVs never run out of storage)
 * - Rewinding / seeking back plays INSTANTLY from disk without ever forgetting loaded parts!
 * - Auto-evicts oldest chunks via LRU and falls back gracefully to raw upstream if storage is full
 */
@OptIn(UnstableApi::class)
object VideoCacheStore {
    private val lock = Any()

    @Volatile
    private var cacheInstance: SimpleCache? = null

    @Volatile
    private var initFailed: Boolean = false

    fun getOrCreate(context: Context): SimpleCache? {
        cacheInstance?.let { return it }
        if (initFailed) return null
        synchronized(lock) {
            cacheInstance?.let { return it }
            if (initFailed) return null
            val appCtx = context.applicationContext
            val dir = File(appCtx.cacheDir, "beamdeck_video_cache")
            val usable = runCatching {
                dir.mkdirs()
                dir.usableSpace
            }.getOrDefault(0L)
            if (usable < 48L * 1024L * 1024L) {
                return null
            }
            val desiredMax = if (isLowRam(appCtx)) 180L * 1024L * 1024L else 360L * 1024L * 1024L
            val safeCap = minOf(desiredMax, usable / 3L).coerceAtLeast(32L * 1024L * 1024L)
            return try {
                val evictor = LeastRecentlyUsedCacheEvictor(safeCap)
                val db = StandaloneDatabaseProvider(appCtx)
                SimpleCache(dir, evictor, db).also { cacheInstance = it }
            } catch (_: Throwable) {
                initFailed = true
                null
            }
        }
    }

    /**
     * Wraps an upstream HTTP DataSource.Factory with persistent disk caching if already initialized
     * on a background thread (never performs disk or SQLite I/O on the Main Thread).
     */
    fun wrapDataSourceFactoryIfReady(upstream: DataSource.Factory): DataSource.Factory {
        val cache = cacheInstance ?: return upstream
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /** Returns true once the on-disk SimpleCache is initialized and active. */
    fun isReady(): Boolean = cacheInstance != null

    /** Returns total cached bytes currently stored on disk — call ONLY from Dispatchers.IO. */
    fun cachedBytes(): Long = runCatching { cacheInstance?.cacheSpace ?: 0L }.getOrDefault(0L)

    private fun isLowRam(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        val lowTotal = runCatching {
            am?.getMemoryInfo(info)
            info.totalMem in 1L..1_600_000_000L
        }.getOrDefault(false)
        return am?.isLowRamDevice == true || lowTotal || (am?.memoryClass ?: 128) < 192
    }
}
