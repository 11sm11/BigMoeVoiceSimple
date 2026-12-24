package com.atlas.bigmoe.engine

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.atlas.bigmoe.chat.Chat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Where the app is with the BigMo server: signed in or not, and what the server says it runs. */
data class ServerState(
    /** The server's address, as http://host:port (no trailing /v1). */
    val baseUrl: String = "",
    val signedIn: Boolean = false,
    /** A sign-in on its way. */
    val connecting: Boolean = false,
    /** The event stream is open: the server answers. */
    val serverUp: Boolean = false,
    /** Why the last sign-in or connection failed, for a person; null when nothing did. */
    val error: String? = null,
    /** The model the server holds (`GET /api/info` model.name), null when none. */
    val model: String? = null,
    /** The server's session state: empty, planning, loading, ready or error. */
    val modelState: String = "",
    /** The loaded model reads images: it was loaded with its projector file (model.vision, docs/server-api.md, "Images"). */
    val vision: Boolean = false,
    /** The loaded model's context in tokens (model.n_ctx), 0 when the server does not say: how much of an attached file fits. */
    val nCtx: Int = 0,
) {
    /** A message can go: the server answers. A missing model is the server's to say (`no_model`). */
    val ready get() = serverUp
}

/**
 * The BigMo server this app is a client of: a bmoe-server on another machine (BigMo desktop with
 * Serve on the network on, or `bmoe-server --host 0.0.0.0`), reached over the network with its key
 * as a bearer token (docs/server-api.md, Security model). Signing in is `GET /api/info` with the key:
 * `401` is a wrong key. Once in, the server's one event stream (`GET /api/events`) is held open and
 * its conversation events go to [Chat], exactly as DarkProof's engine hands them over; a message from
 * the network is plain chat (docs/agent.md, Who may use it). No model runs on the phone.
 *
 * The address is kept in private preferences; the key, when the person asks for it to be remembered,
 * encrypted with an AES-GCM key held by Android Keystore (as BigMo Voice 1.1-1.3 kept it).
 */
object Server {
    private val _state = MutableStateFlow(ServerState())
    val state: StateFlow<ServerState> = _state.asStateFlow()
    val current: ServerState get() = _state.value

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var client: Api? = null
    private var loop: Job? = null

    /** The client of the signed-in server; throws when there is none. */
    fun api(): Api = client ?: throw ApiException(0, "Not signed in to a Vocal MOE server.")

    // ── preferences ──

    private const val PREFS = "atlas_private_settings"
    private const val KEY_ALIAS = "AtlasBigMoeApiKey"
    private const val P_BASE = "base_url"
    private const val P_KEY = "api_key_enc"
    private const val P_REMEMBER = "save_enabled"

    data class Saved(val baseUrl: String, val key: String, val remember: Boolean)

    /** What was saved on this phone: the address always, the key only when it was to be remembered. */
    fun saved(ctx: Context): Saved {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val remember = p.getBoolean(P_REMEMBER, true)
        val key = if (remember) runCatching { p.getString(P_KEY, "")!!.takeIf { it.isNotEmpty() }?.let(::decrypt) }.getOrNull().orEmpty() else ""
        return Saved(normalize(p.getString(P_BASE, "") ?: ""), key, remember)
    }

    /**
     * The address as the API is reached: scheme added when left out, trailing slashes and a trailing
     * `/v1` (an OpenAI-style base URL, as earlier versions of this app asked for) taken off.
     */
    fun normalize(url: String): String {
        var u = url.trim()
        if (u.isEmpty()) return ""
        if (!u.contains("://")) u = "http://" + u
        u = u.trimEnd('/')
        if (u.endsWith("/v1")) u = u.removeSuffix("/v1").trimEnd('/')
        return u
    }

    // ── signing in and out ──

    /** Signs in with what was saved, if there is an address and a key: the launch's own sign-in. */
    fun autoSignIn(ctx: Context) {
        if (current.signedIn || current.connecting) return
        val s = saved(ctx)
        if (s.baseUrl.isNotEmpty() && s.key.isNotEmpty()) signIn(ctx, s.baseUrl, s.key, s.remember)
    }

