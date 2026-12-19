package com.atlas.bigmoe.chat

import android.content.Context
import com.atlas.bigmoe.engine.ApiException
import com.atlas.bigmoe.engine.Server
import com.atlas.bigmoe.engine.catching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The chat as the screens observe it. */
data class ChatUi(
    val conversations: List<ConversationSummary> = emptyList(),
    /** The open conversation, or null for a new chat not sent yet. */
    val open: ConversationSummary? = null,
    val items: List<ChatItem> = emptyList(),
    val opening: Boolean = false,
    /** A send on its way to the server (the `202` not back yet). */
    val sending: Boolean = false,
    val error: String? = null,
    val errorCode: String = "",
    /** The server answered the conversation routes with 404: a build without them. */
    val unsupported: Boolean = false,
    /** A new chat's system prompt, sent when its first message makes the conversation. */
    val draftSystem: String = "",
    /** How far the open conversation's round is through reading its prompt, until its answer starts. */
    val prefill: Prefill? = null,
) {
    /** The system prompt the person set: the open conversation's, else the new chat's. */
    val system get() = open?.system ?: draftSystem

    /** An answer is being written in the open conversation: Stop instead of Send. */
    val running get() = open?.busy == true || items.any { it.streaming }
}

/**
 * The conversations, held by the server (docs/agent.md) and plain chat, since a client on the network gets
 * plain chat (no workspace, no tools: docs/agent.md, Who may use it): this object lists them, opens one, sends, and follows the
 * `conversation`, `item` and `delta` events the engine's one event stream carries. Nothing of a
 * conversation is kept on the phone: an answer goes on in the server process whether a screen is
 * open or not, and the transcript is rebuilt from the server.
 */
object Chat {
    private val _state = MutableStateFlow(ChatUi())
    val state: StateFlow<ChatUi> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var appContext: Context? = null

    /** Saved system prompt presets and the active system prompt, kept on the phone. */
    @Volatile private var prompts: SystemPromptPresets? = null
    private val _presets = MutableStateFlow<List<SystemPromptPreset>>(emptyList())
    val presets: StateFlow<List<SystemPromptPreset>> = _presets.asStateFlow()

    fun init(ctx: Context) {
        appContext = ctx.applicationContext
        val store = SystemPromptPresets(java.io.File(ctx.applicationContext.filesDir, SystemPromptPresets.FILE_NAME))
        store.load()
        prompts = store
        _presets.value = store.list()
        // A new chat starts with the active system prompt.
        _state.update { it.copy(draftSystem = store.active()) }
    }

    /** Signed out: nothing of the last server's conversations stays on screen; the active system prompt stays. */
    fun reset() {
        _state.value = ChatUi(draftSystem = prompts?.active() ?: "")
    }

    private fun keepPrompts() {
        val store = prompts ?: return
        _presets.value = store.list()
        runCatching { store.save() }
    }

    /** Remembers [text] as the active system prompt, used by new chats from now on. */
    private fun rememberActive(text: String) {
        prompts?.setActive(text)
        keepPrompts()
    }

    /** Saves the active prompt under [name] (overwriting a preset of the same name). */
    fun savePreset(name: String, prompt: String): SystemPromptPreset? {
        val store = prompts ?: return null
        val saved = store.savePreset(name, prompt) ?: return null
        keepPrompts()
        return saved
    }

    /**
     * Loads preset [id]: it becomes the active system prompt and the open conversation's (or the new
     * chat's) prompt. [onDone] hears the prompt, or null when it could not be applied.
     */
    fun loadPreset(id: String, onDone: (String?) -> Unit = {}) {
        val loaded = prompts?.loadPreset(id)
        if (loaded == null) {
            onDone(null)
            return
        }
        keepPrompts()
        setSystem(loaded.prompt, remember = false) { ok -> onDone(if (ok) loaded.prompt else null) }
    }

    fun deletePreset(id: String) {
        if (prompts?.deletePreset(id) == true) keepPrompts()
    }

    /** A title from the first thing the user said: the first line, cut to fit a list row. */
    internal fun titleFor(firstUserText: String): String {
        val line = firstUserText.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "New chat"
        return if (line.length <= 48) line else line.take(47).trimEnd() + "…"
    }

