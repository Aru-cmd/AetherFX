package id.ryzaru.effect.bridge

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

enum class ProxyState {
    NONE,
    QUEUED,
    GENERATING,
    READY,
    FAILED,
}

data class ProxyAssetStatus(
    val assetKey56: Long,
    val state: ProxyState,
    val progressPct: Int = 0,
)

/**
 * Callback invoked from JNI `nativeGenerateProxyFd`. Returning `false` cancels transcoding cleanly.
 */
fun interface ProxyProgressCallback {
    fun onProgress(progressPct: Int): Boolean
}

/**
 * Background 540p All-Intra (`-g 1`) Smart Proxy generator & cache manager (spec_03 §7.2).
 * - Automatically triggered for `>1080p` clips on Tier 1–2 devices or when `reversed = true`.
 * - Runs serialized 1-at-a-time on `Dispatchers.IO` so preview remains smooth & cool on Snapdragon 636.
 * - Export always bypasses these 540p preview proxies and decodes original full-res URIs.
 */
class SmartProxyManager(
    context: Context,
    private val assetProvider: MediaAssetProvider,
    private val scope: CoroutineScope,
    private val transcodeNative: (
        ownedFd: Int,
        outputPath: String,
        targetShortEdge: Int,
        crf: Int,
        callback: ProxyProgressCallback,
    ) -> Boolean,
    private val onProxyReady: (assetKey56: Long) -> Unit,
) {
    private val proxyDir = File(context.applicationContext.cacheDir, "proxies").apply { mkdirs() }
    private val queue = Channel<Long>(Channel.UNLIMITED)
    private val cancelEpoch = AtomicBoolean(false)

    private val _statuses = MutableStateFlow<Map<Long, ProxyAssetStatus>>(emptyMap())
    val statuses: StateFlow<Map<Long, ProxyAssetStatus>> = _statuses.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            for (assetKey56 in queue) {
                if (cancelEpoch.get()) {
                    setStatus(assetKey56, ProxyState.NONE, 0)
                    continue
                }
                val finalFile = proxyFile(assetKey56)
                if (finalFile.isFile && finalFile.length() > 0L) {
                    assetProvider.bindProxyFile(assetKey56, finalFile)
                    setStatus(assetKey56, ProxyState.READY, 100)
                    onProxyReady(assetKey56)
                    continue
                }

                val fd = assetProvider.openAssetFd(assetKey56, preferProxy = false)
                if (fd < 0) {
                    setStatus(assetKey56, ProxyState.FAILED, 0)
                    continue
                }

                val tmpFile = File(proxyDir, "proxy_${assetKey56}_540p.tmp.mp4")
                if (tmpFile.exists()) tmpFile.delete()

                setStatus(assetKey56, ProxyState.GENERATING, 0)
                val ok = try {
                    transcodeNative(
                        fd,
                        tmpFile.absolutePath,
                        540,
                        23,
                        ProxyProgressCallback { pct ->
                            if (cancelEpoch.get()) {
                                false
                            } else {
                                setStatus(assetKey56, ProxyState.GENERATING, pct.coerceIn(0, 99))
                                true
                            }
                        },
                    )
                } catch (e: Throwable) {
                    Log.e(TAG, "Smart Proxy transcode threw for asset=$assetKey56", e)
                    false
                }

                if (ok && !cancelEpoch.get() && tmpFile.isFile && tmpFile.length() > 0L) {
                    if (finalFile.exists()) finalFile.delete()
                    val renamed = tmpFile.renameTo(finalFile)
                    if (renamed) {
                        assetProvider.bindProxyFile(assetKey56, finalFile)
                        setStatus(assetKey56, ProxyState.READY, 100)
                        onProxyReady(assetKey56)
                        Log.i(TAG, "Smart Proxy 540p ready for asset=$assetKey56 (${finalFile.length() / 1024} KB)")
                    } else {
                        tmpFile.delete()
                        setStatus(assetKey56, ProxyState.FAILED, 0)
                    }
                } else {
                    tmpFile.delete()
                    setStatus(
                        assetKey56,
                        if (cancelEpoch.get()) ProxyState.NONE else ProxyState.FAILED,
                        0,
                    )
                }
            }
        }
    }

    /** Restores an already-cached 540p proxy from disk when reopening a project. */
    fun restoreIfCached(assetKey56: Long): Boolean {
        val f = proxyFile(assetKey56)
        if (f.isFile && f.length() > 0L) {
            assetProvider.bindProxyFile(assetKey56, f)
            setStatus(assetKey56, ProxyState.READY, 100)
            return true
        }
        return false
    }

    /** Enqueues a background 540p All-Intra proxy transcode (idempotent if already ready or queued). */
    fun enqueueProxy(assetKey56: Long) {
        if (restoreIfCached(assetKey56)) {
            onProxyReady(assetKey56)
            return
        }
        val cur = _statuses.value[assetKey56]?.state
        if (cur == ProxyState.QUEUED || cur == ProxyState.GENERATING || cur == ProxyState.READY) {
            return
        }
        cancelEpoch.set(false)
        setStatus(assetKey56, ProxyState.QUEUED, 0)
        queue.trySend(assetKey56)
    }

    fun cancelAll() {
        cancelEpoch.set(true)
        while (queue.tryReceive().isSuccess) {
            // Drain pending queued keys
        }
        val next = _statuses.value.mapValues { (_, st) ->
            if (st.state == ProxyState.QUEUED || st.state == ProxyState.GENERATING) {
                st.copy(state = ProxyState.NONE, progressPct = 0)
            } else {
                st
            }
        }
        _statuses.value = next
    }

    fun clearStatuses() {
        cancelAll()
        _statuses.value = emptyMap()
    }

    private fun proxyFile(assetKey56: Long): File = File(proxyDir, "proxy_${assetKey56}_540p.mp4")

    private fun setStatus(assetKey56: Long, state: ProxyState, pct: Int) {
        val updated = HashMap(_statuses.value)
        updated[assetKey56] = ProxyAssetStatus(assetKey56, state, pct)
        _statuses.value = updated
    }

    companion object {
        private const val TAG = "AetherSmartProxy"

        /** Auto-proxy policy (spec_03 §7.2): >1080p footage on Tier 1–2 devices. */
        fun shouldAutoProxy(width: Int, height: Int, activeTier: Int): Boolean {
            if (activeTier > 2) return false
            if (width <= 0 || height <= 0) return false
            val shortEdge = min(width, height)
            val longEdge = max(width, height)
            return shortEdge > 1080 || longEdge > 1920
        }
    }
}
