package com.atlas.bigmoe.chat

import org.json.JSONObject

/**
 * The memories kept by the Vocal MOE server on the computer (`GET`/`PUT /api/memories`): the
 * household's family facts, shared by everyone, and each chatter's own notes, keyed by their
 * "Who's chatting?" name. Edited by hand in the Memories dialog; the server adds them to the chat.
 */
data class Memories(val household: String = "", val chatters: Map<String, String> = emptyMap()) {
    /** The notes saved for [name], looked up case-insensitively; "" when there are none. */
    fun forChatter(name: String): String {
        val key = Profile.normalize(name)
        if (key.isEmpty()) return ""
        return chatters.entries.firstOrNull { it.key.trim().equals(key, ignoreCase = true) }?.value ?: ""
    }

    companion object {
        fun parse(o: JSONObject): Memories {
            val chatters = LinkedHashMap<String, String>()
            o.optJSONObject("chatters")?.let { c ->
                for (k in c.keys()) {
                    val v = c.opt(k)
                    if (v is String) chatters[k] = v
                }
            }
            return Memories(o.optString("household", ""), chatters)
        }

        /**
         * The PUT body: [household] when given, and [chatter]'s notes [text] when a chatter is named
         * and [text] is given. An unnamed chatter sends the household only.
         */
        fun saveBody(household: String?, chatter: String?, text: String?): JSONObject {
            val body = JSONObject()
            if (household != null) body.put("household", household)
            val name = Profile.normalize(chatter ?: "")
            if (name.isNotEmpty() && text != null) body.put("chatter", name).put("text", text)
            return body
        }

        const val UNSUPPORTED = "Update Vocal MOE on your computer to use Memories."
    }
}
