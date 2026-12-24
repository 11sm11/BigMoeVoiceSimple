package com.atlas.bigmoe.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.atlas.bigmoe.chat.ChatImage
import com.atlas.bigmoe.engine.ApiException
import com.atlas.bigmoe.engine.Server
import kotlinx.coroutines.CancellationException
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Generated images, decoded for the chat: a transcript scrolls past the same ones. */
private val generated = LruCache<String, Bitmap>(12)

/** The full-resolution PNG bytes of the last few images fetched, so a download saves them as they are. */
private val generatedBytes = object : LruCache<String, ByteArray>(4 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ByteArray): Int = value.size
}

/** The full-resolution PNG bytes of the image [file], from the last fetch or fetched again. */
private fun generatedPng(file: String): ByteArray =
    generatedBytes.get(file) ?: Server.api().generatedImage(file).also { generatedBytes.put(file, it) }

private const val SAVE_DIR = "Vocal MOE"

/**
 * Saves the PNG [bytes] as [name] in Pictures/Vocal MOE, where the gallery shows it. Android 10+ uses
 * MediaStore.Images (no permission); Android 8-9 writes to the public Pictures folder, which needs the
 * WRITE_EXTERNAL_STORAGE permission. Returns the saved file name.
 */
private fun saveToPictures(ctx: Context, name: String, bytes: ByteArray): String {
    if (Build.VERSION.SDK_INT >= 29) {
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + SAVE_DIR)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Pictures is not available.")
        try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw IOException("Could not write the file.")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
        return name
    }
    @Suppress("DEPRECATION")
    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), SAVE_DIR)
    if (!dir.exists() && !dir.mkdirs()) throw IOException("Pictures is not available.")
    var out = File(dir, name)
    val stem = name.removeSuffix(".png")
    var n = 1
    while (out.exists()) { out = File(dir, stem + " (" + n + ").png"); n++ }
    out.outputStream().use { it.write(bytes) }
    MediaScannerConnection.scanFile(ctx, arrayOf(out.absolutePath), arrayOf("image/png"), null)
    return out.name
}

/** Where the image [file] the PC made stands: still loading, loaded, or failed with why. */
private sealed class GeneratedState {
    object Loading : GeneratedState()
    class Loaded(val bitmap: Bitmap) : GeneratedState()
    class Failed(val message: String) : GeneratedState()
}

