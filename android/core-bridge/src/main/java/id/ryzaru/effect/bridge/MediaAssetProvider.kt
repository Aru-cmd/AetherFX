package id.ryzaru.effect.bridge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Scoped-Storage-safe (API 28–35) media resolver called from C++ MediaHAL & ExportRunner.
 * Every call to [openAssetFd] opens a fresh independent OS file description (zero shared lseek races).
 */
class MediaAssetProvider(private val appContext: Context) {

    private val urisByKey = ConcurrentHashMap<Long, Uri>()

    fun bindUri(assetKey56: Long, uri: Uri) {
        urisByKey[assetKey56] = uri
    }

    fun getUri(assetKey56: Long): Uri? = urisByKey[assetKey56]

    fun clear() {
        urisByKey.clear()
    }

    /** Called via JNI from C++ MediaHAL / ExportRunner; caller owns and must close the returned fd. */
    fun openAssetFd(assetKey56: Long): Int {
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
