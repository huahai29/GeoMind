package com.geomind.app.service

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.geomind.app.BuildConfig
import com.geomind.app.engine.DeepSeekConfig
import com.geomind.app.engine.DeepSeekL2Parser
import com.geomind.app.engine.HybridTaskParseRouter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.IOException
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object NotificationCloudSettings {
    private const val PREFS = "geomind_notification_cloud"
    private const val KEY_ALIAS = "geomind_notification_relay_token"
    private const val TOKEN = "encrypted_token"
    private const val ENDPOINT = "endpoint"
    private const val IMPORT_CONSENT = "imports_consent_v2"
    private const val PAUSED = "custom_paused"
    private val _savedCustom = MutableStateFlow<String?>(null)
    val savedCustom = _savedCustom.asStateFlow()
    private val _imports = MutableStateFlow<Boolean?>(null)
    val imports = _imports.asStateFlow()

    fun importConsent(context: Context): Boolean? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return if (prefs.contains(IMPORT_CONSENT)) prefs.getBoolean(IMPORT_CONSENT, false) else null
    }

    @Synchronized
    fun setImportConsent(context: Context, allowed: Boolean) {
        if (_imports.value != allowed) importGate.invalidate()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(IMPORT_CONSENT, allowed).apply()
        _imports.value = allowed
    }

    internal val importGate = ImportCaptureGate()

    internal fun importTicket(allowCloud: Boolean = true) = importGate.snapshot { allowCloud && _imports.value == true }

    @Synchronized
    internal fun isImportConnectionCurrent(ticket: ImportCaptureGate.Ticket, connection: Connection) =
        _imports.value == true && active === connection && importGate.allowsCloud(ticket)

    private const val MANAGED_ENABLED = "managed_enabled"

    class Connection(val endpoint: String, val router: HybridTaskParseRouter, private val client: OkHttpClient,
        private val enabled: AtomicBoolean, private val managedToken: ManagedRelayToken?) {
        fun close() {
            enabled.set(false)
            client.dispatcher.cancelAll()
            managedToken?.cancel()
        }
    }

    private val _endpoint = MutableStateFlow<String?>(null)
    val endpoint = _endpoint.asStateFlow()
    private var initialized = false
    private var active: Connection? = null
    private var relayRevision = 0L

    @Synchronized
    fun connection(context: Context): Connection? {
        if (!initialized) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val address = prefs.getString(ENDPOINT, null)
            val ciphertext = prefs.getString(TOKEN, null)
            _savedCustom.value = address
            _imports.value = importConsent(context)
            runCatching {
                when {
                    prefs.getBoolean(MANAGED_ENABLED, false) -> managedConnection()
                    prefs.getBoolean(PAUSED, false) -> null
                    address != null && ciphertext != null -> makeConnection(address, decrypt(address, ciphertext))
                    else -> null
                }
            }.onSuccess(::activate)
                .onFailure { Log.w("GeoMindCloud", "Saved relay configuration unavailable") }
            initialized = true
        }
        return active
    }

    fun enableManaged(context: Context) {
        val revision = synchronized(this) { ++relayRevision }
        val connection = managedConnection(verify = true)
        try {
            synchronized(this) {
                check(relayRevision == revision) { "云解析设置已变化" }
                check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .remove(ENDPOINT).remove(TOKEN).remove(PAUSED).putBoolean(MANAGED_ENABLED, true)
                    .putBoolean(IMPORT_CONSENT, false).commit()) { "无法保存云解析设置" }
                importGate.invalidate()
                _savedCustom.value = null
                _imports.value = false
                activate(connection)
                initialized = true
            }
        } catch (error: Exception) {
            connection.close()
            throw error
        }
    }

    @Synchronized
    fun configure(context: Context, address: String, userToken: String) {
        val url = requireNotNull(address.trim().toHttpUrlOrNull()) { "请输入完整的 HTTPS 代理地址" }
        require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.query == null &&
            url.fragment == null && url.host != "deepseek.com" && !url.host.endsWith(".deepseek.com")) {
            "请使用团队的 HTTPS 代理地址"
        }
        val endpoint = url.toString()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val token = if (userToken.isBlank() && canResumeRelay(prefs.getString(ENDPOINT, null), endpoint)) {
            decrypt(endpoint, checkNotNull(prefs.getString(TOKEN, null)))
        } else userToken.trim()
        require(token.length in 1..4096 && token.all { it.code in 33..126 }) { "请输入有效的代理访问令牌" }
        val encrypted = encrypt(endpoint, token)
        check(prefs.edit().remove(MANAGED_ENABLED).remove(PAUSED).putBoolean(IMPORT_CONSENT, false)
            .putString(ENDPOINT, endpoint).putString(TOKEN, encrypted).commit()) { "无法保存代理配置" }
        relayRevision++
        importGate.invalidate()
        _savedCustom.value = endpoint
        _imports.value = false
        activate(makeConnection(endpoint, token))
        initialized = true
    }

    @Synchronized
    fun disable(context: Context, retainCustom: Boolean = false) {
        relayRevision++
        importGate.invalidate()
        activate(null)
        initialized = true
        _imports.value = false
        val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (retainCustom && _savedCustom.value != null) {
            edit.putBoolean(PAUSED, true).putBoolean(IMPORT_CONSENT, false)
        } else {
            _savedCustom.value = null
            edit.clear()
        }
        check(edit.commit()) { "无法保存关闭状态" }
    }

    @Synchronized
    fun isCurrent(connection: Connection) = active === connection

    @Synchronized
    fun publishIfCurrent(connection: Connection, publish: () -> Unit): Boolean {
        if (active !== connection) return false
        publish()
        return true
    }

    private fun activate(connection: Connection?) {
        if (active != null) NotificationCaptureStore.invalidateCaptures()
        active?.close()
        active = connection
        _endpoint.value = connection?.endpoint
    }

    private fun managedConnection(verify: Boolean = false): Connection {
        val endpoint = checkNotNull(BuildConfig.NOTIFICATION_RELAY_URL.toHttpUrlOrNull())
        check(endpoint.isHttps)
        val token = ManagedRelayToken(endpoint, DeepSeekL2Parser.defaultHttpClient(timeoutSeconds = 4))
        // 用户主动开启时多等一会儿；后台续期仍用原来的 4 秒。
        if (verify) token.get(timeoutSeconds = 8)
        return makeConnection(endpoint.toString(), "", token)
    }

    private fun makeConnection(endpoint: String, token: String, managedToken: ManagedRelayToken? = null): Connection {
        val config = DeepSeekConfig(apiKey = token, endpointUrl = endpoint, timeoutSeconds = 8)
        val enabled = AtomicBoolean(true)
        val client = DeepSeekL2Parser.defaultHttpClient(config.timeoutSeconds).newBuilder().addInterceptor { chain ->
            if (!enabled.get()) throw IOException("云解析已关闭")
            val request = chain.request()
            val response = chain.proceed(request)
            if (response.code == 401) managedToken?.invalidate(request.header("Authorization"))
            response
        }.build()
        val parser = DeepSeekL2Parser(config, client = client, accessToken = {
            if (!enabled.get()) throw IOException("云解析已关闭")
            managedToken?.awaitToken() ?: token
        })
        return Connection(endpoint, HybridTaskParseRouter(l2Parser = parser), client, enabled, managedToken)
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun encrypt(endpoint: String, token: String): String {
        val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
        ).apply {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key)
            updateAAD(endpoint.toByteArray())
        }
        val payload = cipher.doFinal(token.toByteArray())
        return listOf(cipher.iv, payload).joinToString(":") { Base64.encodeToString(it, Base64.NO_WRAP) }
    }

    private fun decrypt(endpoint: String, encrypted: String): String {
        val (iv, payload) = encrypted.split(':', limit = 2).map { Base64.decode(it, Base64.NO_WRAP) }
        val key = keyStore().getKey(KEY_ALIAS, null) as SecretKey
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            updateAAD(endpoint.toByteArray())
        }.doFinal(payload).toString(Charsets.UTF_8)
    }
}

/** 只允许为完全相同的已保存地址恢复凭据；修改代理地址必须重新输入。 */
internal fun canResumeRelay(savedEndpoint: String?, target: String) =
    target.isNotBlank() && savedEndpoint == target
