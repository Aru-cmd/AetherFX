package id.ryzaru.effect

import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Process
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import kotlin.system.exitProcess

class AetherApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Never install crash interceptor inside the isolated :crash reporter process.
        if (getProcessName().endsWith(":crash")) {
            return
        }
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val trace = formatCrashReport(thread, throwable)
                runCatching {
                    File(filesDir, "last_crash.txt").writeText(trace)
                }
                val intent = Intent(this, CrashActivity::class.java).apply {
                    putExtra(CrashActivity.EXTRA_STACKTRACE, trace)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                startActivity(intent)
                Process.killProcess(Process.myPid())
                exitProcess(10)
            } catch (_: Throwable) {
                previousHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    companion object {
        fun formatCrashReport(thread: Thread, throwable: Throwable): String {
            val sw = StringWriter()
            val pw = PrintWriter(sw)
            pw.println("AetherFX Crash Report (v0.0.1-alpha)")
            pw.println("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT})")
            pw.println("ABIs: ${Build.SUPPORTED_ABIS.joinToString()}")
            pw.println("Thread: ${thread.name}")
            pw.println("---")
            throwable.printStackTrace(pw)
            pw.flush()
            return sw.toString()
        }
    }
}
