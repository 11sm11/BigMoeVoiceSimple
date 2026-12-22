package com.atlas.bigmoe.chat

import org.json.JSONObject
import java.io.File

/**
 * "Who's chatting?" as Vocal MOE does it (ui/src/lib/profile.ts): a name kept on this phone, no server
 * profile of its own. A new chat's title is tagged "Name · first message", its system prompt gets
 * "You are chatting with Name.", and the people known are the names those tagged titles carry, so a
 * chat started here shows under the same person in Vocal MOE and the other way round.
 */
object Profile {
    const val TITLE_SEP = " · "
    const val PROFILE_MAX_CHARS = 32
    const val TITLE_MAX_CHARS = 60

    /** Trims, collapses whitespace, removes the title separator, and caps length. */
    fun normalize(raw: String): String =
        raw.replace("·", " ").replace(Regex("\\s+"), " ").trim().take(PROFILE_MAX_CHARS).trim()

    /** A new chat's title with the profile prefix ("Name · ..."), or "" when no one is named. */
    fun taggedTitle(profileName: String, openingText: String, maxChars: Int = TITLE_MAX_CHARS): String {
        val name = normalize(profileName)
        if (name.isEmpty()) return ""
        val clean = openingText.replace(Regex("\\s+"), " ").trim()
        val prefix = name + TITLE_SEP
        if (clean.isEmpty()) return prefix + "Chat"
        val room = maxOf(8, maxChars - prefix.length)
        if (clean.length <= room) return prefix + clean
        return prefix + clean.take(maxOf(1, room - 1)).trimEnd() + "…"
    }

    /** The profile name a tagged title starts with ("Name · ..."), or null if untagged. */
    fun extract(title: String): String? {
        val idx = title.indexOf(TITLE_SEP)
        if (idx <= 0 || idx > PROFILE_MAX_CHARS) return null
        return normalize(title.substring(0, idx)).ifEmpty { null }
    }

    /** Whether [title] is a chat of [profileName] (case-insensitive); an empty name owns only untagged chats. */
    fun belongsTo(title: String, profileName: String): Boolean {
        val owner = extract(title)
        val name = normalize(profileName)
        if (name.isEmpty()) return owner == null
        return owner != null && owner.equals(name, ignoreCase = true)
    }

    /** Unique profile names in the conversation list (case-insensitive, the active one first), then [remembered]. */
    fun known(conversations: List<ConversationSummary>, activeProfile: String, remembered: List<String> = emptyList()): List<String> {
        val seen = LinkedHashMap<String, String>()
        fun add(raw: String?) {
            val name = normalize(raw ?: return)
            if (name.isNotEmpty()) seen.putIfAbsent(name.lowercase(), name)
        }
        add(activeProfile)
        conversations.forEach { add(extract(it.title)) }
        remembered.forEach { add(it) }
        return seen.values.toList()
    }

    /** [systemPrompt] with a short note of who is chatting appended, when [profileName] is set and not already said. */
    fun applyToSystemPrompt(systemPrompt: String, profileName: String): String {
        val name = normalize(profileName)
        val base = systemPrompt.trim()
        if (name.isEmpty()) return systemPrompt
        val note = "You are chatting with $name."
        if (base.lowercase().contains(note.lowercase())) return base
        return if (base.isNotEmpty()) "$base\n\n$note" else note
    }

    /**
     * The conversation to go on with when [profileName] starts chatting again: the one remembered for
     * them if it is still on the server and still theirs, else their most recently updated one, else
     * null (a new chat).
     */
    fun resumeFor(conversations: List<ConversationSummary>, profileName: String, rememberedId: String?): String? {
        val mine = conversations.filter { belongsTo(it.title, profileName) }
        if (rememberedId != null && mine.any { it.id == rememberedId }) return rememberedId
        return mine.maxByOrNull { it.updated }?.id
    }
}

/**
 * Who is chatting on this phone, kept as JSON in one file in the app's private files directory
 * ([FILE_NAME]): the active name, the people named here, and for each person the conversation they
 * last had open, so it survives app restarts.
 */
class ProfileStore(private val file: File) {
    private var name: String = ""
    private val people = ArrayList<String>()
    private val last = HashMap<String, String>()

    @Synchronized
    fun load() {
        name = ""
        people.clear()
        last.clear()
        if (!file.isFile) return
        try {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            name = Profile.normalize(root.optString("name", ""))
            val arr = root.optJSONArray("people")
            if (arr != null) for (i in 0 until arr.length()) addPerson(arr.optString(i, ""))
            root.optJSONObject("last")?.let { o ->
                for (k in o.keys()) o.optString(k, "").takeIf { it.isNotEmpty() }?.let { last[k] = it }
            }
        } catch (_: Exception) {
            name = ""
            people.clear()
            last.clear()
        }
    }

    @Synchronized
    fun save() {
        val root = JSONObject().put("name", name).put("people", org.json.JSONArray(people))
        root.put("last", JSONObject().also { o -> last.forEach { (k, v) -> o.put(k, v) } })
        try {
            file.writeText(root.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun name(): String = name

    @Synchronized
    fun setName(raw: String) {
        name = Profile.normalize(raw)
        addPerson(name)
    }

    @Synchronized
    fun people(): List<String> = people.toList()

    @Synchronized
    fun lastFor(profileName: String): String? = last[key(profileName)]

    @Synchronized
    fun setLast(profileName: String, id: String?) {
        if (id == null) last.remove(key(profileName)) else last[key(profileName)] = id
    }

    /** Forgets [id] wherever it was remembered (the conversation was deleted). */
    @Synchronized
    fun forget(id: String) {
        last.entries.removeAll { it.value == id }
    }

    private fun addPerson(raw: String) {
        val n = Profile.normalize(raw)
        if (n.isNotEmpty() && people.none { it.equals(n, ignoreCase = true) }) people.add(n)
    }

    private fun key(profileName: String) = Profile.normalize(profileName).lowercase()

    companion object {
        const val FILE_NAME = "profile.json"
    }
}
