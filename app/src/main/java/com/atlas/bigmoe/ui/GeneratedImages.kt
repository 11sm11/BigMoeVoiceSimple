package com.atlas.bigmoe.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.atlas.bigmoe.chat.ChatImage
import com.atlas.bigmoe.engine.Server
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Generated images, decoded for the chat: a transcript scrolls past the same ones. */
private val generated = LruCache<String, Bitmap>(12)

/** The image [file] the PC made, fetched from the server with its key; null when it cannot be had. */
private fun fetchGenerated(file: String): Bitmap? {
    generated.get(file)?.let { return it }
    val bytes = runCatching { Server.api().generatedImage(file) }.getOrNull() ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= 1024 && bounds.outHeight / (sample * 2) >= 1024) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.also { generated.put(file, it) }
}

/** An image made on the PC, shown in the chat at up to the width of the screen. */
@Composable
fun GeneratedImage(file: String, modifier: Modifier = Modifier) {
    val bitmap by produceState<Bitmap?>(initialValue = generated.get(file), file) {
        if (value == null) value = withContext(Dispatchers.IO) { fetchGenerated(file) }
    }
    val b = bitmap
    if (b == null) {
        Surface(color = tokens.surface2, shape = SmallCorner, modifier = modifier.widthIn(max = 320.dp).fillMaxWidth().heightIn(min = 120.dp)) {}
    } else {
        Image(
            b.asImageBitmap(),
            contentDescription = "Generated image",
            contentScale = ContentScale.FillWidth,
            modifier = modifier.widthIn(max = 512.dp).fillMaxWidth().clip(SmallCorner),
        )
    }
}

/** An /imagine image kept with the conversation, with its description under it. */
@Composable
fun ImagineImage(image: ChatImage) {
    Box(Modifier.fillMaxWidth()) {
        androidx.compose.foundation.layout.Column {
            GeneratedImage(image.file)
            if (image.prompt.isNotEmpty()) {
                Text(
                    "/imagine " + image.prompt,
                    style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                    color = tokens.muted,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}
