package app.daynu.social

import app.daynu.R
import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Base64
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.daynu.BuildConfig
import app.daynu.DaynuApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal const val SOCIAL_LIMIT = 1024 * 1024
internal val invitationCode = Regex("[a-fA-F0-9]{32}")

internal object SocialConfig {
    val endpoint = BuildConfig.DAYNU_SOCIAL_URL.trimEnd('/')
    val key = BuildConfig.DAYNU_SOCIAL_KEY
    private val host = BuildConfig.DAYNU_SOCIAL_LINK_HOST
    val enabled = key.isNotBlank() && run {
        val url = Uri.parse(endpoint)
        url.userInfo == null && url.query == null && url.fragment == null && url.path.isNullOrEmpty() &&
            (url.scheme == "https" && !url.host.isNullOrBlank() ||
                BuildConfig.DEBUG && url.scheme == "http" && url.host in setOf("10.0.2.2", "127.0.0.1"))
    }

    fun readInvite(uri: Uri?): String? {
        if (!enabled || host == "invalid.invalid" || uri?.scheme != "https" || uri.host != host ||
            uri.userInfo != null || uri.port != -1 || uri.query != null || uri.fragment != null) return null
        val path = uri.pathSegments
        return if (path.size == 2 && path.first() == "invite") path.last().takeIf(invitationCode::matches) else null
    }

    fun inviteLink(code: String) = if (host == "invalid.invalid") null else "https://$host/invite/$code"
}

internal data class SocialSession(val id: String, val email: String, val access: String, val refresh: String, val expires: Long) {
    fun encode() = json("id" to id, "email" to email, "access" to access, "refresh" to refresh, "expires" to expires)
    companion object {
        fun read(value: JSONObject) = SocialSession(value.getString("id"), value.getString("email"),
            value.getString("access"), value.getString("refresh"), value.getLong("expires"))
        fun fromAuth(value: JSONObject): SocialSession {
            val user = value.getJSONObject("user")
            return SocialSession(user.getString("id"), user.getString("email"), value.getString("access_token"),
                value.getString("refresh_token"), System.currentTimeMillis() / 1000 + value.getLong("expires_in"))
        }
    }
}

@SuppressLint("ApplySharedPref") // Called on IO. Persist token rotation before exposing the new session.
private class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("daynu_social_auth", Context.MODE_PRIVATE)
    private val alias = "daynu.social.session.v1"
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    fun read(): SocialSession? = try {
        prefs.getString("session", null)?.let {
            val bytes = Base64.decode(it, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            SocialSession.read(JSONObject(cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()))
        }
    } catch (_: Exception) {
        clear()
        null
    }

    fun write(session: SocialSession) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(session.encode().toString().encodeToByteArray())
        check(prefs.edit().putString("session", Base64.encodeToString(bytes, Base64.NO_WRAP)).commit())
    }

    fun clear() { prefs.edit().remove("session").commit() }
}

internal fun json(vararg fields: Pair<String, Any?>) = JSONObject().apply {
    fields.forEach { (name, value) -> put(name, value ?: JSONObject.NULL) }
}

internal fun Any?.objects(): List<JSONObject> = (this as? JSONArray)?.let { list ->
    List(list.length()) { list.getJSONObject(it) }
}.orEmpty()

internal class SocialError(val status: Int, message: String) : Exception(message)

internal class SocialClient(context: Context) {
    private companion object {
        val emailLanguageLock = Mutex()
    }

    private val appContext = context.applicationContext
    private val pendingLanguages = appContext.getSharedPreferences("daynu_email_languages", Context.MODE_PRIVATE)
    private val store = SessionStore(context.applicationContext)
    private val lock = Mutex()
    private val preloadLock = Mutex()
    private val state = MutableStateFlow<SocialSession?>(null)
    val session = state.asStateFlow()
    internal val memoryCache = SocialMemoryCache()

