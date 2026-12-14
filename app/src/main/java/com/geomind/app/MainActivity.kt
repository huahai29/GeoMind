package com.geomind.app

import android.content.Intent
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.view.WindowManager
import android.net.Uri
import android.os.BadParcelableException
import android.os.Bundle
import android.os.Parcelable
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.core.content.IntentCompat
import com.geomind.app.ui.GeoMindApp
import com.geomind.app.ui.theme.GeoMindTheme
import com.geomind.app.viewmodel.GeoMindViewModel
import java.util.UUID

class MainActivity : ComponentActivity() {

    private val viewModel: GeoMindViewModel by viewModels()
    private var lockEnabled by mutableStateOf(false)
    private var needsUnlock by mutableStateOf(false)
    private var authSignal: CancellationSignal? = null
    private var afterAuth: (() -> Unit)? = null
    private var lastShareId: String? = null
    private val verifyPin = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        finishAuth(it.resultCode == RESULT_OK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lockEnabled = PrivacySettings.locked(this)
        needsUnlock = lockEnabled
        if (lockEnabled) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        lastShareId = savedInstanceState?.getString("lastShareId")
        if (savedInstanceState == null || lastShareId != null) receiveShare(intent, lastShareId)
        if (!needsUnlock) viewModel.resumeShares() else viewModel.pauseShares()

        setContent {
            GeoMindTheme {
                val holder = rememberSaveableStateHolder()
                if (needsUnlock) {
                    Surface(Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier.padding(28.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("知途已锁定", style = MaterialTheme.typography.headlineMedium)
                            Spacer(Modifier.height(12.dp))
                            Text("请使用系统身份验证查看事项")
                            Spacer(Modifier.height(24.dp))
                            Button(onClick = {
                                authenticate {
                                    needsUnlock = false
                                    viewModel.resumeShares()
                                }
                            }) { Text("解锁知途") }
                        }
                    }
                } else {
                    holder.SaveableStateProvider("home") {
                        GeoMindApp(viewModel, lockEnabled, ::changeLock)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveShare(intent)
    }

    private fun receiveShare(incoming: Intent?, previousId: String? = null) {
        if (incoming?.action !in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) return
        val sessionId = previousId ?: UUID.randomUUID().toString()
        lastShareId = sessionId
        handleIncomingShare(incoming, sessionId)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("lastShareId", lastShareId)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        viewModel.refreshNotificationAccess()
        // 用户可能在另一个分享入口开启了应用锁。
        val enabled = PrivacySettings.locked(this)
        if (enabled != lockEnabled) {
            lockEnabled = enabled
            needsUnlock = enabled
            if (enabled) {
                viewModel.pauseShares()
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                viewModel.resumeShares()
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    override fun onStop() {
        if (lockEnabled && !isChangingConfigurations) {
            needsUnlock = true
            viewModel.pauseShares()
        }
        super.onStop()
    }

    override fun onDestroy() {
        afterAuth = null
        authSignal?.cancel()
        super.onDestroy()
    }

    private fun changeLock(enabled: Boolean) {
        authenticate {
            PrivacySettings.setLock(this, enabled)
            lockEnabled = enabled
            needsUnlock = false
            viewModel.resumeShares()
            if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun finishAuth(success: Boolean) {
        val action = afterAuth
        afterAuth = null
        authSignal = null
        if (success && !isDestroyed && !isFinishing && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            action?.invoke()
        }
    }

    @Suppress("DEPRECATION")
    private fun authenticate(success: () -> Unit) {
        if (afterAuth != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard?.isDeviceSecure != true) {
            Toast.makeText(this, "请先在系统设置中设置锁屏密码", Toast.LENGTH_LONG).show()
            return
        }
        afterAuth = success
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val signal = CancellationSignal()
                authSignal = signal
                BiometricPrompt.Builder(this)
                    .setTitle("知途身份验证")
                    .setAllowedAuthenticators(
                        android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                            android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                    ).build().authenticate(signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            if (authSignal === signal && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) finishAuth(true)
                            else if (authSignal === signal) finishAuth(false)
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            if (authSignal === signal) finishAuth(false)
                        }
                    })
            } else {
                verifyPin.launch(requireNotNull(keyguard.createConfirmDeviceCredentialIntent("知途身份验证", null)))
            }
        } catch (_: RuntimeException) {
            finishAuth(false)
            Toast.makeText(this, "无法启动系统验证，请检查锁屏设置", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * 支持从 QQ / 微信 / 短信 / 系统相册直接「分享文本或最多 9 张截屏图片到知途」
     */
    private fun handleIncomingShare(intent: Intent?, sessionId: String) {
        if (intent == null) return
        try {
            handleShareIntent(intent, sessionId)
        } catch (_: BadParcelableException) {
            Toast.makeText(this, "无法读取分享内容，请从来源应用重新分享。", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleShareIntent(intent: Intent, sessionId: String) {
        val action = intent.action ?: return
        val mime = intent.type.orEmpty()

        when {
            action == Intent.ACTION_SEND && mime == "text/plain" -> {
                val sharedText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                if (!sharedText.isNullOrBlank()) {
                    viewModel.acceptShare(sessionId, sharedText, emptyList(), authorized = !needsUnlock)
                }
            }

            action == Intent.ACTION_SEND && mime.startsWith("image/") -> {
                val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (uri != null) {
                    viewModel.acceptShare(sessionId, null, listOf(uri), authorized = !needsUnlock)
                }
            }

            action == Intent.ACTION_SEND_MULTIPLE && mime.startsWith("image/") -> {
                val uris = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Parcelable::class.java)
                    ?.filterIsInstance<Uri>()
                if (!uris.isNullOrEmpty()) {
                    viewModel.acceptShare(sessionId, null, uris, authorized = !needsUnlock)
                }
            }
        }
    }
}
