package id.ryzaru.effect.bridge

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaCodecList
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES30
import android.os.Build
import java.util.concurrent.atomic.AtomicReference

data class DeviceCapabilities(
    val tier: Int,
    val glesMajor: Int,
    val glesMinor: Int,
    val hasVulkan11: Boolean,
    val hasFp16Fbo: Boolean,
    val hasComputeShader: Boolean,
    val maxTextureSize: Int,
    val maxHwDecoders: Int,
    val totalRamMb: Int,
    val forceUnlockOverride: Boolean = false,
) {
    val tierLabel: String
        get() = when (tier) {
            3 -> "Tier 3 (High-End / Flagship)"
            2 -> "Tier 2 (Mid-Range)"
            else -> "Tier 1 (Entry / Android 9+)"
        }
}

/**
 * Probes real hardware capabilities on Android 9+ (API 28+) without guessing from device brand names.
 */
object DeviceCapabilityProbe {

    fun probe(context: Context, forceUnlockOverride: Boolean = false): DeviceCapabilities {
        val totalRamMb = runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            (memInfo.totalMem / (1024L * 1024L)).toInt().coerceAtLeast(1024)
        }.getOrDefault(3072)

        val glesInfo = probeGlesCapabilities()
        val maxHwDecoders = probeMaxHwVideoDecoders()
        val hasVulkan11 = probeSafeVulkan11(context, glesInfo.renderer)

        val raw = DeviceCapabilities(
            tier = 1,
            glesMajor = glesInfo.major,
            glesMinor = glesInfo.minor,
            hasVulkan11 = hasVulkan11,
            hasFp16Fbo = glesInfo.hasFp16Fbo,
            hasComputeShader = glesInfo.major > 3 || (glesInfo.major == 3 && glesInfo.minor >= 1),
            maxTextureSize = glesInfo.maxTextureSize,
            maxHwDecoders = maxHwDecoders,
            totalRamMb = totalRamMb,
            forceUnlockOverride = forceUnlockOverride,
        )

        val computedTier = when {
            forceUnlockOverride -> 3
            raw.totalRamMb >= 7500 && raw.hasFp16Fbo && (raw.hasComputeShader || raw.hasVulkan11) && raw.maxHwDecoders >= 6 -> 3
            raw.totalRamMb >= 5000 && raw.maxHwDecoders >= 4 -> 2
            else -> 1
        }
        return raw.copy(tier = computedTier)
    }

    private fun probeMaxHwVideoDecoders(): Int {
        return try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val avcCaps = list.codecInfos
                .filter { !it.isEncoder }
                .firstOrNull { info ->
                    val name = info.name.lowercase()
                    val isHw = !name.startsWith("omx.google.") && !name.startsWith("c2.android.")
                    isHw && info.supportedTypes.any { it.equals("video/avc", ignoreCase = true) }
                }
                ?.getCapabilitiesForType("video/avc")
            (avcCaps?.maxSupportedInstances ?: 3).coerceIn(2, 16)
        } catch (_: Throwable) {
            3
        }
    }

    private fun probeSafeVulkan11(context: Context, gpuRenderer: String): Boolean {
        return try {
            if (!context.packageManager.hasSystemFeature(
                    PackageManager.FEATURE_VULKAN_HARDWARE_VERSION,
                    0x00401000
                )
            ) {
                return false
            }
            // Conservative driver blacklist on Android 9/10 legacy GPUs (Spec 01 §2.2)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                val r = gpuRenderer.lowercase()
                if (r.contains("mali-g71") || r.contains("mali-t8") || r.contains("adreno (tm) 5")) {
                    return false
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private data class GlesProbeResult(
        val major: Int,
        val minor: Int,
        val hasFp16Fbo: Boolean,
        val maxTextureSize: Int,
        val renderer: String,
    )

    private fun probeGlesCapabilities(): GlesProbeResult {
        val fallback = GlesProbeResult(3, 0, false, 4096, "unknown")
        val resultRef = AtomicReference(fallback)
        val probeThread = Thread(
            {
                runCatching {
                    resultRef.set(probeGlesCapabilitiesInternal(fallback))
                }
            },
            "AetherGlesProbe"
        )
        return try {
            probeThread.start()
            probeThread.join(1500L)
            resultRef.get()
        } catch (_: Throwable) {
            fallback
        }
    }

    /**
     * Runs strictly on a dedicated background thread and NEVER calls EGL14.eglTerminate()
     * on EGL_DEFAULT_DISPLAY, which is shared process-wide with Android's HWUI RenderThread.
     */
    private fun probeGlesCapabilitiesInternal(fallback: GlesProbeResult): GlesProbeResult {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) {
            return fallback
        }
        val vers = IntArray(2)
        if (!EGL14.eglInitialize(display, vers, 0, vers, 1)) {
            return fallback
        }

        var ctx = EGL14.EGL_NO_CONTEXT
        var surf = EGL14.EGL_NO_SURFACE
        try {
            val cfgAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, 0x0040, // EGL_OPENGL_ES3_BIT
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numCfg = IntArray(1)
            if (!EGL14.eglChooseConfig(display, cfgAttribs, 0, configs, 0, 1, numCfg, 0) || numCfg[0] < 1) {
                return fallback
            }
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            ctx = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            val pbufAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
            surf = EGL14.eglCreatePbufferSurface(display, configs[0], pbufAttribs, 0)
            if (ctx == EGL14.EGL_NO_CONTEXT || surf == EGL14.EGL_NO_SURFACE) {
                return fallback
            }
            if (!EGL14.eglMakeCurrent(display, surf, surf, ctx)) {
                return fallback
            }

            val major = IntArray(1)
            val minor = IntArray(1)
            val maxTex = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_MAJOR_VERSION, major, 0)
            GLES30.glGetIntegerv(GLES30.GL_MINOR_VERSION, minor, 0)
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTex, 0)
            val exts = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
            val renderer = GLES30.glGetString(GLES30.GL_RENDERER) ?: "unknown"
            val hasFp16 = exts.contains("GL_EXT_color_buffer_float") || exts.contains("GL_EXT_color_buffer_half_float")

            return GlesProbeResult(
                major = major[0].coerceAtLeast(3),
                minor = minor[0].coerceAtLeast(0),
                hasFp16Fbo = hasFp16,
                maxTextureSize = maxTex[0].coerceIn(2048, 16384),
                renderer = renderer,
            )
        } finally {
            EGL14.eglMakeCurrent(
                display,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT
            )
            if (surf != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(display, surf)
            }
            if (ctx != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(display, ctx)
            }
            EGL14.eglReleaseThread()
        }
    }
}
