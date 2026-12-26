package com.atlas.bigmoe.engine

import com.atlas.bigmoe.chat.ItemReducer
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * A non-2xx answer from the server: the message its JSON body carried, for a person, and its
 * [code], for the app to decide on (docs/server-api.md). Empty when the body had none.
 */
class ApiException(val status: Int, message: String, val code: String = "") : IOException(message) {
    companion object {
        /** The code a full context is reported with: the fix is a new chat, and the screen says so. */
        const val CODE_CONTEXT_FULL = "context_full"

        /** The code a turn is refused with when no model is loaded: the fix is on Models. */
        const val CODE_NO_MODEL = "no_model"

        /** The text was not a repository id or URL: the screen searches for it instead. */
        const val CODE_NOT_A_REPO = "not_a_repo"

        /** A pasted link the server does not take as a gguf link: its message says why. */
        const val CODE_INVALID_URL = "invalid_url"

        /** A load the person stopped (`POST /api/cancel` while it measured or loaded): no failure to show. */
        const val CODE_STOPPED = "stopped"
    }
}

/**
 * The client of bmoe-server's HTTP API (docs/server-api.md), the one API every UI of this
 * project speaks. Plain HttpURLConnection and org.json: the bodies are small, so nothing heavier earns its place. Every call blocks; callers run them off the main
 * thread (the store does, on the IO dispatcher).
 *
 * The server's key (BigMo desktop: Serve on the network) is sent as a bearer token on every request
 * (docs/server-api.md, Security model).
 *
 * Every call has a read timeout fitted to what it waits for, so a server that stopped answering is
 * an error and not a screen that hangs; only the chat stream and a decision, which wait their turn
 * behind a generation and then a prefill of minutes, wait without one. The event stream has a
 * watchdog instead: the server writes to it at least every [PING_INTERVAL_MS].
 */
class Api(private val baseUrl: String, private val apiKey: String) {

    // ── server and session ──

    fun info(): JSONObject = getJson("/api/info", QUICK_MS)

    // ── conversations (docs/agent.md): held by the server, plain chat under --chat-only ──

    fun conversations(): JSONArray = JSONArray(get("/api/conversations", QUICK_MS))
    fun createConversation(body: JSONObject): JSONObject = send("POST", "/api/conversations", body, QUICK_MS)
    fun conversation(id: String): JSONObject = getJson("/api/conversations/" + seg(id), QUICK_MS)
    fun patchConversation(id: String, body: JSONObject): JSONObject = send("PATCH", "/api/conversations/" + seg(id), body, QUICK_MS)
    fun deleteConversation(id: String) {
        send("DELETE", "/api/conversations/" + seg(id), null, QUICK_MS)
    }

    /** Answers `202 {item}` at once; the answer streams on the event stream. [images]: data URLs, sent only when there are any. */
    fun sendMessage(id: String, text: String, images: List<String> = emptyList(), think: Boolean? = null): JSONObject =
        send("POST", "/api/conversations/" + seg(id) + "/messages", ItemReducer.messageBody(text, images, think), QUICK_MS)

    /** Drops [item] and what follows it, then sends [text] and [images] in its place: edit, and Answer again. */
    fun editMessage(id: String, item: String, text: String, images: List<String> = emptyList()): JSONObject =
        send("POST", "/api/conversations/" + seg(id) + "/edit", ItemReducer.editBody(item, text, images), QUICK_MS)

    // A stop answers once the run has stopped: a generation ends at its next token.
    /** What the model reads before conversation [id] (#625): `text`, `own`, `tokens` (or null), `external`. */
    fun systemPrompt(id: String): JSONObject = getJson("/api/conversations/" + seg(id) + "/system", QUICK_MS)
    fun stopConversation(id: String): JSONObject = send("POST", "/api/conversations/" + seg(id) + "/stop", null, SLOW_MS)

    // ── memories (Vocal MOE Windows: household family facts and each chatter's notes) ──

    /** `{household, chatters: {name: text}}`; 404 on a Vocal MOE without memories. */
    fun memories(): JSONObject = getJson("/api/memories", QUICK_MS)

    /** Saves `household` and/or `chatter` + `text`; answers the updated memories. */
    fun putMemories(body: JSONObject): JSONObject = send("PUT", "/api/memories", body, QUICK_MS)

    // ── images made on the PC (Vocal MOE Windows: local image generation) ──

    /** The /imagine images kept with conversation [id]: [{id, file, prompt, after}]. */
    fun generatedChatImages(id: String): JSONArray = JSONArray(get("/api/generated-images/chat/" + seg(id), QUICK_MS))

