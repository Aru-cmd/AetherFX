package id.ryzaru.effect.export

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import id.ryzaru.effect.bridge.ExportBridge
import id.ryzaru.effect.bridge.ExportProgressCallback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/**
 * Android Foreground Service executing deterministic WYSIWYG MP4 Export (ADR-004, ADR-007).
 * - API 35+: `FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING`
 * - API 29..34: `FOREGROUND_SERVICE_TYPE_DATA_SYNC`
 * - API 28 (Android 9 / ASUS ZenFone Max Pro M1): 2-arg `startForeground(id, notification)`
 */
class ExportService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL_EXPORT -> {
                ExportController.cancelFlag.set(true)
                return START_NOT_STICKY
            }
            ACTION_START_EXPORT -> {
                val spec = ExportController.pendingSpec.getAndSet(null)
                if (spec == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                enterForeground(buildProgressNotification(0, "Preparing export..."))
                launchExportJob(spec)
                return START_NOT_STICKY
            }
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    private fun enterForeground(notification: Notification) {
        when {
            Build.VERSION.SDK_INT >= 35 -> {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING,
                )
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            }
            else -> {
                // API 28 (Android 9) only has the 2-argument startForeground overload
                startForeground(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun launchExportJob(spec: ExportJobSpec) {
        scope.launch {
            val exportDir = File(cacheDir, "exports").apply { mkdirs() }
            val tempFile = File(exportDir, "aether_export_${System.currentTimeMillis()}.mp4")
            try {
                val error = ExportBridge.runExport(
                    engineHandlePtr = spec.engineHandlePtr,
                    tempMp4Path = tempFile.absolutePath,
                    exportWidth = spec.width,
                    exportHeight = spec.height,
                    fps = spec.fps,
                    durationUs = spec.durationUs,
                    imageAssetKeys = spec.imageAssetKeys,
                    assetProvider = spec.assetProvider,
                    callback = object : ExportProgressCallback {
                        override fun onProgress(progressPct: Int, currentFrame: Int, totalFrames: Int) {
                            ExportController.updateState(
                                ExportJobState.Running(progressPct, currentFrame, totalFrames)
                            )
                            updateNotification(
                                buildProgressNotification(
                                    progressPct,
                                    "Rendering ${spec.width}x${spec.height} ($progressPct%)",
                                )
                            )
                        }

                        override fun isCancelled(): Boolean = ExportController.cancelFlag.get()
                    },
                )

                when {
                    error == "CANCELLED" -> {
                        ExportController.updateState(ExportJobState.Cancelled)
                        postCompletionNotification("Export Cancelled", "MP4 export was cancelled.", null)
                    }
                    error != null -> {
                        Log.e(TAG, "Export failed: $error")
                        ExportController.updateState(ExportJobState.Failed(error))
                        postCompletionNotification("Export Failed", error, null)
                    }
                    else -> {
                        copyTempToDestination(tempFile, spec.outputUri)
                        ExportController.updateState(ExportJobState.Completed(spec.outputUri))
                        postCompletionNotification(
                            "Export Complete",
                            "Saved ${spec.width}x${spec.height} @ ${spec.fps}fps MP4",
                            spec.outputUri,
                        )
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Export crashed", t)
                val msg = t.message ?: t.javaClass.simpleName
                ExportController.updateState(ExportJobState.Failed(msg))
                postCompletionNotification("Export Failed", msg, null)
            } finally {
                if (tempFile.exists()) {
                    tempFile.delete()
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun copyTempToDestination(tempFile: File, outputUri: Uri) {
        check(tempFile.exists() && tempFile.length() > 0L) {
            "Exported MP4 file is empty"
        }
        val outStream = contentResolver.openOutputStream(outputUri, "wt")
            ?: contentResolver.openOutputStream(outputUri)
            ?: error("Unable to open output stream for selected destination")
        outStream.use { dst ->
            tempFile.inputStream().use { src ->
                src.copyTo(dst, bufferSize = 64 * 1024)
            }
            dst.flush()
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "AetherFX Export",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Background MP4 video rendering progress"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildProgressNotification(progressPct: Int, text: String): Notification {
        val cancelIntent = Intent(this, ExportService::class.java).apply {
            action = ACTION_CANCEL_EXPORT
        }
        val cancelPending = PendingIntent.getService(
            this,
            101,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("AetherFX Exporting MP4")
            .setContentText(text)
            .setProgress(100, progressPct.coerceIn(0, 100), progressPct == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPending)
            .build()
    }

    private fun updateNotification(notification: Notification) {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(NOTIFICATION_ID, notification)
    }

    private fun postCompletionNotification(title: String, message: String, videoUri: Uri?) {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(message)
            .setAutoCancel(true)

        if (videoUri != null) {
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(videoUri, "video/mp4")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val pi = PendingIntent.getActivity(
                this,
                102,
                viewIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.setContentIntent(pi)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(NOTIFICATION_ID + 1, builder.build())
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "AetherExportService"
        private const val CHANNEL_ID = "aether_export_channel"
        private const val NOTIFICATION_ID = 2001

        const val ACTION_START_EXPORT = "id.ryzaru.effect.export.START"
        const val ACTION_CANCEL_EXPORT = "id.ryzaru.effect.export.CANCEL"
    }
}
