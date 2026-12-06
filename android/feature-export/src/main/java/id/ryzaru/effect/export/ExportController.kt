package id.ryzaru.effect.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import id.ryzaru.effect.bridge.EngineSession
import id.ryzaru.effect.bridge.MediaAssetProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

sealed class ExportJobState {
    data object Idle : ExportJobState()
    data class Running(
        val progressPct: Int,
        val currentFrame: Int,
        val totalFrames: Int,
    ) : ExportJobState()

    data class Completed(val outputUri: Uri) : ExportJobState()
    data class Failed(val message: String) : ExportJobState()
    data object Cancelled : ExportJobState()
}

data class ExportJobSpec(
    val engineHandlePtr: Long,
    val outputUri: Uri,
    val width: Int,
    val height: Int,
    val fps: Int,
    val durationUs: Long,
    val imageAssetKeys: LongArray,
    val assetProvider: MediaAssetProvider,
)

/**
 * In-process coordinator between Compose UI (`:feature-editor`) and Foreground `ExportService`.
 */
object ExportController {

    private val _state = MutableStateFlow<ExportJobState>(ExportJobState.Idle)
    val state: StateFlow<ExportJobState> = _state.asStateFlow()

    internal val pendingSpec = AtomicReference<ExportJobSpec?>(null)
    internal val cancelFlag = AtomicBoolean(false)

    fun startExport(
        context: Context,
        session: EngineSession,
        outputUri: Uri,
        exportWidth: Int,
        exportHeight: Int,
        fps: Int,
        durationUs: Long,
    ): Boolean {
        if (_state.value is ExportJobState.Running) {
            return false
        }
        cancelFlag.set(false)

        // Pause preview playback to dedicate hardware codecs & GPU bandwidth to export
        session.setPlaying(false)

        val imageKeys = session.uiEngine
            .listProjectAssets()
            .filter { it.kind == "image" }
            .map { it.assetKey56 }
            .toLongArray()

        val spec = ExportJobSpec(
            engineHandlePtr = session.uiEngine.createRenderHandle(),
            outputUri = outputUri,
            width = exportWidth.coerceAtLeast(16) and 1.inv(),
            height = exportHeight.coerceAtLeast(16) and 1.inv(),
            fps = fps.coerceIn(1, 120),
            durationUs = durationUs.coerceAtLeast(100_000L),
            imageAssetKeys = imageKeys,
            assetProvider = session.assetProvider,
        )
        pendingSpec.set(spec)
        _state.value = ExportJobState.Running(0, 0, 0)

        val intent = Intent(context, ExportService::class.java).apply {
            action = ExportService.ACTION_START_EXPORT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
        return true
    }

    fun requestCancel(context: Context) {
        cancelFlag.set(true)
        val intent = Intent(context, ExportService::class.java).apply {
            action = ExportService.ACTION_CANCEL_EXPORT
        }
        runCatching { context.startService(intent) }
    }

    fun dismissTerminalState() {
        if (_state.value !is ExportJobState.Running) {
            _state.value = ExportJobState.Idle
        }
    }

    internal fun updateState(next: ExportJobState) {
        _state.value = next
    }
}
