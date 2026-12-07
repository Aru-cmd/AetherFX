package id.ryzaru.effect.bridge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Scoped-Storage-safe (API 28–35) media resolver called from C++ MediaHAL & ExportRunner.
 * Every call to [openAssetFd] opens a fresh independent OS file description (zero shared lseek races).
 * Supports transparent preview proxy routing while Export forces full-resolution original URIs (spec_03 §7.2).
 */
class MediaAssetProvider(private val appContext: Context) {

    private val urisByKey = ConcurrentHashMap<Long, Uri>()
    private val proxyFilesByKey = ConcurrentHashMap<Long, File>()

    fun bindUri(assetKey56: Long, uri: Uri) {
        urisByKey[assetKey56] = uri
    }

    fun getUri(assetKey56: Long): Uri? = urisByKey[assetKey56]

    fun bindProxyFile(assetKey56: Long, proxyFile: File) {
        if (proxyFile.isFile && proxyFile.length() > 0L) {
            proxyFilesByKey[assetKey56] = proxyFile
        }
    }

    fun clearProxyFile(assetKey56: Long) {
        proxyFilesByKey.remove(assetKey56)
    }

    fun hasProxy(assetKey56: Long): Boolean {
        val f = proxyFilesByKey[assetKey56] ?: return false
        return f.isFile && f.length() > 0L
    }

    fun getProxyFile(assetKey56: Long): File? = proxyFilesByKey[assetKey56]?.takeIf { it.isFile && it.length() > 0L }

    fun clear() {
        urisByKey.clear()
        proxyFilesByKey.clear()
    }

    /** Opens original source URI fd (used by Audio decode and Export). */
    fun openAssetFd(assetKey56: Long): Int = openAssetFd(assetKey56, false)

    /**
     * Called via JNI from C++ MediaHAL / ExportRunner; caller owns and must close the returned fd.
     * When [preferProxy] is true (Preview), routes to the cached 540p All-Intra proxy if ready.
     */
    fun openAssetFd(assetKey56: Long, preferProxy: Boolean): Int {
        if (preferProxy) {
            val proxy = proxyFilesByKey[assetKey56]
            if (proxy != null && proxy.isFile && proxy.length() > 0L) {
                try {
                    return ParcelFileDescriptor.open(proxy, ParcelFileDescriptor.MODE_READ_ONLY).detachFd()
                } catch (e: Throwable) {
                    Log.w(TAG, "Proxy open failed for key=$assetKey56, falling back to original URI", e)
                }
            }
        }
        val uri = urisByKey[assetKey56] ?: return -1
        return try {
            appContext.contentResolver.openFileDescriptor(uri, "r")?.detachFd() ?: -1
        } catch (e: Throwable) {
            Log.e(TAG, "openAssetFd failed for key=$assetKey56 uri=$uri", e)
            -1
        }
    }

    /**
     * Decodes an Image URI into premultiplied ARGB_8888 (memory RGBA_8888 on little-endian ARM)
     * with automatic EXIF orientation handling via API 28+ ImageDecoder.
     */
    fun decodeImageBitmap(assetKey56: Long, maxEdge: Int): Bitmap? {
        val uri = urisByKey[assetKey56] ?: return null
        return decodeUriBitmap(appContext, uri, maxEdge)
    }

    companion object {
        private const val TAG = "AetherMediaProvider"

        fun decodeUriBitmap(context: Context, uri: Uri, maxEdge: Int): Bitmap? {
            return try {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                    val w = info.size.width
                    val h = info.size.height
                    val longest = max(w, h)
                    if (maxEdge > 0 && longest > maxEdge) {
                        val scale = maxEdge.toFloat() / longest.toFloat()
                        val tw = (w * scale).roundToInt().coerceAtLeast(1)
                        val th = (h * scale).roundToInt().coerceAtLeast(1)
                        decoder.setTargetSize(tw, th)
                    }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "decodeUriBitmap failed for uri=$uri", e)
                null
            }
        }
    }
}
