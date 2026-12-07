package id.ryzaru.effect.bridge

import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.view.Surface
import id.ryzaru.effect.bridge.uniffi.AetherEngine
import id.ryzaru.effect.bridge.uniffi.MediaImportSpec
import id.ryzaru.effect.bridge.uniffi.RegisteredAssetDto
import id.ryzaru.effect.bridge.uniffi.RgbaDto
import id.ryzaru.effect.bridge.uniffi.StateChangeCallback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified Android bridge combining:
 * - Mozilla UniFFI (`uiEngine`) for Edit Commands, Timeline/Inspector Read-Models & StateFlow updates.
 * - C++20 RenderHAL + MediaHAL (Zero-Copy AMediaCodec OES + FFmpeg) + AudioHAL (Google Oboe Master Clock)
 *   sharing the exact same Arc-backed lock-free `EngineCore`.
 */
class EngineSession(appContext: Context) : AutoCloseable {

    private val context: Context = appContext.applicationContext
    val assetProvider: MediaAssetProvider = MediaAssetProvider(context)
    val uiEngine: AetherEngine = AetherEngine()

    private val _stateVersion = MutableStateFlow(uiEngine.getStateVersion())
    val stateVersion: StateFlow<Long> = _stateVersion.asStateFlow()

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var nativePtr: Long

    @Volatile
    private var currentTier: Int = 1

    val filmstripCache: FilmstripCacheManager = FilmstripCacheManager(
        context = context,
        assetProvider = assetProvider,
        scope = ioScope,
        extractNative = { fd, maxFrames, targetHeight ->
            nativeExtractThumbnailsFd(fd, maxFrames, targetHeight)
        },
    )

    val proxyManager: SmartProxyManager = SmartProxyManager(
        context = context,
        assetProvider = assetProvider,
        scope = ioScope,
        transcodeNative = { fd, outputPath, shortEdge, crf, cb ->
            nativeGenerateProxyFd(fd, outputPath, shortEdge, crf, cb)
        },
        onProxyReady = { assetKey56 ->
            invalidateAssetDecoder(assetKey56)
        },
    )

    init {
        val sharedRenderHandle = uiEngine.createRenderHandle()
        nativePtr = nativeCreate(sharedRenderHandle, assetProvider)
        uiEngine.registerStateListener(object : StateChangeCallback {
            override fun onStateChanged(stateVersion: Long) {
                _stateVersion.value = stateVersion
                requestRedraw()
            }
        })
    }

    fun applyCapabilities(caps: DeviceCapabilities): Int {
        check(nativePtr != 0L) { "EngineSession already closed" }
        val tier = nativeSetCapabilities(
            nativePtr,
            caps.glesMajor,
            caps.glesMinor,
            caps.hasVulkan11,
            caps.hasFp16Fbo,
            caps.hasComputeShader,
            caps.maxTextureSize,
            caps.maxHwDecoders,
            caps.totalRamMb,
            caps.forceUnlockOverride,
        )
        currentTier = tier
        return tier
    }

    fun invalidateAssetDecoder(assetKey56: Long) {
        val ptr = nativePtr
        if (ptr != 0L) {
            nativeInvalidateAssetDecoder(ptr, assetKey56)
        }
    }

    fun requestSmartProxy(assetKey56: Long) {
        proxyManager.enqueueProxy(assetKey56)
    }

    fun attachSurface(surface: Surface, width: Int, height: Int) {
        val ptr = nativePtr
        if (ptr != 0L) {
            nativeAttachSurface(ptr, surface, width, height)
        }
    }

    fun resizeSurface(width: Int, height: Int) {
        val ptr = nativePtr
        if (ptr != 0L) {
            nativeResizeSurface(ptr, width, height)
        }
    }

    fun detachSurface() {
        val ptr = nativePtr
        if (ptr != 0L) {
            nativeDetachSurface(ptr)
        }
    }

    fun setPlaying(playing: Boolean) {
        val ptr = nativePtr
        if (ptr != 0L) {
            nativeSetPlaying(ptr, playing)
        }
    }