    /** Checks [key] against the server at [url] and, when it is taken, keeps both and connects. */
    fun signIn(ctx: Context, url: String, key: String, remember: Boolean) {
        val app = ctx.applicationContext
        val base = normalize(url)
        if (base.isEmpty()) {
            _state.update { it.copy(error = "Enter the Vocal MOE server address.") }
            return
        }
        _state.update { it.copy(baseUrl = base, connecting = true, error = null) }
        scope.launch {
            val api = Api(base, key.trim())
            try {
                val info = api.info()
                save(app, base, key.trim(), remember)
                client = api
                _state.update { it.copy(signedIn = true, connecting = false, error = null).withInfo(info) }
                startEvents(api)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                _state.update { it.copy(connecting = false, signedIn = false, error = signInProblem(t)) }
            }
        }
    }

    /** Signs out: the stream closed, the chat cleared, the remembered key forgotten (the address stays). */
    fun signOut(ctx: Context) {
        loop?.cancel()
        loop = null
        client = null
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(P_KEY).apply()
        Chat.reset()
        _state.update { ServerState(baseUrl = it.baseUrl) }
    }

    private fun save(ctx: Context, base: String, key: String, remember: Boolean) {
        val e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(P_BASE, base)
            .putBoolean(P_REMEMBER, remember)
        if (remember && key.isNotEmpty()) runCatching { e.putString(P_KEY, encrypt(key)) } else e.remove(P_KEY)
        e.apply()
    }

    private fun signInProblem(t: Throwable): String = when {
        t is ApiException && t.status == 401 -> "The server refused the password or API key. Copy it again from Vocal MOE (Serve on the network)."
        t is ApiException && t.status == 403 -> "The server refused this client: " + t.message
        t is ApiException -> "The server answered: " + t.message
        t is ConnectException -> "Nothing answers at that address. Is Vocal MOE running, with Serve on the network on?"
        t is SocketTimeoutException -> "The server did not answer in time."
        t is java.net.UnknownHostException -> "That address is not known on this network."
        else -> t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
    }

    private fun ServerState.withInfo(o: JSONObject): ServerState {
        val m = o.optJSONObject("model")
        val name = m?.optString("name")?.takeIf { it.isNotEmpty() }
            ?: m?.optString("path")?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf { it.isNotEmpty() }
        return copy(
            model = name, modelState = o.optString("state", modelState),
            vision = ServerInfoParse.vision(o), nCtx = ServerInfoParse.nCtx(o),
        )
    }

    // ── the event stream ──

    /** Holds `/api/events` open while signed in, reconnecting with a backoff, as DarkProof's engine does. */
    private fun startEvents(api: Api) {
        loop?.cancel()
        loop = scope.launch {
            var backoffMs = 500L
            while (isActive && client === api) {
                val current = { isActive && client === api }
                try {
                    api.events(
                        onEvent = { ev ->
                            if (current()) {
                                if (!_state.value.serverUp) {
                                    _state.update { it.copy(serverUp = true, error = null) }
                                    backoffMs = 500L
                                    Chat.onServerUp()
                                }
                                onEvent(ev)
                            }
                        },
                        keepGoing = current,
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (_: ConnectException) {
                } catch (_: SocketTimeoutException) {
                    backoffMs = 500L
                } catch (t: Throwable) {
                    if (current()) {
                        val why = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                        _state.update { it.copy(error = "Server not reachable: " + why) }
                    }
                }
                if (current() && _state.value.serverUp) _state.update { it.copy(serverUp = false) }
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(5_000L)
            }
        }
    }

    private fun onEvent(ev: SseEvent) {
        val o = runCatching { JSONObject(ev.data) }.getOrNull() ?: return
        when (ev.event) {
            "state" -> _state.update { it.withInfo(o) }
            // The conversations travel on the same stream (docs/agent.md).
            "conversation", "item", "delta", "prefill" -> Chat.onEvent(ev.event, o)
            else -> {}
        }
    }

    // ── the key, kept encrypted ──

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return g.generateKey()
    }

    private fun encrypt(value: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secretKey())
        return Base64.encodeToString(c.iv + c.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun decrypt(value: String): String {
        val all = Base64.decode(value, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, all, 0, 12))
        return String(c.doFinal(all, 12, all.size - 12), Charsets.UTF_8)
    }
}

/** Runs [block] as a Result, letting a coroutine's cancellation through. */
inline fun <T> catching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (c: CancellationException) {
    throw c
} catch (t: Throwable) {
    Result.failure(t)
}
