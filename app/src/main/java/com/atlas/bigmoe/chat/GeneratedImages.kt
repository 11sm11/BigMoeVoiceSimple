package com.atlas.bigmoe.chat

import org.json.JSONArray
import org.json.JSONObject

/**
 * Images the Vocal MOE Windows app made with its local image generation (Desktop beta 1.30), as a
 * client on the network sees them. The model's generate_image tool names its image at the end of
 * its result with [[vocalmoe-image:<file>]]; the /imagine images kept with a conversation are
 * listed by GET /api/generated-images/chat/<id>, each after the item it follows ("" at the start);
 * and an image's bytes come from GET /api/generated-images/file/<file>. Pure, so it is tested
 * without Android.
 */
object GeneratedImages {
    private val MARKER = Regex("""\[\[vocalmoe-image:([A-Za-z0-9._-]+\.png)\]\]""")
    private val SAFE = Regex("""[A-Za-z0-9._-]+\.png""")

    /** A bare file name the server serves; anything else is never asked for. */
    fun safeName(name: String): Boolean = name.length in 5..120 && SAFE.matches(name) && !name.contains("..")

    /** The saved images a generate_image tool result names. */
    fun toolImages(item: ChatItem): List<String> =
        if (item.kind != ChatItem.KIND_TOOL || item.state != "done") emptyList()
        else MARKER.findAll(item.result).map { it.groupValues[1] }.filter(::safeName).toList()

    /** The prompt of a chat message that is the /imagine command, or null when it is not one. */
    fun imaginePrompt(text: String): String? {
        val m = Regex("""^/imagine(?:\s+([\s\S]*))?$""", RegexOption.IGNORE_CASE).find(text.trim()) ?: return null
        return (m.groupValues[1]).trim()
    }

    /** The instructions of a chat message that is the /edit command, or null when it is not one. */
    fun editPrompt(text: String): String? {
        val m = Regex("""^/edit(?:\s+([\s\S]*))?$""", RegexOption.IGNORE_CASE).find(text.trim()) ?: return null
        return (m.groupValues[1]).trim()
    }

    /**
     * The latest generated image of a conversation, in the order the transcript shows them: the
     * /imagine and /edit images kept with it ([chatImages]), and the images of finished
     * generate_image tool calls among [items]. Null when there is none.
     */
    fun latestImage(items: List<ChatItem>, chatImages: List<ChatImage>): String? {
        var latest: String? = null
        for (row in ChatRow.place(items, chatImages)) {
            when (row) {
                is ChatRow.Image -> latest = row.image.file
                is ChatRow.Item -> toolImages(row.item).lastOrNull()?.let { latest = it }
            }
        }
        return latest
    }
}

/** An /imagine image kept with a conversation, after the item it follows ("" at the start). */
data class ChatImage(val id: String, val file: String, val prompt: String, val after: String) {
    companion object {
        fun list(a: JSONArray?): List<ChatImage> =
            a?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val o: JSONObject = arr.optJSONObject(i) ?: return@mapNotNull null
                    val file = o.optString("file")
                    if (!GeneratedImages.safeName(file)) return@mapNotNull null
                    ChatImage(o.optString("id").ifEmpty { file }, file, o.str("prompt"), o.str("after"))
                }
            }.orEmpty()
    }
}

/** One row of the transcript: an item, or an /imagine image. */
sealed class ChatRow {
    data class Item(val item: ChatItem) : ChatRow()
    data class Image(val image: ChatImage) : ChatRow()

    companion object {
        /**
         * The items with the /imagine images put after the item each follows, as the desktop app
         * places them: an image whose item is gone (edited away) or that came before any item goes first.
         */
        fun place(items: List<ChatItem>, images: List<ChatImage>): List<ChatRow> {
            if (images.isEmpty()) return items.map { Item(it) }
            val known = items.map { it.id }.toSet()
            val rows = mutableListOf<ChatRow>()
            images.filter { it.after.isEmpty() || it.after !in known }.forEach { rows += Image(it) }
            for (it in items) {
                rows += Item(it)
                images.filter { im -> im.after.isNotEmpty() && im.after == it.id }.forEach { im -> rows += Image(im) }
            }
            return rows
        }
    }
}