    /** A generated image's bytes, by its bare file name. */
    fun generatedImage(file: String): ByteArray {
        val c = open("GET", "/api/generated-images/file/" + seg(file), write = false, readTimeoutMs = QUICK_MS)
        try {
            val code = c.responseCode
            if (code in 200..299) return c.inputStream.use { it.readBytes() }
            val text = runCatching { c.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull().orEmpty()
            throw ApiException(code, errorMessage(code, text), errorCode(text))
        } finally {
            c.disconnect()
        }
    }

    /** /imagine: the PC draws [prompt] and keeps the image with conversation [id], after the item [after]. */
    fun imagine(id: String, prompt: String, after: String): JSONObject = imagine(id, prompt, after, null, null)

    /**
     * /imagine, or /edit when [referenceFile] (a saved image's bare name) or [referenceImage] (an
     * attached image as a data URL) is given: the PC then edits that image instead of drawing a new one.
     */
    fun imagine(id: String, prompt: String, after: String, referenceFile: String?, referenceImage: String?): JSONObject {
        val body = JSONObject().put("conversation", id).put("prompt", prompt).put("after", after)
        if (!referenceImage.isNullOrEmpty()) body.put("referenceImage", referenceImage)
        else if (!referenceFile.isNullOrEmpty()) body.put("referenceFile", referenceFile)
        return send("POST", "/api/generated-images/imagine", body, SLOW_MS)
    }

    private fun seg(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    // ── streams ──

    /**
     * Holds `GET /api/events` open and hands every event to [onEvent] until the server closes the
     * stream, [keepGoing] answers false, or the connection fails (an IOException). Returns normally
     * when the server ended it.
     */
    fun events(onEvent: (SseEvent) -> Unit, keepGoing: () -> Boolean) {
        // The watchdog: the server pings every PING_INTERVAL_MS, so a read that waits two pings
        // and some is a stream that died without closing (a server stopped, not killed; a socket
        // the system dropped). It ends in a SocketTimeoutException, and the caller reconnects.
        stream("GET", "/api/events", null, onEvent, keepGoing, EVENTS_READ_TIMEOUT_MS)
    }

    // ── plumbing ──

    private fun open(method: String, path: String, write: Boolean, readTimeoutMs: Int): HttpURLConnection {
        val c = URL(baseUrl + path).openConnection() as HttpURLConnection
        setMethod(c, method)
        c.connectTimeout = CONNECT_MS
        c.readTimeout = readTimeoutMs
        c.useCaches = false
        c.setRequestProperty("Accept", "application/json, text/event-stream")
        // Every write says it is JSON, body or no body: the server refuses one that does not.
        if (write) c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Authorization", "Bearer $apiKey")
        return c
    }

    /**
     * PATCH (a conversation's title) is not in the JDK's list of methods,
     * though Android's own connection takes it: where the setter refuses it, the field it would
     * have set is set directly.
     */
    private fun setMethod(c: HttpURLConnection, method: String) {
        try {
            c.requestMethod = method
        } catch (e: java.net.ProtocolException) {
            val f = HttpURLConnection::class.java.getDeclaredField("method")
            f.isAccessible = true
            f.set(c, method)
        }
    }

    private fun get(path: String, readTimeoutMs: Int): String {
        val c = open("GET", path, write = false, readTimeoutMs = readTimeoutMs)
        try {
            return readOrThrow(c)
        } finally {
            c.disconnect()
        }
    }

    private fun getJson(path: String, readTimeoutMs: Int): JSONObject = JSONObject(get(path, readTimeoutMs))

    private fun send(method: String, path: String, body: JSONObject?, readTimeoutMs: Int): JSONObject {
        val c = open(method, path, write = true, readTimeoutMs = readTimeoutMs)
        try {
            c.doOutput = true
            val bytes = (body?.toString() ?: "").toByteArray()
            c.setFixedLengthStreamingMode(bytes.size)
            c.outputStream.use { it.write(bytes) }
            val text = readOrThrow(c)
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            c.disconnect()
        }
    }

    private fun readOrThrow(c: HttpURLConnection): String {
        val code = c.responseCode
        if (code in 200..299) return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        val text = runCatching { c.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull().orEmpty()
        throw ApiException(code, errorMessage(code, text), errorCode(text))
    }

    private fun stream(
        method: String,
        path: String,
        body: JSONObject?,
        onEvent: (SseEvent) -> Unit,
        keepGoing: () -> Boolean,
        readTimeoutMs: Int,
    ) {
        val c = open(method, path, write = body != null, readTimeoutMs = readTimeoutMs)
        try {
            if (body != null) {
                c.doOutput = true
                val bytes = body.toString().toByteArray()
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val code = c.responseCode
            if (code !in 200..299) {
                val text = runCatching { c.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull().orEmpty()
                throw ApiException(code, errorMessage(code, text), errorCode(text))
            }
            val parser = SseParser()
            InputStreamReader(c.inputStream, Charsets.UTF_8).use { reader ->
                val buf = CharArray(8192)
                while (keepGoing()) {
                    val n = reader.read(buf)
                    if (n < 0) {
                        parser.end().forEach(onEvent)
                        return
                    }
                    parser.push(String(buf, 0, n)).forEach(onEvent)
                }
            }
        } finally {
            // Closing the connection is how a client gives its place up: a chat the user stopped,
            // an events stream the app no longer wants.
            c.disconnect()
        }
    }

    companion object {
        private const val CONNECT_MS = 5_000
        /** A read the server answers from memory: the config, the lists, a cancel. */
        private const val QUICK_MS = 15_000
        /** A load, an unload, a plan that measures the phone: tens of seconds, minutes at worst. */
        private const val SLOW_MS = 10 * 60_000
        /** Wait as long as it takes: a chat stream and a decision wait their turn, then prefill. */
        private const val NO_TIMEOUT = 0

        /** How often the server writes a keep-alive to the event stream (docs/server-api.md). */
        const val PING_INTERVAL_MS = 15_000
        /** Two missed pings and a margin: the event stream is dead and is reconnected. */
        const val EVENTS_READ_TIMEOUT_MS = 2 * PING_INTERVAL_MS + 10_000

        /** The server's `{"code": "..."}` beside the message, or "" when it sent none. */
        fun errorCode(text: String): String =
            runCatching { JSONObject(text).optString("code") }.getOrNull().orEmpty()

        /** The server's `{"error": "..."}` when it sent one, otherwise the bare status. */
        fun errorMessage(code: Int, text: String): String =
            runCatching { JSONObject(text).optString("error") }.getOrNull()?.takeIf { it.isNotEmpty() }
                ?: text.takeIf { it.isNotBlank() && it.length < 300 }
                ?: "HTTP $code"
    }
}
