package com.atlas.bigmoe

import com.atlas.bigmoe.chat.ChatItem
import com.atlas.bigmoe.chat.ImageAttachments
import com.atlas.bigmoe.chat.ImageSizing
import com.atlas.bigmoe.chat.ItemReducer
import com.atlas.bigmoe.engine.ServerInfoParse
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Images with a message (docs/server-api.md, "Images"): the rules the web composer has, the bodies, the shapes. As in Vocal MOE. */
class ImageAttachmentsTest {
    private val png = "data:image/png;base64,iVBORw0KGgo="
    private val jpg = "data:image/jpeg;base64,/9j/4AAQ"

    @Test
    fun aMessageCarriesImagesOnlyWhenThereAreAny() {
        val plain = ItemReducer.messageBody("hi")
        assertEquals("hi", plain.getString("text"))
        assertFalse(plain.has("images"))
        assertEquals(1, plain.length())

        val withImages = ItemReducer.messageBody("what is this?", listOf(png, jpg))
        assertEquals("what is this?", withImages.getString("text"))
        val arr = withImages.getJSONArray("images")
        assertEquals(2, arr.length())
        assertEquals(png, arr.getString(0))
        assertEquals(jpg, arr.getString(1))
        assertEquals(2, withImages.length())
    }

    @Test
    fun anEditCarriesTheImagesItIsGivenAndNoneOtherwise() {
        val plain = ItemReducer.editBody("u3", "again")
        assertEquals("u3", plain.getString("item"))
        assertEquals("again", plain.getString("text"))
        assertFalse(plain.has("images"))

        val withImages = ItemReducer.editBody("u3", "again", listOf(png))
        assertEquals("u3", withImages.getString("item"))
        assertEquals(listOf(png), (0 until withImages.getJSONArray("images").length()).map { withImages.getJSONArray("images").getString(it) })
    }

    @Test
    fun aUserItemCarriesItsImagesAndOneWithoutReadsAsNone() {
        val item = ChatItem.of(JSONObject("""{"id":"u1","kind":"user","text":"look","images":["$png","$jpg"]}"""))
        assertEquals(listOf(png, jpg), item.images)
        assertEquals("look", item.text)
        assertTrue(ChatItem.of(JSONObject("""{"id":"u2","kind":"user","text":"plain"}""")).images.isEmpty())
        assertTrue(ChatItem.of(JSONObject("""{"id":"u3","kind":"user","text":"","images":null}""")).images.isEmpty())
    }

    @Test
    fun theServerSaysWhetherTheLoadedModelReadsImages() {
        assertTrue(ServerInfoParse.vision(JSONObject("""{"state":"ready","model":{"name":"m","vision":true,"n_ctx":16384}}""")))
        assertFalse(ServerInfoParse.vision(JSONObject("""{"state":"ready","model":{"name":"m","vision":false}}""")))
        assertFalse(ServerInfoParse.vision(JSONObject("""{"state":"ready","model":{"name":"m"}}""")))
        assertFalse(ServerInfoParse.vision(JSONObject("""{"state":"empty","model":null}""")))
        assertEquals(16384, ServerInfoParse.nCtx(JSONObject("""{"state":"ready","model":{"name":"m","n_ctx":16384}}""")))
        assertEquals(0, ServerInfoParse.nCtx(JSONObject("""{"state":"empty"}""")))
    }

    @Test
    fun onlyImagesUpToTheSizeAndCountLimitsAreAccepted() {
        assertNull(ImageAttachments.accept("image/png", 1234, 0))
        assertNull(ImageAttachments.accept("image/jpeg", ImageAttachments.MAX_BYTES, ImageAttachments.MAX_IMAGES - 1))
        assertEquals("Only images can be attached", ImageAttachments.accept("application/pdf", 10, 0))
        assertEquals("Only images can be attached", ImageAttachments.accept(null, 10, 0))
        assertEquals("An image can be at most 16 MB", ImageAttachments.accept("image/png", ImageAttachments.MAX_BYTES + 1, 0))
        assertEquals("At most 8 images go in one message", ImageAttachments.accept("image/png", 10, ImageAttachments.MAX_IMAGES))
        assertEquals("Only images can be attached", ImageAttachments.accept("text/plain", ImageAttachments.MAX_BYTES + 1, ImageAttachments.MAX_IMAGES))
        assertEquals(8, ImageAttachments.MAX_IMAGES)
        assertEquals(16L * 1024 * 1024, ImageAttachments.MAX_BYTES)
    }

    @Test
    fun aDataUrlIsTheBytesBase64OnOneLineAndReadsBack() {
        val bytes = ByteArray(300) { it.toByte() }
        val url = ImageAttachments.dataUrl("image/png", bytes)
        assertTrue(url.startsWith("data:image/png;base64,"))
        assertFalse(url.contains('\n'))
        assertArrayEquals(bytes, ImageAttachments.bytesOf(url))
        assertTrue(ImageAttachments.dataUrl(null, bytes).startsWith("data:image/jpeg;base64,"))
        assertTrue(ImageAttachments.dataUrl("application/octet-stream", bytes).startsWith("data:image/jpeg;base64,"))
        assertNull(ImageAttachments.bytesOf("https://example.com/a.png"))
        assertNull(ImageAttachments.bytesOf("data:image/png,notbase64"))
    }

    @Test
    fun aPhotoIsSizedToTheLongSideKeepingItsAspect() {
        assertEquals(1024 to 768, ImageSizing.scaledSize(4096, 3072, 1024))
        assertEquals(768 to 1024, ImageSizing.scaledSize(3072, 4096, 1024))
        assertNull(ImageSizing.scaledSize(800, 600, 1024))
        assertNull(ImageSizing.scaledSize(4096, 3072, 0))
        assertEquals(4, ImageSizing.sampleSize(4096, 3072, 1024))
        assertEquals(1, ImageSizing.sampleSize(1500, 1000, 1024))
    }
}
