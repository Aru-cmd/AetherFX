package id.ryzaru.effect.bridge

import android.view.Surface
import id.ryzaru.effect.bridge.uniffi.AetherEngine
import id.ryzaru.effect.bridge.uniffi.StateChangeCallback
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Unified Android bridge combining:
 * - Mozilla UniFFI (`uiEngine`) for Edit Commands, Timeline/Inspector Read-Models & StateFlow updates.
 * - C++20 RenderHAL JNI (`nativePtr`) driven by a dedicated render command queue sharing the exact
 *   same Arc-backed lock-free `EngineCore`.
 */
class EngineSession : AutoCloseable {

    val uiEngine: AetherEngine = AetherEngine()

    private val _stateVersion = MutableStateFlow(uiEngine.getStateVersion())
    val stateVersion: StateFlow<Long> = _stateVersion.asStateFlow()

    private var nativePtr: Long

    init {
        val sharedRenderHandle = uiEngine.createRenderHandle()
        nativePtr = nativeCreate(sharedRenderHandle)
        uiEngine.registerStateListener(object : StateChangeCallback {
            override fun onStateChanged(stateVersion: Long) {
                _stateVersion.value = stateVersion
                requestRedraw()
            }
        })
    }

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

    fun setPlaying(playing: Boolean) {
        if (nativePtr != 0L) {
            nativeSetPlaying(nativePtr, playing)
        }
    }

    fun seekTo(timeUs: Long) {
        if (nativePtr != 0L) {
            nativeSeekTo(nativePtr, timeUs)
        }
    }

    fun requestRedraw() {
        if (nativePtr != 0L) {
            nativeRequestRedraw(nativePtr)
        }
    }

    fun getRenderFps(): Float {
        return if (nativePtr != 0L) nativeGetFps(nativePtr) else 0f
    }

    fun getPlayheadUs(): Long {
        return if (nativePtr != 0L) nativeGetPlayheadUs(nativePtr) else 0L
    }

    fun isPlaying(): Boolean {
        return if (nativePtr != 0L) nativeIsPlaying(nativePtr) else false
    }

    fun setLoopDurationUs(durationUs: Long) {
        if (nativePtr != 0L) {
            nativeSetLoopDurationUs(nativePtr, durationUs)
        }
    }

    override fun close() {
        val ptr = nativePtr
        if (ptr != 0L) {
            nativePtr = 0L
            uiEngine.clearStateListeners()
            nativeDestroy(ptr)
            uiEngine.close()
        }
    }

    private external fun nativeCreate(engineHandlePtr: Long): Long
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

    companion object {
        init {
            System.loadLibrary("aether_engine_ffi")
            System.loadLibrary("aether_jni")
        }
    }
}
