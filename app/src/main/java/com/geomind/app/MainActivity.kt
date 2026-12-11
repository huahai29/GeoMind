package com.geomind.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import com.geomind.app.ui.GeoMindApp
import com.geomind.app.ui.theme.GeoMindTheme
import com.geomind.app.viewmodel.GeoMindViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: GeoMindViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingShare(intent)

        setContent {
            GeoMindTheme {
                GeoMindApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShare(intent)
    }

    /**
     * 支持从 QQ / 微信 / 短信长按文本直接「分享到知途」进入解析 Diff 确认
     */
    private fun handleIncomingShare(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                viewModel.analyzeIncomingText(
                    rawText = sharedText,
                    sourceApp = "系统分享文本"
                )
            }
        }
    }
}
