package com.geomind.app

import android.content.Intent
import android.net.Uri
import android.os.BadParcelableException
import android.os.Bundle
import android.os.Parcelable
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import com.geomind.app.ui.GeoMindApp
import com.geomind.app.ui.theme.GeoMindTheme
import com.geomind.app.viewmodel.GeoMindViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: GeoMindViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIncomingShare(intent)

        setContent {
            GeoMindTheme {
                GeoMindApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShare(intent)
    }

    /**
     * 支持从 QQ / 微信 / 短信 / 系统相册直接「分享文本或最多 9 张截屏图片到知途」
     */
    private fun handleIncomingShare(intent: Intent?) {
        if (intent == null) return
        try {
            handleShareIntent(intent)
        } catch (_: BadParcelableException) {
            Toast.makeText(this, "无法读取分享内容，请从来源应用重新分享。", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleShareIntent(intent: Intent) {
        val action = intent.action ?: return
        val mime = intent.type.orEmpty()

        when {
            action == Intent.ACTION_SEND && mime == "text/plain" -> {
                val sharedText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                if (!sharedText.isNullOrBlank()) {
                    viewModel.analyzeIncomingText(
                        rawText = sharedText,
                        sourceApp = "系统分享文本"
                    )
                }
            }

            action == Intent.ACTION_SEND && mime.startsWith("image/") -> {
                val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (uri != null) {
                    viewModel.analyzeScreenshotUris(
                        uris = listOf(uri),
                        sourcePrefix = "系统分享截屏"
                    )
                }
            }

            action == Intent.ACTION_SEND_MULTIPLE && mime.startsWith("image/") -> {
                val uris = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Parcelable::class.java)
                    ?.filterIsInstance<Uri>()
                if (!uris.isNullOrEmpty()) {
                    viewModel.analyzeScreenshotUris(
                        uris = uris,
                        sourcePrefix = "系统批量分享截屏"
                    )
                }
            }
        }
    }
}