    fun queueEmailLanguage(owner: String, locale: String) {
        require(locale in app.daynu.AppLanguage.supported)
        if (state.value?.id == owner) pendingLanguages.edit().putString(owner, locale).apply()
    }

    suspend fun monitorEmailLanguage(owner: String, fallback: String) {
        var synced = syncEmailLanguage(owner, fallback)
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
        callbackFlow {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    trySend(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                }

                override fun onLost(network: Network) {
                    trySend(false)
                }
            }
            connectivity.registerDefaultNetworkCallback(callback)
            awaitClose { connectivity.unregisterNetworkCallback(callback) }
        }.distinctUntilChanged().collect { online ->
            if (online && (!synced || pendingLanguages.contains(owner))) synced = syncEmailLanguage(owner, fallback)
        }
    }

    private suspend fun syncEmailLanguage(owner: String, fallback: String): Boolean = emailLanguageLock.withLock {
        try {
            val access = token(owner)
            val user = exchange("/auth/v1/user", access, method = "GET")
                .decodeToString().let(::JSONObject)
            check(user.optString("id") == owner)
            if (state.value?.id != owner) return@withLock false
            val previous = user.optJSONObject("user_metadata")?.optString("locale")
            val pending = pendingLanguages.getString(owner, null)
            val desired = pending ?: fallback.takeIf { previous !in app.daynu.AppLanguage.supported } ?: return@withLock true
            if (desired != previous) {
                request("/auth/v1/user", json("data" to json("locale" to desired)), access, method = "PUT")
            }
            if (pending != null && pendingLanguages.getString(owner, null) == pending) {
                pendingLanguages.edit().remove(owner).apply()
            }
            true
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
    }

    private fun syncSpace(session: SocialSession?) {
        memoryCache.clearIfNot(session?.id)
        (appContext as? DaynuApp)?.spaceManager?.switchToUser(session?.id)
    }

    internal suspend fun preloadFeed(owner: String, force: Boolean = false): SocialPreloadSnapshot? = preloadLock.withLock {
        if (state.value?.id != owner) return@withLock null
        val existing = memoryCache.get(owner)
        if (!force && existing != null && existing.isFresh(memoryCache.currentTimeMs())) {
            return@withLock existing
        }
        val fresh = fetchFeedSnapshot(owner, includeActivityFull = false)
        if (state.value?.id == owner) {
            memoryCache.put(fresh)
            fresh
        } else {
            memoryCache.clear()
            null
        }
    }

    suspend fun restore() = withContext(Dispatchers.IO) {
        lock.withLock {
            val loaded = store.read()
            state.value = loaded
            syncSpace(loaded)
        }
    }

    private suspend fun saveSession(session: SocialSession) = withContext(Dispatchers.IO) {
        lock.withLock {
            store.write(session)
            state.value = session
            syncSpace(session)
        }
    }

    suspend fun signIn(email: String, password: String) {
        val response = try {
            request("/auth/v1/token?grant_type=password", json("email" to email, "password" to password))
        } catch (error: SocialError) {
            if (error.status in setOf(400, 401, 403)) {
                throw SocialError(error.status, app.daynu.AppLanguage.context(appContext).getString(R.string.auth_failed))
            }
            throw error
        }
        saveSession(SocialSession.fromAuth(response as JSONObject))
    }

    suspend fun signInWithGoogle(idToken: String, nonce: String) {
        val response = request("/auth/v1/token?grant_type=id_token",
            json("provider" to "google", "id_token" to idToken, "nonce" to nonce))
        saveSession(SocialSession.fromAuth(response as JSONObject))
    }

    suspend fun register(email: String, password: String, locale: String) {
        request("/auth/v1/signup", json("email" to email, "password" to password, "data" to json("locale" to locale)))
    }

    suspend fun resendRegistration(email: String) {
        request("/auth/v1/resend", json("email" to email, "type" to "signup"))
    }

    suspend fun verifyRegistration(email: String, code: String) {
        saveSession(verifyCode(email, code, "email"))
    }

    suspend fun requestRecovery(email: String) {
        request("/auth/v1/recover", json("email" to email))
    }

    suspend fun resetPassword(email: String, code: String, password: String, owner: String?) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (state.value?.id != owner) throw SocialError(403, app.daynu.AppLanguage.context(appContext).getString(R.string.social_owner_changed))
                val verified = verifyCode(email, code, "recovery")
                if (owner != null && verified.id != owner) throw SocialError(403, app.daynu.AppLanguage.context(appContext).getString(R.string.social_owner_changed))
                request("/auth/v1/user", json("password" to password), verified.access, method = "PUT")
                store.write(verified)
                state.value = verified
                syncSpace(verified)
            }
        }

    private suspend fun verifyCode(email: String, code: String, type: String): SocialSession =
        SocialSession.fromAuth(request("/auth/v1/verify",
            json("email" to email, "token" to code, "type" to type)) as JSONObject)

    suspend fun sendCode(email: String, create: Boolean) {
        request("/auth/v1/otp", json("email" to email, "create_user" to create))
    }

    private suspend fun reauthenticate(email: String, code: String, owner: String): SocialSession {
        val verified = verifyCode(email, code, "email")
        if (verified.id != owner || state.value?.id != owner) throw SocialError(403, app.daynu.AppLanguage.context(appContext).getString(R.string.social_owner_changed))
        return verified
    }

    private suspend fun token(owner: String): String = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = state.value?.takeIf { it.id == owner } ?: throw SocialError(401, app.daynu.AppLanguage.context(appContext).getString(R.string.auth_sign_in_again))
            if (current.expires > System.currentTimeMillis() / 1000 + 60) return@withLock current.access
            try {
                val refreshed = SocialSession.fromAuth(request("/auth/v1/token?grant_type=refresh_token",
                    json("refresh_token" to current.refresh)) as JSONObject)
                check(refreshed.id == owner)
                store.write(refreshed)
                state.value = refreshed
                refreshed.access
            } catch (error: SocialError) {
                if (error.status in setOf(400, 401, 403)) { store.clear(); state.value = null; syncSpace(null) }
                throw error
            }
        }
    }

    suspend fun logout(owner: String) {
        app.daynu.sync.CloudSyncScheduler.cancel(appContext, owner)
        if (state.value?.id == owner) SocialPush.revoke(appContext, this, owner)
        val old = withContext(Dispatchers.IO) {
            lock.withLock {
                state.value?.takeIf { it.id == owner }?.also { store.clear(); state.value = null; syncSpace(null) }
            }
        }
        if (old != null) clearGoogleCredentialState(appContext)
        if (old != null) try {
            request("/auth/v1/logout?scope=local", json(), old.access)
        } catch (_: SocialError) {
            // A local sign-out is available offline.
        }
    }

    suspend fun rpc(owner: String?, name: String, args: JSONObject = json()): Any? {
        val result = request("/rest/v1/rpc/daynu_$name", args, owner?.let { token(it) })
        if (owner != null && state.value?.id != owner) throw SocialError(401, app.daynu.AppLanguage.context(appContext).getString(R.string.social_owner_changed))
        return result
    }

    suspend fun upload(owner: String, post: String, jpeg: ByteArray) {
        exchange("/functions/v1/daynu-social?action=upload&post=$post", token(owner), jpeg, "image/jpeg")
    }

    suspend fun image(owner: String, post: String, full: Boolean): ByteArray {
        val variant = if (full) "photo" else "thumb"
        val bytes = exchange("/functions/v1/daynu-social?action=download&post=$post&variant=$variant", token(owner), method = "GET")
        if (state.value?.id != owner) throw SocialError(401, app.daynu.AppLanguage.context(appContext).getString(R.string.social_owner_changed))
        return bytes
    }

    suspend fun uploadPersonalPhoto(owner: String, photoId: String, jpeg: ByteArray) {
        val access = token(owner)
        if (state.value?.id != owner) throw SocialError(401, app.daynu.AppLanguage.context(appContext).getString(R.string.social_owner_changed))
        exchange(
            path = "/storage/v1/object/daynu-personal/$owner/$photoId.jpg",
            access = access,
            body = jpeg,
            type = "image/jpeg",
            method = "POST",
            extraHeaders = mapOf("x-upsert" to "true"),
            maxResponseBytes = 256 * 1024
        )
    }

    suspend fun downloadPersonalPhoto(owner: String, photoId: String): ByteArray {
        val access = token(owner)
        val bytes = exchange(
            path = "/storage/v1/object/daynu-personal/$owner/$photoId.jpg",
            access = access,
            method = "GET",
            maxResponseBytes = 2 * 1024 * 1024
        )
        if (state.value?.id != owner) throw SocialError(401, app.daynu.AppLanguage.context(appContext).getString(R.string.social_owner_changed))
        return bytes
    }

    suspend fun deletePersonalPhoto(owner: String, photoId: String) {
        val access = token(owner)
        if (state.value?.id != owner) throw SocialError(401, app.daynu.AppLanguage.context(appContext).getString(R.string.social_owner_changed))
        try {
            exchange(
                path = "/storage/v1/object/daynu-personal/$owner/$photoId.jpg",
                access = access,
                method = "DELETE",
                maxResponseBytes = 256 * 1024
            )
        } catch (error: SocialError) {
            if (error.status != 404) throw error
        }
    }

    suspend fun deleteAccount(owner: String, email: String, code: String) {
        val verified = reauthenticate(email, code, owner)
        exchange("/functions/v1/daynu-social?action=delete-account", verified.access, byteArrayOf(), "application/json")
        clearGoogleCredentialState(appContext)
        withContext(Dispatchers.IO) { lock.withLock {
            if (state.value?.id == owner) { store.clear(); state.value = null; syncSpace(null) }
        } }
    }

    private suspend fun request(path: String, body: JSONObject, access: String? = null, method: String = "POST"): Any? {
        val result = exchange(path, access, body.toString().encodeToByteArray(), "application/json", method)
        if (result.isEmpty()) return null
        return JSONTokener(result.decodeToString()).nextValue().takeUnless { it == JSONObject.NULL }
    }

    private suspend fun exchange(
        path: String,
        access: String?,
        body: ByteArray? = null,
        type: String? = null,
        method: String = "POST",
        extraHeaders: Map<String, String> = emptyMap(),
        maxResponseBytes: Int = SOCIAL_LIMIT
    ): ByteArray =
        withContext(Dispatchers.IO) {
            check(SocialConfig.enabled)
            val connection = URL(SocialConfig.endpoint + path).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 12_000
                connection.readTimeout = 25_000
                connection.setRequestProperty("apikey", SocialConfig.key)
                if (access != null) connection.setRequestProperty("Authorization", "Bearer $access")
                extraHeaders.forEach { (k, v) -> connection.setRequestProperty(k, v) }
                connection.requestMethod = method
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", requireNotNull(type))
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                }
                val status = connection.responseCode
                if (status !in 200..299) throw SocialError(status, when (status) {
                    400 -> app.daynu.AppLanguage.context(appContext).getString(R.string.auth_invalid_input)
                    401, 403 -> app.daynu.AppLanguage.context(appContext).getString(R.string.social_not_allowed)
                    404 -> app.daynu.AppLanguage.context(appContext).getString(R.string.social_content_gone)
                    409 -> app.daynu.AppLanguage.context(appContext).getString(R.string.social_conflict)
                    429 -> app.daynu.AppLanguage.context(appContext).getString(R.string.auth_rate_limited)
                    else -> app.daynu.AppLanguage.context(appContext).getString(R.string.social_unavailable)
                })
                connection.inputStream.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        check(output.size() + count <= maxResponseBytes)
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
            } catch (error: java.io.IOException) {
                throw SocialError(0, app.daynu.AppLanguage.context(appContext).getString(R.string.social_network))
            } finally {
                connection.disconnect()
            }
        }
}