    // ── what the engine's event stream hands over ──

    /** The server is up (again): the conversations kept on the phone carried over once, the list and the open one re-read. */
    fun onServerUp() {
        scope.launch {
            refreshConversations()
            _state.value.open?.id?.let { reopen(it) }
        }
    }

    fun onEvent(event: String, data: JSONObject) {
        when (event) {
            "conversation" -> _state.update { s ->
                val id = data.optString("id")
                val list = ItemReducer.conversation(s.conversations, data)
                val row = list.firstOrNull { it.id == id }
                val ended = s.open?.id == id && row != null && !row.busy
                s.copy(
                    conversations = list,
                    open = if (s.open?.id == id && row != null) s.open!!.copy(title = row.title, state = row.state, updated = row.updated) else s.open,
                    prefill = if (ended) null else s.prefill,
                )
            }
            "item", "delta" -> _state.update { s ->
                // Something of the round shows: what was read is behind it.
                val mine = s.open?.id == data.optString("conversation")
                val shows = event == "delta" || data.optJSONObject("item")?.optString("kind") != ChatItem.KIND_USER
                s.copy(items = ItemReducer.apply(s.open?.id, s.items, event, data), prefill = if (mine && shows) null else s.prefill)
            }
            "prefill" -> _state.update { s ->
                if (s.open?.id != data.optString("conversation")) s else s.copy(prefill = Prefill.of(data))
            }
        }
    }

    // ── conversations ──

    suspend fun refreshConversations() = withContext(Dispatchers.IO) {
        try {
            val list = ConversationSummary.list(Server.api().conversations())
            _state.update { it.copy(conversations = list, unsupported = false) }
        } catch (e: ApiException) {
            if (e.status == 404) _state.update { it.copy(unsupported = true) }
        } catch (_: Throwable) {
        }
    }

    fun newConversation() {
        // A new chat starts with the active system prompt (the one last set or loaded from a preset).
        val active = prompts?.active() ?: ""
        _state.update { it.copy(open = null, items = emptyList(), error = null, errorCode = "", draftSystem = active, prefill = null) }
    }

    /**
     * The person's own system prompt for the open conversation, or for the new chat until its first
     * message. [onDone] hears whether it was kept (the error card says why when it was not).
     */
    fun setSystem(text: String, remember: Boolean = true, onDone: (Boolean) -> Unit = {}) {
        val id = _state.value.open?.id
        if (id == null) {
            _state.update { it.copy(draftSystem = text.trim()) }
            if (remember) rememberActive(text)
            onDone(true)
            return
        }
        scope.launch {
            catching { ConversationSummary.of(Server.api().patchConversation(id, JSONObject().put("system", text))) }.onSuccess { c ->
                _state.update { s ->
                    s.copy(
                        open = if (s.open?.id == id) c else s.open,
                        conversations = s.conversations.map { if (it.id == id) c else it },
                    )
                }
                if (remember) rememberActive(text)
                onDone(true)
            }.onFailure {
                fail(it)
                onDone(false)
            }
        }
    }

    fun open(id: String) {
        _state.update { it.copy(opening = true, error = null, errorCode = "", prefill = null) }
        scope.launch { reopen(id) }
    }

    private fun reopen(id: String) {
        try {
            val c = ConversationFull.of(Server.api().conversation(id))
            _state.update { it.copy(open = c.summary, items = c.items, opening = false) }
        } catch (t: Throwable) {
            _state.update { it.copy(opening = false, error = t.message ?: "The conversation could not be read.", errorCode = (t as? ApiException)?.code.orEmpty()) }
        }
    }

    fun delete(id: String) {
        scope.launch {
            catching { Server.api().deleteConversation(id) }.onSuccess {
                _state.update { s ->
                    val wasOpen = s.open?.id == id
                    s.copy(conversations = s.conversations.filter { it.id != id }, open = if (wasOpen) null else s.open, items = if (wasOpen) emptyList() else s.items)
                }
            }.onFailure { fail(it) }
        }
    }

