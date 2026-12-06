package id.ryzaru.effect.bridge

import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface

/**
 * Bridges Android SurfaceTexture + OnFrameAvailableListener onto a background HandlerThread
 * so C++ MediaHAL can consume zero-copy AMediaCodec OES frames without Binder race conditions
 * on both 60fps Preview (non-blocking) and Exact-Frame Export (deterministic wait).
 */
class OesSurfaceBridge(texId: Int) : SurfaceTexture.OnFrameAvailableListener {

    private val waiterThread = HandlerThread("AetherOesWaiter").apply { start() }
    private val surfaceTexture = SurfaceTexture(texId).apply {
        setOnFrameAvailableListener(this@OesSurfaceBridge, Handler(waiterThread.looper))
    }
    private val surface = Surface(surfaceTexture)

    private val lock = Object()
    private var pendingFrames = 0
    private var hasUpdatedOnce = false
    private var released = false

    fun getSurface(): Surface = surface

    override fun onFrameAvailable(st: SurfaceTexture?) {
        synchronized(lock) {
            pendingFrames += 1
            lock.notifyAll()
        }
    }

    /** Non-blocking update for 60fps preview thread (always safe on owning EGL thread). */
    fun consumePendingFrame(outMatrix: FloatArray): Boolean {
        val shouldUpdate = synchronized(lock) {
            if (released) return false
            if (pendingFrames > 0) {
                pendingFrames = 0
                true
            } else {
                false
            }
        }
        if (shouldUpdate) {
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(outMatrix)
            hasUpdatedOnce = true
            return true
        }
        if (hasUpdatedOnce) {
            surfaceTexture.getTransformMatrix(outMatrix)
            return true
        }
        return false
    }

    /** Deterministic wait for Export and Scrub Seek until Binder delivers the rendered frame. */
    fun awaitAndUpdate(timeoutMs: Int, outMatrix: FloatArray): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(1)
        val gotNew = synchronized(lock) {
            while (!released && pendingFrames == 0) {
                val rem = deadline - System.currentTimeMillis()
                if (rem <= 0) break
                try {
                    lock.wait(rem)
                } catch (_: InterruptedException) {
                    break
                }
            }
            if (!released && pendingFrames > 0) {
                pendingFrames = 0
                true
            } else {
                false
            }
        }
        if (gotNew) {
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(outMatrix)
            hasUpdatedOnce = true
            return true
        }
        if (hasUpdatedOnce) {
            surfaceTexture.getTransformMatrix(outMatrix)
            return true
        }
        return false
    }

    fun release() {
        synchronized(lock) {
            if (released) return
            released = true
            lock.notifyAll()
        }
        runCatching { surface.release() }
        runCatching { surfaceTexture.setOnFrameAvailableListener(null) }
        runCatching { surfaceTexture.release() }
        runCatching { waiterThread.quitSafely() }
    }
}
