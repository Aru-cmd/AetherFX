package id.ryzaru.effect.bridge

import android.view.Surface

/**
 * Thin Kotlin wrapper over JNI NativeSession (Rust Core + C++20 RenderHAL).
 */
class EngineSession : AutoCloseable {

    private var nativePtr: Long = nativeCreate()

    fun applyCapabilities(caps: DeviceCapabilities): Int {
        check(nativePtr != 0L) { "EngineSession already closed" }
        return nativeSetCapabilities(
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
    }

    fun attachSurface(surface: Surface, width: Int, height: Int) {
        if (nativePtr != 0L) {
            nativeAttachSurface(nativePtr, surface, width, height)
        }
    }

    fun resizeSurface(width: Int, height: Int) {
        if (nativePtr != 0L) {
            nativeResizeSurface(nativePtr, width, height)
        }
    }

    fun detachSurface() {
        if (nativePtr != 0L) {
            nativeDetachSurface(nativePtr)
        }
    }

    fun getRenderFps(): Float {
        return if (nativePtr != 0L) nativeGetFps(nativePtr) else 0f
    }

    override fun close() {
        val ptr = nativePtr
        if (ptr != 0L) {
            nativePtr = 0L
            nativeDestroy(ptr)
        }
    }

    private external fun nativeCreate(): Long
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
    private external fun nativeGetFps(ptr: Long): Float

    companion object {
        init {
            System.loadLibrary("aether_engine_ffi")
            System.loadLibrary("aether_jni")
        }
    }
}
