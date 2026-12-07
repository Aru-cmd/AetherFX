package id.ryzaru.effect

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import id.ryzaru.effect.editor.ui.AetherStudioTheme
import id.ryzaru.effect.editor.ui.StudioButton
import id.ryzaru.effect.editor.ui.StudioColors
import java.io.File

class CrashActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        run {
            val voidArgb = StudioColors.BgVoid.toArgb()
            window.statusBarColor = voidArgb
            window.navigationBarColor = voidArgb
        }
        val stacktrace = intent.getStringExtra(EXTRA_STACKTRACE)
            ?: runCatching { File(filesDir, "last_crash.txt").readText() }
                .getOrDefault("No crash stacktrace available.")

        setContent {
            AetherStudioTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = StudioColors.BgCanvas) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "AetherFX Crash Report (Offline)",
                            color = StudioColors.AccentDanger,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            StudioButton(
                                text = "Copy Crash Log",
                                primary = true,
                                onClick = {
                                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("AetherFX Crash Log", stacktrace))
                                    Toast.makeText(this@CrashActivity, "Crash log copied", Toast.LENGTH_SHORT).show()
                                },
                            )
                            StudioButton(
                                text = "Restart App",
                                onClick = {
                                    val restart = Intent(this@CrashActivity, MainActivity::class.java).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                                    }
                                    startActivity(restart)
                                    finish()
                                },
                            )
                        }
                        Text(
                            text = stacktrace,
                            color = StudioColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .background(StudioColors.BgPanel)
                                .padding(12.dp)
                                .verticalScroll(rememberScrollState()),
                        )
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_STACKTRACE = "extra_stacktrace"
    }
}