    fun seekTo(timeUs: Long) {
        val ptr = nativePtr
        if (ptr != 0L) {
            nativeSeekTo(ptr, timeUs)
        }
    }

    fun requestRedraw() {
        val ptr = nativePtr
        if (ptr != 0L) {
            nativeRequestRedraw(ptr)
        }
    }

    fun getRenderFps(): Float {
        val ptr = nativePtr
        return if (ptr != 0L) nativeGetFps(ptr) else 0f
    }

    fun getPlayheadUs(): Long {
        val ptr = nativePtr
        return if (ptr != 0L) nativeGetPlayheadUs(ptr) else 0L
    }

    fun isPlaying(): Boolean {
        val ptr = nativePtr
        return if (ptr != 0L) nativeIsPlaying(ptr) else false
    }

    fun setLoopDurationUs(durationUs: Long) {
        val ptr = nativePtr
        if (ptr != 0L) {
            nativeSetLoopDurationUs(ptr, durationUs)
        }
    }

    /**
     * Imports a local SAF/PhotoPicker video, image, or audio URI into the Rust Scene Graph,
     * uploads Image textures to RenderHAL, and starts progressive 48kHz FFmpeg audio decode
     * into lock-free `AudioAssetStore`.
     */
    suspend fun importMediaUri(
        compId: String,
        uri: Uri,
        forcedKind: String,
        preferredTrack: Int,
        inPointUs: Long,
        maxImageEdge: Int = 2048,
    ): Result<RegisteredAssetDto> = withContext(Dispatchers.IO) {
        runCatching {
            val ptr = nativePtr
            check(ptr != 0L) { "EngineSession already closed" }

            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }

            val displayName = resolveDisplayName(uri) ?: "Media"
            val mime = context.contentResolver.getType(uri).orEmpty()
            val kind = when {
                forcedKind.isNotBlank() -> forcedKind
                mime.startsWith("image/") -> "image"
                mime.startsWith("audio/") -> "audio"
                else -> "video"
            }

            when (kind) {
                "image" -> {
                    val bitmap = MediaAssetProvider.decodeUriBitmap(context, uri, maxImageEdge)
                        ?: error("Failed to decode image: $displayName")
                    val width = bitmap.width
                    val height = bitmap.height
                    val imported = uiEngine.importMediaLayer(
                        MediaImportSpec(
                            compId = compId,
                            uri = uri.toString(),
                            displayName = displayName,
                            kind = "image",
                            trackIndex = preferredTrack,
                            inPointUs = inPointUs,
                            durationUs = 4_000_000L,
                            width = width,
                            height = height,
                            colorSpace = 0,
                            transferFunc = 0,
                            hasAudio = false,
                            rotationDeg = 0,
                        )
                    )
                    assetProvider.bindUri(imported.assetKey56, uri)
                    nativeUploadAssetBitmap(ptr, imported.assetKey56, bitmap)
                    bitmap.recycle()
                    imported
                }

                "video", "audio" -> {
                    val probeFd = context.contentResolver.openFileDescriptor(uri, "r")?.detachFd()
                        ?: error("Unable to open file descriptor for $displayName")
                    val probe = nativeProbeMediaFd(probeFd)
                        ?: error("Failed to probe media metadata for $displayName")
                    val ok = probe.getOrElse(0) { 0L } != 0L
                    val hasVideo = probe.getOrElse(1) { 0L } != 0L
                    val hasAudio = probe.getOrElse(2) { 0L } != 0L
                    val durationUs = probe.getOrElse(3) { 0L }.coerceAtLeast(500_000L)
                    val width = probe.getOrElse(4) { 0L }.toInt()
                    val height = probe.getOrElse(5) { 0L }.toInt()
                    val colorSpace = probe.getOrElse(6) { 0L }.toInt()
                    val transferFunc = probe.getOrElse(7) { 0L }.toInt()
                    val rotationDeg = probe.getOrElse(8) { 0L }.toInt()

                    check(ok) { "Unsupported or unreadable media file: $displayName" }
                    val effectiveKind = if (kind == "video" && !hasVideo && hasAudio) "audio" else kind

                    val imported = uiEngine.importMediaLayer(
                        MediaImportSpec(
                            compId = compId,
                            uri = uri.toString(),
                            displayName = displayName,
                            kind = effectiveKind,
                            trackIndex = if (effectiveKind == "audio") -1 else preferredTrack,
                            inPointUs = inPointUs,
                            durationUs = durationUs,
                            width = width,
                            height = height,
                            colorSpace = colorSpace,
                            transferFunc = transferFunc,
                            hasAudio = hasAudio,
                            rotationDeg = rotationDeg,
                        )
                    )
                    assetProvider.bindUri(imported.assetKey56, uri)

                    if (effectiveKind == "video") {
                        val hasCachedProxy = proxyManager.restoreIfCached(imported.assetKey56)
                        if (!hasCachedProxy && SmartProxyManager.shouldAutoProxy(width, height, currentTier)) {
                            proxyManager.enqueueProxy(imported.assetKey56)
                        }
                        filmstripCache.requestStrip(imported.assetKey56)
                    }

                    if (hasAudio) {
                        val decodeHandle = uiEngine.createRenderHandle()
                        ioScope.launch {
                            val audioFd = assetProvider.openAssetFd(imported.assetKey56)
                            val decoded = nativeDecodeAudioAssetFd(
                                decodeHandle,
                                imported.assetKey56,
                                audioFd,
                            )
                            Log.i(TAG, "Audio decode finished for $displayName: ok=$decoded")
                        }
                    }
                    requestRedraw()
                    imported
                }

                else -> error("Unsupported kind: $kind")
            }
        }
    }

    fun resetProject(width: Int = 1080, height: Int = 1920, fps: Int = 30) {
        createNewProject("Untitled Project", width, height, fps)
    }

    fun createNewProject(
        name: String,
        width: Int,
        height: Int,
        fps: Int,
        bgColor: RgbaDto = RgbaDto(0f, 0f, 0f, 1f),
        magneticPrimaryTrack: Boolean = true,
    ) {
        val ptr = nativePtr
        if (ptr != 0L) {
            setPlaying(false)
            nativeClearMediaResources(ptr)
        }
        proxyManager.clearStatuses()
        assetProvider.clear()
        uiEngine.createProject(name, width, height, fps, 1, bgColor, magneticPrimaryTrack)
        seekTo(0L)
    }

    fun exportProjectJson(): String = uiEngine.exportProjectAefxJson()

    suspend fun loadProjectJson(aefxJson: String, maxImageEdge: Int = 2048): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val ptr = nativePtr
                check(ptr != 0L) { "EngineSession already closed" }
                setPlaying(false)
                proxyManager.clearStatuses()
                nativeClearMediaResources(ptr)
                assetProvider.clear()

                uiEngine.loadProjectAefxJson(aefxJson)

                val rootCompId = uiEngine.getRootCompId()
                val reversedAssetKeys = runCatching {
                    uiEngine.getTimelineSnapshot(rootCompId).layers
                        .filter { it.reversed }
                        .mapNotNull { it.assetKey56 }
                        .toSet()
                }.getOrDefault(emptySet())

                val assets = uiEngine.listProjectAssets()
                for (asset in assets) {
                    val uri = runCatching { Uri.parse(asset.uri) }.getOrNull() ?: continue
                    assetProvider.bindUri(asset.assetKey56, uri)
                    if (asset.kind == "video") {
                        val cachedProxy = proxyManager.restoreIfCached(asset.assetKey56)
                        val needsProxy = reversedAssetKeys.contains(asset.assetKey56) ||
                            SmartProxyManager.shouldAutoProxy(asset.width, asset.height, currentTier)
                        if (!cachedProxy && needsProxy) {
                            proxyManager.enqueueProxy(asset.assetKey56)
                        }
                        filmstripCache.requestStrip(asset.assetKey56)
                    }
                    if (asset.kind == "image") {
                        val bmp = assetProvider.decodeImageBitmap(asset.assetKey56, maxImageEdge)
                        if (bmp != null) {
                            val curPtr = nativePtr
                            if (curPtr != 0L) {
                                nativeUploadAssetBitmap(curPtr, asset.assetKey56, bmp)
                            }
                            bmp.recycle()
                        }
                    }
                    if (asset.hasAudio) {
                        val decodeHandle = uiEngine.createRenderHandle()
                        ioScope.launch {
                            val audioFd = assetProvider.openAssetFd(asset.assetKey56)
                            nativeDecodeAudioAssetFd(decodeHandle, asset.assetKey56, audioFd)
                        }
                    }
                }
                seekTo(0L)
                requestRedraw()
            }
        }

    /** Re-uploads any image textures after surface recreation (if EGL context ever reset). */
    fun rebindAllImageAssets(maxEdge: Int = 2048) {
        val ptr = nativePtr
        if (ptr == 0L) return
        val assets = uiEngine.listProjectAssets()
        ioScope.launch {
            for (asset in assets) {
                if (asset.kind == "image") {
                    val bmp = assetProvider.decodeImageBitmap(asset.assetKey56, maxEdge) ?: continue
                    val curPtr = nativePtr
                    if (curPtr != 0L) {
                        nativeUploadAssetBitmap(curPtr, asset.assetKey56, bmp)
                    }
                    bmp.recycle()
                }
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        var cursor: Cursor? = null
        return try {
            cursor = context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )
            if (cursor != null && cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else {
                uri.lastPathSegment
            }
        } catch (_: Throwable) {
            uri.lastPathSegment
        } finally {
            cursor?.close()
        }
    }

    override fun close() {
        val ptr = nativePtr
        if (ptr != 0L) {
            nativePtr = 0L
            proxyManager.cancelAll()
            filmstripCache.clearMemory()
            ioScope.cancel()
            uiEngine.clearStateListeners()
            nativeDestroy(ptr)
            assetProvider.clear()
            uiEngine.close()
        }
    }

    private external fun nativeCreate(
        engineHandlePtr: Long,
        assetProvider: MediaAssetProvider,
    ): Long

    private external fun nativeDestroy(ptr: Long)
    private external fun nativeSetCapabilities(
        ptr: Long,
        glesMajor: Int,
        glesMinor: Int,
        hasVulkan: Boolean,
        hasFp16: Boolean,
        hasCompute: Boolean,
        maxTexSize: Int,
        maxHwDecoders: Int,
        totalRamMb: Int,
        forceOverride: Boolean,
    ): Int

    private external fun nativeAttachSurface(ptr: Long, surface: Surface, width: Int, height: Int)
    private external fun nativeResizeSurface(ptr: Long, width: Int, height: Int)
    private external fun nativeDetachSurface(ptr: Long)
    private external fun nativeSetPlaying(ptr: Long, playing: Boolean)
    private external fun nativeSeekTo(ptr: Long, timeUs: Long)
    private external fun nativeRequestRedraw(ptr: Long)
    private external fun nativeGetFps(ptr: Long): Float
    private external fun nativeGetPlayheadUs(ptr: Long): Long
    private external fun nativeIsPlaying(ptr: Long): Boolean
    private external fun nativeSetLoopDurationUs(ptr: Long, durationUs: Long)
    private external fun nativeUploadAssetBitmap(ptr: Long, assetKey56: Long, bitmap: Bitmap)
    private external fun nativeProbeMediaFd(ownedFd: Int): LongArray?
    private external fun nativeDecodeAudioAssetFd(
        engineHandlePtr: Long,
        assetKey56: Long,
        ownedFd: Int,
    ): Boolean
    private external fun nativeClearMediaResources(ptr: Long)
    private external fun nativeInvalidateAssetDecoder(ptr: Long, assetKey56: Long)
    private external fun nativeGenerateProxyFd(
        ownedFd: Int,
        outputPath: String,
        targetShortEdge: Int,
        crf: Int,
        callback: ProxyProgressCallback?,
    ): Boolean
    private external fun nativeExtractThumbnailsFd(
        ownedFd: Int,
        maxFrames: Int,
        targetHeight: Int,
    ): ByteArray?

    companion object {
        private const val TAG = "AetherSession"

        init {
            System.loadLibrary("aether_engine_ffi")
            System.loadLibrary("aether_jni")
        }
    }
}
