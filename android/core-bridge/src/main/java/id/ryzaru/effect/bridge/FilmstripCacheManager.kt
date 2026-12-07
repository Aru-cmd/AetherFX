package id.ryzaru.effect.bridge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Disk + bounded-memory WebP filmstrip thumbnail cache for 60fps UnifiedTimeline clips (spec_03 §7.1).
 * - Disk cache: `cacheDir/filmstrips/<assetKey56>/f_<i>.webp` (~3 KB per thumbnail).
 * - Memory LRU: bounded to 12 MiB of decoded Bitmaps so Tier-1 3 GB devices never OOM.
 */
class FilmstripCacheManager(
    context: Context,
    private val assetProvider: MediaAssetProvider,
    private val scope: CoroutineScope,
    private val extractNative: (ownedFd: Int, maxFrames: Int, targetHeight: Int) -> ByteArray?,
) {
    private val cacheRoot = File(context.applicationContext.cacheDir, "filmstrips").apply { mkdirs() }
    private val concurrencyGate = Semaphore(2)
    private val inFlight = Collections.newSetFromMap(ConcurrentHashMap<Long, Boolean>())

    private val memoryCache = object : LruCache<Long, List<Bitmap>>(12 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: List<Bitmap>): Int {
            var total = 0
            for (bmp in value) {
                total += bmp.allocationByteCount.coerceAtLeast(1024)
            }
            return total.coerceAtLeast(1024)
        }
    }

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    fun getStrip(assetKey56: Long): List<Bitmap>? = memoryCache.get(assetKey56)

    fun requestStrip(assetKey56: Long, maxFrames: Int = 8, targetHeight: Int = 90) {
        if (memoryCache.get(assetKey56) != null) return
        if (!inFlight.add(assetKey56)) return

        scope.launch(Dispatchers.IO) {
            try {
                concurrencyGate.withPermit {
                    val fromDisk = loadStripFromDisk(assetKey56)
                    if (!fromDisk.isNullOrEmpty()) {
                        memoryCache.put(assetKey56, fromDisk)
                        _revision.value += 1L
                        return@withPermit
                    }

                    val fd = assetProvider.openAssetFd(assetKey56, preferProxy = true)
                    if (fd < 0) return@withPermit

                    val raw = extractNative(fd, maxFrames, targetHeight) ?: return@withPermit
                    val decoded = decodeRgbaAtlas(raw)
                    if (decoded.isNotEmpty()) {
                        saveStripToDisk(assetKey56, decoded)
                        memoryCache.put(assetKey56, decoded)
                        _revision.value += 1L
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Filmstrip extraction failed for asset=$assetKey56", e)
            } finally {
                inFlight.remove(assetKey56)
            }
        }
    }

    fun clearMemory() {
        memoryCache.evictAll()
        _revision.value += 1L
    }

    private fun assetDir(assetKey56: Long): File = File(cacheRoot, assetKey56.toString())

    private fun loadStripFromDisk(assetKey56: Long): List<Bitmap>? {
        val dir = assetDir(assetKey56)
        if (!dir.isDirectory) return null
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".webp") }
            ?.sortedBy { it.name }
            ?: return null
        if (files.isEmpty()) return null
        val bitmaps = ArrayList<Bitmap>(files.size)
        for (f in files) {
            val bmp = BitmapFactory.decodeFile(f.absolutePath)
            if (bmp != null) {
                bitmaps.add(bmp)
            }
        }
        return bitmaps.takeIf { it.isNotEmpty() }
    }

    @Suppress("DEPRECATION")
    private fun saveStripToDisk(assetKey56: Long, bitmaps: List<Bitmap>) {
        val dir = assetDir(assetKey56).apply { mkdirs() }
        bitmaps.forEachIndexed { idx, bmp ->
            val target = File(dir, "f_%02d.webp".format(idx))
            runCatching {
                FileOutputStream(target).use { out ->
                    bmp.compress(Bitmap.CompressFormat.WEBP, 80, out)
                }
            }
        }
    }

    private fun decodeRgbaAtlas(bytes: ByteArray): List<Bitmap> {
        if (bytes.size < 12) return emptyList()
        val hdr = ByteBuffer.wrap(bytes, 0, 12).order(ByteOrder.LITTLE_ENDIAN)
        val w = hdr.int
        val h = hdr.int
        val count = hdr.int
        if (w <= 0 || h <= 0 || count <= 0) return emptyList()
        val frameSize = w * h * 4
        if (12L + frameSize.toLong() * count.toLong() > bytes.size.toLong()) return emptyList()

        val result = ArrayList<Bitmap>(count)
        var offset = 12
        for (i in 0 until count) {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(ByteBuffer.wrap(bytes, offset, frameSize))
            result.add(bmp)
            offset += frameSize
        }
        return result
    }

    companion object {
        private const val TAG = "AetherFilmstrip"
    }
}
