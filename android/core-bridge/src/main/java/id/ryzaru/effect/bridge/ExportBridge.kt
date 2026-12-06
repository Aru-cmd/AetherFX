package id.ryzaru.effect.bridge

interface ExportProgressCallback {
    fun onProgress(progressPct: Int, currentFrame: Int, totalFrames: Int)
    fun isCancelled(): Boolean
}

/**
 * Native WYSIWYG MP4 Export runner sharing the exact Rust RenderPlan + Gles3Executor + audio-dsp.
 * Uses hardware AMediaCodec Surface + AAC + AMediaMuxer with automatic libx264 FFmpeg fallback.
 */
object ExportBridge {

    init {
        System.loadLibrary("aether_engine_ffi")
        System.loadLibrary("aether_jni")
    }

    /**
     * Runs deterministic offline export synchronously on caller's background thread.
     * Takes ownership of `engineHandlePtr` and destroys it before returning.
     * Returns `null` on success, `"CANCELLED"` if cancelled, or an error description on failure.
     */
    fun runExport(
        engineHandlePtr: Long,
        tempMp4Path: String,
        exportWidth: Int,
        exportHeight: Int,
        fps: Int,
        durationUs: Long,
        imageAssetKeys: LongArray,
        assetProvider: MediaAssetProvider,
        callback: ExportProgressCallback,
    ): String? {
        return nativeRunExport(
            engineHandlePtr,
            tempMp4Path,
            exportWidth,
            exportHeight,
            fps,
            durationUs,
            imageAssetKeys,
            assetProvider,
            callback,
        )
    }

    private external fun nativeRunExport(
        engineHandlePtr: Long,
        tempMp4Path: String,
        exportWidth: Int,
        exportHeight: Int,
        fps: Int,
        durationUs: Long,
        imageAssetKeys: LongArray,
        assetProvider: MediaAssetProvider,
        callback: ExportProgressCallback,
    ): String?
}