/** The image [file] the PC made, fetched from the server with its key; a failure says why. */
private fun fetchGenerated(file: String): GeneratedState {
    generated.get(file)?.let { return GeneratedState.Loaded(it) }
    val bytes = try {
        Server.api().generatedImage(file).also { generatedBytes.put(file, it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        val m = e.message.orEmpty().trim()
        return GeneratedState.Failed(if (m.startsWith("HTTP ")) m else "HTTP " + e.status + if (m.isEmpty()) "" else ": " + m)
    } catch (e: Exception) {
        return GeneratedState.Failed(e.message?.trim().orEmpty().ifEmpty { e.javaClass.simpleName })
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return GeneratedState.Failed("Could not decode image")
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= 1024 && bounds.outHeight / (sample * 2) >= 1024) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        ?: return GeneratedState.Failed("Could not decode image")
    generated.put(file, bitmap)
    return GeneratedState.Loaded(bitmap)
}

/** An image made on the PC, shown in the chat at up to the width of the screen. */
@Composable
fun GeneratedImage(file: String, modifier: Modifier = Modifier) {
    var retry by remember(file) { mutableIntStateOf(0) }
    val state by produceState<GeneratedState>(
        initialValue = generated.get(file)?.let { GeneratedState.Loaded(it) } ?: GeneratedState.Loading,
        file,
        retry,
    ) {
        if (value !is GeneratedState.Loaded) {
            value = GeneratedState.Loading
            value = withContext(Dispatchers.IO) { fetchGenerated(file) }
        }
    }
    val s = state
    if (s is GeneratedState.Loaded) {
        // The image card frame: the picture, then Download and Copy on the frame under it.
        Surface(
            color = tokens.surface,
            shape = SmallCorner,
            border = sheetBorder,
            modifier = modifier.widthIn(max = 512.dp).fillMaxWidth(),
        ) {
            Column {
                Image(
                    s.bitmap.asImageBitmap(),
                    contentDescription = "Generated image",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth(),
                )
                ImageActionBar(file)
            }
        }
        return
    }
    val failed = s as? GeneratedState.Failed
    Surface(
        color = tokens.surface2,
        shape = SmallCorner,
        modifier = modifier.widthIn(max = 320.dp).fillMaxWidth().heightIn(min = 120.dp)
            .then(if (failed != null) Modifier.clickable { retry++ } else Modifier),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(12.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (failed == null) {
                    Text("Loading image…", style = MaterialTheme.typography.labelSmall, color = tokens.muted)
                } else {
                    Text(
                        failed.message,
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.muted,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        "Tap to retry",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.muted,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

/**
 * Writes the full-resolution PNG of [file] to cache/shared_images, where the FileProvider may hand it out,
 * and puts its content URI on the clipboard so another app can paste the image.
 */
private fun copyImageToClipboard(ctx: Context, file: String) {
    val name = file.substringAfterLast('/').ifEmpty { "image.png" }.let { if (it.endsWith(".png")) it else "$it.png" }
    val dir = File(ctx.cacheDir, "shared_images")
    if (!dir.exists() && !dir.mkdirs()) throw IOException("Could not prepare the image.")
    val out = File(dir, name)
    out.writeBytes(generatedPng(file))
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", out)
    val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newUri(ctx.contentResolver, name, uri))
}

/** The compact action bar on the image card frame: Download (to Pictures/Vocal MOE) and Copy (to the clipboard). */
@Composable
private fun ImageActionBar(file: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
    ) {
        DownloadImageButton(file)
        CopyImageButton(file)
    }
}

/** A compact "Copy" button: copies the full-resolution PNG image to the clipboard. */
@Composable
private fun CopyImageButton(file: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var copying by remember(file) { mutableStateOf(false) }
    var copied by remember(file) { mutableStateOf(false) }
    TextButton(
        enabled = !copying,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        onClick = {
            if (!copying) {
                copying = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { copyImageToClipboard(ctx, file) } }
                    copying = false
                    result.onSuccess {
                        copied = true
                        Toast.makeText(ctx, "Image copied", Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(ctx, "Couldn't copy the image: " + (it.message ?: "unknown error"), Toast.LENGTH_LONG).show()
                    }
                }
            }
        },
    ) {
        Text(
            if (copying) "Copying…" else if (copied) "Copied" else "Copy",
            style = MaterialTheme.typography.labelSmall,
            color = tokens.muted,
        )
    }
}

/** A compact "Download" button: saves the full-resolution PNG to Pictures/Vocal MOE. */
@Composable
private fun DownloadImageButton(file: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var saving by remember(file) { mutableStateOf(false) }
    var saved by remember(file) { mutableStateOf(false) }
    fun save() {
        if (saving) return
        saving = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = file.substringAfterLast('/').ifEmpty { "image.png" }.let { if (it.endsWith(".png")) it else "$it.png" }
                    saveToPictures(ctx, name, generatedPng(file))
                }
            }
            saving = false
            result.onSuccess {
                saved = true
                Toast.makeText(ctx, "Saved to Pictures/Vocal MOE: " + it, Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(ctx, "Couldn't save the image: " + (it.message ?: "unknown error"), Toast.LENGTH_LONG).show()
            }
        }
    }
    val askStorage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) save() else Toast.makeText(ctx, "Storage permission is needed to save to Pictures.", Toast.LENGTH_LONG).show()
    }
    Row {
        TextButton(
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            enabled = !saving,
            onClick = {
                if (Build.VERSION.SDK_INT < 29 &&
                    ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    askStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                } else save()
            },
        ) {
            Text(
                if (saving) "Saving…" else if (saved) "Saved" else "Download",
                style = MaterialTheme.typography.labelSmall,
                color = tokens.muted,
            )
        }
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
