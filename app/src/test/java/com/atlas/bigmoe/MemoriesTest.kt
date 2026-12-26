package com.atlas.bigmoe

import com.atlas.bigmoe.chat.Memories
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The Vocal MOE server's memories: household facts and each chatter's notes. */
class MemoriesTest {
    @Test
    fun parsesHouseholdAndChatters() {
        val m = Memories.parse(JSONObject("""{"household":"We live in Texas.","chatters":{"Sam":"Likes cats","Blair":""}}"""))
        assertEquals("We live in Texas.", m.household)
        assertEquals("Likes cats", m.chatters["Sam"])
        assertEquals("", m.chatters["Blair"])
    }

    @Test
    fun missingFieldsAreEmpty() {
        val m = Memories.parse(JSONObject("{}"))
        assertEquals("", m.household)
        assertEquals(emptyMap<String, String>(), m.chatters)
    }

    @Test
    fun chatterLookupIgnoresCase() {
        val m = Memories.parse(JSONObject("""{"chatters":{"Sam":"Likes cats"}}"""))
        assertEquals("Likes cats", m.forChatter("sam"))
        assertEquals("Likes cats", m.forChatter(" SAM "))
        assertEquals("", m.forChatter("Blair"))
        assertEquals("", m.forChatter(""))
    }

    @Test
    fun saveBodyCarriesHouseholdAndNamedChatter() {
        val b = Memories.saveBody("Family", "Sam", "Notes")
        assertEquals("Family", b.getString("household"))
        assertEquals("Sam", b.getString("chatter"))
        assertEquals("Notes", b.getString("text"))
    }

    @Test
    fun saveBodyOmitsChatterWhenUnnamed() {
        val b = Memories.saveBody("Family", "", "Notes")
        assertEquals("Family", b.getString("household"))
        assertFalse(b.has("chatter"))
        assertFalse(b.has("text"))
        val none = Memories.saveBody("Family", null, null)
        assertFalse(none.has("chatter"))
    }
}