    fun rename(id: String, title: String) {
        scope.launch {
            catching { ConversationSummary.of(Server.api().patchConversation(id, JSONObject().put("title", title))) }.onSuccess { c ->
                if (c.id.isEmpty()) {
                    refreshConversations()
                    return@onSuccess
                }
                _state.update { s ->
                    s.copy(
                        open = if (s.open?.id == id) c else s.open,
                        conversations = s.conversations.map { if (it.id == id) c else it },
                    )
                }
            }.onFailure { fail(it) }
        }
    }

    /** Whether a message can go now; the reason in the error card when it cannot. */
    private fun canSend(): Boolean {
        if (Server.current.ready) return true
        val up = Server.current.serverUp
        _state.update {
            it.copy(
                error = if (up) "No model is loaded on the BigMo server." else "The BigMo server is not reachable.",
                errorCode = if (up) ApiException.CODE_NO_MODEL else "",
            )
        }
        return false
    }

    /**
     * Send [text], with [images] (data URLs) when there are any, to the open conversation, making it
     * first when this is a new chat. [onDone] hears whether the server took it, so the composer can
     * put back what it was asked to send when it did not (the error card says why). [think] is the
     * composer's Thinking for this message, null to leave it to the settings.
     */
    fun send(text: String, images: List<String> = emptyList(), think: Boolean? = null, onDone: (Boolean) -> Unit = {}) {
        val prompt = text.trim()
        val s = _state.value
        if ((prompt.isEmpty() && images.isEmpty()) || s.sending || s.running || !canSend()) {
            onDone(false)
            return
        }
        _state.update { it.copy(sending = true, error = null, errorCode = "") }
        scope.launch {
            try {
                val api = Server.api()
                var open = _state.value.open
                if (open == null) {
                    val body = JSONObject().put("title", titleFor(prompt))
                    if (_state.value.draftSystem.isNotEmpty()) body.put("system", _state.value.draftSystem)
                    val sentSystem = _state.value.draftSystem
                    open = ConversationSummary.of(api.createConversation(body))
                    // Keep the system prompt that was sent if the answer does not repeat it.
                    if (open.system.isEmpty() && sentSystem.isNotEmpty() && body.has("system")) open = open.copy(system = sentSystem)
                    val made = open
                    _state.update { it.copy(open = made, items = emptyList(), draftSystem = "", conversations = listOf(made) + it.conversations.filter { c -> c.id != made.id }) }
                }
                val r = api.sendMessage(open.id, prompt, images, think)
                r.optJSONObject("item")?.let { o -> _state.update { it.copy(items = ItemReducer.upsert(it.items, ChatItem.of(o))) } }
                _state.update { it.copy(sending = false) }
                onDone(true)
            } catch (t: Throwable) {
                fail(t)
                _state.update { it.copy(sending = false) }
                onDone(false)
            }
        }
    }

    /**
     * Drop [item] (the person's message) and everything after it, then send [text] in its place,
     * with [images]: the ones it carried, unchanged, since an edit changes what was asked and not
     * what was shown.
     */
    fun editAndResend(item: String, text: String, images: List<String> = emptyList()) {
        val open = _state.value.open ?: return
        val t = text.trim()
        if ((t.isEmpty() && images.isEmpty()) || _state.value.running || !canSend()) return
        _state.update { s -> s.copy(items = ItemReducer.before(s.items, item), error = null, errorCode = "") }
        scope.launch { catching { Server.api().editMessage(open.id, item, t, images) }.onFailure { fail(it); reopen(open.id) } }
    }

    /** Answer again: the last question, resent as it was, images included, as the web UI does. */
    fun answerAgain() {
        val last = ItemReducer.lastUser(_state.value.items) ?: return
        editAndResend(last.id, last.text, last.images)
    }

    fun stop() {
        val open = _state.value.open ?: return
        scope.launch { catching { Server.api().stopConversation(open.id) }.onFailure { fail(it) } }
    }

    fun clearError() = _state.update { it.copy(error = null, errorCode = "") }

    private fun fail(t: Throwable) {
        _state.update { it.copy(error = t.message ?: t.javaClass.simpleName, errorCode = (t as? ApiException)?.code.orEmpty()) }
    }
}
