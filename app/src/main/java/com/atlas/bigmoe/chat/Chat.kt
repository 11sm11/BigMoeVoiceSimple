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
    /** Who's chatting on this phone (Vocal MOE's profile name); "" when no one is named. */
    val profile: String = "",
    /** The people known: from the tagged conversation titles on the server, and those named here. */
    val people: List<String> = emptyList(),
    /** The /imagine images the PC keeps with the open conversation, each after the item it follows. */
    val chatImages: List<ChatImage> = emptyList(),
    /** An /imagine sent from here is being drawn on the PC. */
    val imagining: Boolean = false,
    /** The /imagine being drawn is an /edit, so the transcript says it is editing. */
    val editing: Boolean = false,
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

    /** Who's chatting, kept on the phone. */
    @Volatile private var profiles: ProfileStore? = null
    /** Resume the active person's last chat once, when the conversation list first arrives. */
    @Volatile private var resumePending = false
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
        val who = ProfileStore(java.io.File(ctx.applicationContext.filesDir, ProfileStore.FILE_NAME))
        who.load()
        profiles = who
        resumePending = who.name().isNotEmpty()
        _state.update { it.copy(profile = who.name(), people = Profile.known(it.conversations, who.name(), who.people())) }
    }

    /** Signed out: nothing of the last server's conversations stays on screen; the active system prompt stays. */
    fun reset() {
        val who = profiles
        _state.value = ChatUi(
            draftSystem = prompts?.active() ?: "",
            profile = who?.name() ?: "",
            people = Profile.known(emptyList(), who?.name() ?: "", who?.people() ?: emptyList()),
        )
    }

    private fun keepProfiles() {
        val who = profiles
        _state.update { it.copy(profile = who?.name() ?: "", people = Profile.known(it.conversations, who?.name() ?: "", who?.people() ?: emptyList())) }
        runCatching { who?.save() }
    }

    /** Remembers the open conversation as [profileName]'s last one. */
    private fun rememberOpen(profileName: String) {
        _state.value.open?.id?.let { profiles?.setLast(profileName, it) }
    }

    /**
     * Who's chatting is now [raw] ("" for no one): it is kept on the phone, and the chat switches to
     * that person's last conversation (or their latest, or a new chat), so each person's chats stay
     * their own across text, voice, Always Listening and Call mode, which all send to the open chat.
     */
    fun setProfile(raw: String) {
        val who = profiles ?: return
        val next = Profile.normalize(raw)
        if (next == who.name()) {
            who.setName(next)
            keepProfiles()
            return
        }
        resumePending = false
        rememberOpen(who.name())
        who.setName(next)
        val open = _state.value.open
        keepProfiles()
        if (open != null && Profile.belongsTo(open.title, next)) {
            rememberOpen(next)
            runCatching { who.save() }
            return
        }
        val target = if (next.isEmpty()) null else Profile.resumeFor(_state.value.conversations, next, who.lastFor(next))
        if (target != null) open(target) else newConversation()
        runCatching { who.save() }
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

    /**
     * The memories on the Vocal MOE server: [onDone] hears them, or null and why not (an older
     * Vocal MOE without `/api/memories` says to update it).
     */
    fun loadMemories(onDone: (Memories?, String?) -> Unit) {
        scope.launch {
            catching { Memories.parse(Server.api().memories()) }
                .onSuccess { onDone(it, null) }
                .onFailure { onDone(null, memoriesError(it)) }
        }
    }

    /**
     * Saves the [household] facts and, when [chatter] is named, that chatter's notes [text].
     * [onDone] hears whether they were kept, and why not when they were not.
     */
    fun saveMemories(household: String, chatter: String, text: String?, onDone: (Boolean, String?) -> Unit) {
        scope.launch {
            catching { Server.api().putMemories(Memories.saveBody(household, chatter, text)) }
                .onSuccess { onDone(true, null) }
                .onFailure { onDone(false, memoriesError(it)) }
        }
    }

    private fun memoriesError(t: Throwable): String =
        if (t is ApiException && (t.status == 404 || t.status == 405 || t.status == 501)) Memories.UNSUPPORTED
        else t.message ?: t.javaClass.simpleName

    /**
     * The POST /api/conversations body for a new chat started by [prompt]: titled from the first
     * thing said, or "Name · ..." when [profile] is who's chatting, with the system prompt [draftSystem]
     * told who is chatting, as Vocal MOE creates its chats. No profile field or header: the server has none.
     */
    internal fun newConversationBody(prompt: String, draftSystem: String, profile: String): JSONObject {
        val tagged = Profile.taggedTitle(profile, prompt)
        val body = JSONObject().put("title", tagged.ifEmpty { titleFor(prompt) })
        val system = Profile.applyToSystemPrompt(draftSystem, profile)
        if (system.isNotEmpty()) body.put("system", system)
        return body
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

    /**
     * The /imagine images kept with conversation [id] on the PC. A server without image generation
     * (older, or not the Windows app) answers 404, which leaves none.
     */
    private fun loadChatImages(id: String) {
        val list = runCatching { ChatImage.list(Server.api().generatedChatImages(id)) }.getOrDefault(emptyList())
        _state.update { if (it.open?.id == id) it.copy(chatImages = list) else it }
    }

    /**
     * /imagine [prompt]: drawn on the PC without asking the model, and kept with the open
     * conversation, after its last item (a new chat is made first, as a first message makes one).
     * [onDone] hears whether the image was made, so the composer can put the words back when not.
     */
    fun imagine(prompt: String, onDone: (Boolean) -> Unit = {}) = imagine(prompt, null, null, onDone)

    /**
     * /edit [prompt]: as [imagine], but the PC edits an image: the attached one ([referenceImage], a
     * data URL), or else the latest generated image of the open conversation ([referenceFile] null
     * then finds it). With neither, nothing is sent and the error card says to attach or generate one.
     */
    fun edit(prompt: String, referenceImage: String?, onDone: (Boolean) -> Unit = {}) {
        if (prompt.isBlank()) {
            _state.update { it.copy(error = "Say how to edit the image: /edit <instructions>.", errorCode = "") }
            onDone(false)
            return
        }
        val s = _state.value
        val file = if (referenceImage.isNullOrEmpty()) GeneratedImages.latestImage(s.items, s.chatImages) else null
        if (referenceImage.isNullOrEmpty() && file == null) {
            _state.update { it.copy(error = "Attach an image or generate one first, then use /edit <instructions>.", errorCode = "") }
            onDone(false)
            return
        }
        imagine(prompt, file, referenceImage, onDone)
    }

    private fun imagine(prompt: String, referenceFile: String?, referenceImage: String?, onDone: (Boolean) -> Unit) {
        val s = _state.value
        if (prompt.isBlank() || s.imagining) {
            onDone(false)
            return
        }
        val editing = !referenceFile.isNullOrEmpty() || !referenceImage.isNullOrEmpty()
        _state.update { it.copy(imagining = true, editing = editing, error = null, errorCode = "") }
        scope.launch {
            var ok = false
            try {
                val api = Server.api()
                var open = _state.value.open
                if (open == null) {
                    val who = _state.value.profile
                    val body = newConversationBody(prompt, _state.value.draftSystem, who)
                    open = ConversationSummary.of(api.createConversation(body))
                    val made = open
                    _state.update { it.copy(open = made, items = emptyList(), chatImages = emptyList(), draftSystem = "", conversations = listOf(made) + it.conversations.filter { c -> c.id != made.id }) }
                    profiles?.let { it.setLast(who, made.id); runCatching { it.save() } }
                }
                val after = _state.value.items.lastOrNull()?.id.orEmpty()
                val r = api.imagine(open.id, prompt, after, referenceFile, referenceImage)
                if (r.optBoolean("ok", false)) {
                    ok = true
                    loadChatImages(open.id)
                } else {
                    _state.update { it.copy(error = r.optString("message").ifEmpty { "The image could not be made." }) }
                }
            } catch (t: Throwable) {
                fail(t)
            } finally {
                _state.update { it.copy(imagining = false, editing = false) }
                onDone(ok)
            }
        }
    }

    // ── conversations ──

    suspend fun refreshConversations() = withContext(Dispatchers.IO) {
        try {
            val list = ConversationSummary.list(Server.api().conversations())
            _state.update { it.copy(conversations = list, unsupported = false) }
            keepProfiles()
            if (resumePending) {
                resumePending = false
                val who = profiles
                if (who != null && who.name().isNotEmpty() && _state.value.open == null) {
                    Profile.resumeFor(list, who.name(), who.lastFor(who.name()))?.let { reopen(it) }
                }
            }
        } catch (e: ApiException) {
            if (e.status == 404) _state.update { it.copy(unsupported = true) }
        } catch (_: Throwable) {
        }
    }

    fun newConversation() {
        resumePending = false
        profiles?.let { it.setLast(it.name(), null); runCatching { it.save() } }
        // A new chat starts with the active system prompt (the one last set or loaded from a preset).
        val active = prompts?.active() ?: ""
        _state.update { it.copy(open = null, items = emptyList(), chatImages = emptyList(), error = null, errorCode = "", draftSystem = active, prefill = null) }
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
        resumePending = false
        _state.update { it.copy(opening = true, error = null, errorCode = "", prefill = null) }
        scope.launch { reopen(id) }
    }

    private fun reopen(id: String) {
        try {
            val c = ConversationFull.of(Server.api().conversation(id))
            _state.update { it.copy(open = c.summary, items = c.items, opening = false, chatImages = if (it.open?.id == id) it.chatImages else emptyList()) }
            loadChatImages(id)
            // A tagged chat opened from the list makes its person the one chatting, and is the chat
            // they go on with; an untagged chat is remembered for no one named.
            profiles?.let { who ->
                val owner = Profile.extract(c.summary.title)
                if (owner != null) {
                    if (!owner.equals(who.name(), ignoreCase = true)) who.setName(owner)
                    who.setLast(owner, id)
                } else if (who.name().isEmpty()) {
                    who.setLast("", id)
                }
                keepProfiles()
            }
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
                profiles?.let { it.forget(id); runCatching { it.save() } }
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
                error = if (up) "No model is loaded on the Vocal MOE server." else "The Vocal MOE server is not reachable.",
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
                    // Who's chatting, as Vocal MOE does it: the title tagged "Name · ..." and the system
                    // prompt told who it is chatting with.
                    val who = _state.value.profile
                    val body = newConversationBody(prompt, _state.value.draftSystem, who)
                    val system = body.optString("system", "")
                    val sentSystem = system
                    open = ConversationSummary.of(api.createConversation(body))
                    // Keep the system prompt that was sent if the answer does not repeat it.
                    if (open.system.isEmpty() && sentSystem.isNotEmpty() && body.has("system")) open = open.copy(system = sentSystem)
                    val made = open
                    _state.update { it.copy(open = made, items = emptyList(), draftSystem = "", conversations = listOf(made) + it.conversations.filter { c -> c.id != made.id }) }
                    profiles?.let { it.setLast(who, made.id); runCatching { it.save() } }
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
