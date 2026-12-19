package com.atlas.bigmoe

import com.atlas.bigmoe.chat.ChatItem
import com.atlas.bigmoe.chat.ConversationFull
import com.atlas.bigmoe.chat.ConversationSummary
import com.atlas.bigmoe.chat.ItemReducer
import com.atlas.bigmoe.chat.timeMs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The chat's client-side rules (docs/agent.md): the transcript, Answer again, the migration, the shapes. */
class ChatTest {
    private fun user(id: String, text: String = "q $id") = ChatItem(id, ChatItem.KIND_USER, text = text)
    private fun answer(id: String, text: String = "a $id", streaming: Boolean = false) =
        ChatItem(id, ChatItem.KIND_ASSISTANT, text = text, streaming = streaming)

    // ── the reducer ──

    @Test
    fun anItemIsUpsertedInPlaceAndANewOneAppended() {
        var items = ItemReducer.upsert(emptyList(), user("a", "hi"))
        items = ItemReducer.upsert(items, answer("b", "x", streaming = true))
        items = ItemReducer.upsert(items, ChatItem("c", ChatItem.KIND_NOTICE, text = "n"))
        // b finishes: it changes where it is, the order stays the order of first appearance.
        items = ItemReducer.upsert(items, answer("b", "xy"))
        assertEquals(listOf("a", "b", "c"), items.map { it.id })
        assertEquals("xy", items[1].text)
        assertFalse(items[1].streaming)
    }

    @Test
    fun aDeltaAppendsAndStartsAnItemItHasNotSeen() {
        var items = ItemReducer.delta(emptyList(), "m", "Hel", null)
        assertEquals(1, items.size)
        assertTrue(items[0].streaming)
        assertEquals(ChatItem.KIND_ASSISTANT, items[0].kind)
        items = ItemReducer.delta(items, "m", "lo", "because")
        items = ItemReducer.delta(items, "m", null, " so")
        assertEquals("Hello", items[0].text)
        assertEquals("because so", items[0].reasoning)
        // The whole item lands at the end of the stream: it replaces what the deltas built.
        items = ItemReducer.upsert(items, ChatItem("m", ChatItem.KIND_ASSISTANT, text = "Hello!", streaming = false))
        assertEquals("Hello!", items.single().text)
        assertFalse(items.single().streaming)
    }

    @Test
    fun eventsOfAnotherConversationChangeNothing() {
        val items = listOf(ChatItem("a", ChatItem.KIND_USER, text = "hi"))
        val other = JSONObject().put("conversation", "other").put("item", JSONObject().put("id", "z").put("kind", "user").put("text", "x"))
        assertEquals(items, ItemReducer.apply("open", items, "item", other))
        assertEquals(items, ItemReducer.apply(null, items, "item", other))
        val mine = JSONObject().put("conversation", "open").put("item", "m").put("text", "Hi")
        assertEquals("Hi", ItemReducer.apply("open", items, "delta", mine).last().text)
        val whole = JSONObject().put("conversation", "open").put("item", JSONObject().put("id", "a").put("kind", "user").put("text", "edited"))
        assertEquals("edited", ItemReducer.apply("open", items, "item", whole).single().text)
    }

    @Test
    fun aConversationEventUpdatesItsRowAndAddsAnUnknownOneOnTop() {
        val list = listOf(ConversationSummary("old", "Old", updated = 1_000), ConversationSummary("b", "B", updated = 2_000))
        val moved = ItemReducer.conversation(list, JSONObject().put("id", "old").put("state", "running").put("updated", 3))
        assertEquals(listOf("old", "b"), moved.map { it.id })
        assertEquals("running", moved[0].state)
        assertEquals("Old", moved[0].title)
        val added = ItemReducer.conversation(list, JSONObject().put("id", "elsewhere").put("title", "From the web UI").put("state", "running"))
        assertEquals("elsewhere", added.first().id)
        assertEquals(3, added.size)
    }

    // ── Answer again ──

    @Test
    fun answerAgainSitsOnTheLastWholeAnswerAndResendsTheLastQuestion() {
        val items = listOf(user("1"), answer("2"), user("3", "again?"), answer("4"), ChatItem("5", ChatItem.KIND_NOTICE, text = "slow"))
        // A notice after the answer does not move it; only the last answer carries it.
        assertEquals("4", ItemReducer.answerAgainOn(items))
        val last = ItemReducer.lastUser(items)!!
        assertEquals("3", last.id)
        assertEquals("again?", last.text)
        // The edit route drops the question and what follows it, then sends it again as it was.
        assertEquals(listOf("1", "2"), ItemReducer.before(items, last.id).map { it.id })
        val body = ItemReducer.editBody(last.id, last.text)
        assertEquals("3", body.getString("item"))
        assertEquals("again?", body.getString("text"))
        assertEquals(2, body.length())
    }

    @Test
    fun noAnswerAgainWhileStreamingOrWithoutAQuestion() {
        assertNull(ItemReducer.answerAgainOn(listOf(user("1"), answer("2", streaming = true))))
        // A question waiting for its answer: the earlier answer is not the last one any more.
        assertNull(ItemReducer.answerAgainOn(listOf(user("1"), answer("2"), user("3"))))
        assertNull(ItemReducer.answerAgainOn(listOf(answer("1"))))
        assertNull(ItemReducer.answerAgainOn(emptyList()))
        assertEquals(listOf("1"), ItemReducer.before(listOf(user("1")), "missing").map { it.id })
    }

    // ── the contract's shapes ──

    @Test
    fun conversationAndItemsDecode() {
        val o = JSONObject(
            """{"id":"c1","title":"Fix","state":"running","updated":1761580800,
               "items":[{"id":"1","kind":"user","text":"go"},
                        {"id":"2","kind":"assistant","text":"ok","reasoning":"hm","streaming":true},
                        {"id":"5","kind":"notice","text":"Context nearly full","level":"warn"}]}""",
        )
        val c = ConversationFull.of(o)
        assertEquals(1761580800_000L, c.summary.updated)
        assertTrue(c.summary.busy)
        assertEquals(3, c.items.size)
        assertTrue(c.items[1].streaming)
        assertEquals("hm", c.items[1].reasoning)
        assertEquals("warn", c.items[2].level)
    }

    @Test
    fun aSparseConversationDecodesToDefaults() {
        val c = ConversationSummary.of(JSONObject("""{"id":"x","title":null}"""))
        assertEquals("", c.title)
        assertEquals(ConversationSummary.STATE_IDLE, c.state)
        assertFalse(c.busy)
        assertEquals(0L, c.updated)
    }

    @Test
    fun timesInEveryEncoding() {
        assertEquals(1_000_000_000_000L, timeMs(1_000_000_000L))
        assertEquals(1_000_000_000_000L, timeMs(1_000_000_000_000L))
        assertEquals(1_000_000_000_000L, timeMs("2001-09-09T01:46:40Z"))
        assertEquals(0L, timeMs(null))
        assertEquals(0L, timeMs("soon"))
    }
}
