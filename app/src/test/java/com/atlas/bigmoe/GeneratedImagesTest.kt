package com.atlas.bigmoe

import com.atlas.bigmoe.chat.ChatImage
import com.atlas.bigmoe.chat.ChatItem
import com.atlas.bigmoe.chat.ChatRow
import com.atlas.bigmoe.chat.GeneratedImages
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GeneratedImagesTest {
    private fun tool(result: String, state: String = "done") =
        ChatItem(id = "t1", kind = ChatItem.KIND_TOOL, tool = "generate_image", state = state, result = result)

    @Test
    fun toolResultNamesItsImage() {
        val r = "Generated the image in 9 s and saved it as C:\\sd\\img-1.png. It is shown to the person in the chat. [[vocalmoe-image:img-20261224-091500-0a1b.png]]"
        assertEquals(listOf("img-20261224-091500-0a1b.png"), GeneratedImages.toolImages(tool(r)))
        assertEquals(emptyList<String>(), GeneratedImages.toolImages(tool(r, state = "running")))
        assertEquals(emptyList<String>(), GeneratedImages.toolImages(tool("no image here")))
        assertEquals(emptyList<String>(), GeneratedImages.toolImages(tool("[[vocalmoe-image:..\\x.png]]")))
    }

    @Test
    fun imagineCommand() {
        assertEquals("a red fox", GeneratedImages.imaginePrompt("  /imagine a red fox "))
        assertEquals("", GeneratedImages.imaginePrompt("/IMAGINE"))
        assertNull(GeneratedImages.imaginePrompt("imagine a fox"))
        assertNull(GeneratedImages.imaginePrompt("/imagined"))
    }

    @Test
    fun editCommand() {
        assertEquals("make it night", GeneratedImages.editPrompt("  /edit make it night "))
        assertEquals("", GeneratedImages.editPrompt("/EDIT"))
        assertEquals("two\nlines", GeneratedImages.editPrompt("/edit two\nlines"))
        assertNull(GeneratedImages.editPrompt("edit a fox"))
        assertNull(GeneratedImages.editPrompt("/edited"))
        assertNull(GeneratedImages.editPrompt("/imagine a fox"))
    }

    @Test
    fun latestImageIsTheLastOneShown() {
        val a = ChatItem(id = "a", kind = ChatItem.KIND_USER)
        val made = ChatItem(
            id = "t1", kind = ChatItem.KIND_TOOL, tool = "generate_image", state = "done",
            result = "Generated. [[vocalmoe-image:img-tool.png]]",
        )
        val b = ChatItem(id = "b", kind = ChatItem.KIND_ASSISTANT)
        assertNull(GeneratedImages.latestImage(listOf(a, b), emptyList()))
        val start = ChatImage("i0", "img-start.png", "start", "")
        val afterA = ChatImage("i1", "img-a.png", "fox", "a")
        val gone = ChatImage("i2", "img-gone.png", "gone", "zz")
        // Start images and those whose item is gone come first, so they are not the latest.
        assertEquals("img-start.png", GeneratedImages.latestImage(listOf(a, b), listOf(start)))
        assertEquals("img-a.png", GeneratedImages.latestImage(listOf(a, b), listOf(start, gone, afterA)))
        // A generate_image tool result after a's image is later than it.
        assertEquals("img-tool.png", GeneratedImages.latestImage(listOf(a, made, b), listOf(afterA)))
        // An edit kept after the tool call is the latest.
        val afterTool = ChatImage("i3", "img-edit.png", "night", "t1")
        assertEquals("img-edit.png", GeneratedImages.latestImage(listOf(a, made, b), listOf(afterA, afterTool)))
    }

    @Test
    fun imagineImagesGoAfterTheirItem() {
        val a = ChatItem(id = "a", kind = ChatItem.KIND_USER)
        val b = ChatItem(id = "b", kind = ChatItem.KIND_ASSISTANT)
        val list = ChatImage.list(
            JSONArray(
                """[{"id":"i0","file":"img-0.png","prompt":"start","after":""},
                    {"id":"i1","file":"img-1.png","prompt":"fox","after":"a"},
                    {"id":"i2","file":"img-2.png","prompt":"gone","after":"zz"},
                    {"id":"i3","file":"../bad.png","prompt":"bad","after":"b"}]""",
            ),
        )
        assertEquals(3, list.size)
        val rows = ChatRow.place(listOf(a, b), list).map {
            when (it) {
                is ChatRow.Item -> it.item.id
                is ChatRow.Image -> it.image.id
            }
        }
        assertEquals(listOf("i0", "i2", "a", "i1", "b"), rows)
    }
}
