package com.atlas.bigmoe.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.atlas.bigmoe.R
import com.atlas.bigmoe.chat.Chat
import com.atlas.bigmoe.chat.ChatRow
import com.atlas.bigmoe.chat.GeneratedImages
import com.atlas.bigmoe.chat.DocumentFiles
import com.atlas.bigmoe.chat.FileAttachments
import com.atlas.bigmoe.chat.ImageAttachments
import com.atlas.bigmoe.chat.ImageShrink
import com.atlas.bigmoe.chat.ConversationSummary
import com.atlas.bigmoe.chat.ItemReducer
import com.atlas.bigmoe.chat.Prefill
import com.atlas.bigmoe.chat.Profile
import com.atlas.bigmoe.engine.ApiException
import com.atlas.bigmoe.engine.Server
import com.atlas.bigmoe.text.Words
import com.atlas.bigmoe.voice.Call
import com.atlas.bigmoe.voice.Voice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The chat, laid out as DarkProof's ChatScreen: the conversations (held by the BigMo server,
 * docs/agent.md) in a drawer; the open one in the middle as its messages; the composer at the bottom
 * where a thumb reaches it, with DarkProof's voice controls (replies read aloud, microphone, call).
 * Standalone: no models, plan, tools or figures of a local engine; the server answers. Images and
 * files go with a message from the composer's "+" menu, as in Vocal MOE.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(modifier: Modifier = Modifier) {
    val chat by Chat.state.collectAsStateWithLifecycle()
    val server by Server.state.collectAsStateWithLifecycle()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf<ConversationSummary?>(null) }
    var renaming by remember { mutableStateOf<ConversationSummary?>(null) }
    val ctx = LocalContext.current
    // Download PDF: fetch that conversation's full messages from the server (it may not be the open
    // one), draw the PDF, and save it to Downloads. On Android 8-9 the storage permission is asked
    // for first when it is missing.
    var pendingDownload by remember { mutableStateOf<ConversationSummary?>(null) }
    fun saveDownload(c: ConversationSummary) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val full = com.atlas.bigmoe.chat.ConversationFull.of(Server.api().conversation(c.id))
                    val title = full.summary.title.ifEmpty { c.title }
                    val bytes = java.io.ByteArrayOutputStream().use { out ->
                        ConversationPdf.write(out, title, com.atlas.bigmoe.chat.ConversationExport.turns(title, full.items),
                            SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date()))
                        out.toByteArray()
                    }
                    ConversationPdf.saveToDownloads(ctx, com.atlas.bigmoe.chat.ConversationExport.fileName(title, java.time.LocalDate.now()), bytes)
                }
            }
            result.onSuccess { Toast.makeText(ctx, "Saved to Downloads: " + it, Toast.LENGTH_LONG).show() }
                .onFailure { Toast.makeText(ctx, "Couldn't download the conversation: " + (it.message ?: "unknown error"), Toast.LENGTH_LONG).show() }
        }
    }
    val askStorage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val c = pendingDownload
        pendingDownload = null
        if (c != null) {
            if (granted) saveDownload(c) else Toast.makeText(ctx, "Storage permission is needed to save to Downloads.", Toast.LENGTH_LONG).show()
        }
    }
    fun downloadPdf(c: ConversationSummary) {
        if (Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingDownload = c
            askStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else saveDownload(c)
    }
    var showSystem by remember { mutableStateOf(false) }
    var showProfile by remember { mutableStateOf(false) }
    var showMemories by remember { mutableStateOf(false) }
    // Who's chatting: the drawer lists that person's chats, or everyone's.
    var showAllPeople by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(server.serverUp) { if (server.serverUp) Chat.refreshConversations() }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            // The drawer is the shell: ink, its words on-shell, the open conversation's row lit.
            ModalDrawerSheet(drawerContainerColor = tokens.shell, drawerContentColor = tokens.onShell) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) { BrandMark() }
                    FilledTonalButton(
                        onClick = { Chat.newConversation(); scope.launch { drawer.close() } }, shape = Corner,
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = tokens.shellHi, contentColor = tokens.onShell),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(Words.t("conversation.new"))
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = tokens.shellHi)
                ProfileChip(
                    chat.profile, onClick = { showProfile = true }, onShell = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
                MemoriesButton(
                    onClick = { showMemories = true }, onShell = true,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
                if (chat.profile.isNotEmpty() || chat.people.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (chat.profile.isNotEmpty()) {
                            FilterChip(selected = !showAllPeople, onClick = { showAllPeople = false }, label = { Text("Mine") })
                        }
                        FilterChip(
                            selected = showAllPeople || chat.profile.isEmpty(), onClick = { showAllPeople = true },
                            label = { Text("All") },
                        )
                    }
                }
                Text(
                    Words.t("conversation.list"), style = MaterialTheme.typography.titleSmall, color = tokens.onShellMuted,
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp),
                )
                val stamp = remember { SimpleDateFormat("d MMM HH:mm", Locale.getDefault()) }
                // A filter on the titles, as the web sidebar's search: only what is listed, nothing fetched.
                var query by rememberSaveable { mutableStateOf("") }
                val mineOnly = chat.profile.isNotEmpty() && !showAllPeople
                val listed = remember(chat.conversations, query, mineOnly, chat.profile) {
                    val q = query.trim()
                    chat.conversations
                        .filter { !mineOnly || Profile.belongsTo(it.title, chat.profile) }
                        .filter { q.isEmpty() || it.title.contains(q, ignoreCase = true) }
                }
                if (chat.conversations.isNotEmpty()) {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        placeholder = { Text(Words.t("conversation.search")) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, contentDescription = Words.t("action.close")) } },
                        shape = Corner,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = tokens.onShell, unfocusedTextColor = tokens.onShell,
                            focusedBorderColor = tokens.onShellMuted, unfocusedBorderColor = tokens.shellHi,
                            focusedPlaceholderColor = tokens.onShellMuted, unfocusedPlaceholderColor = tokens.onShellMuted,
                            focusedLeadingIconColor = tokens.onShellMuted, unfocusedLeadingIconColor = tokens.onShellMuted,
                            focusedTrailingIconColor = tokens.onShellMuted, unfocusedTrailingIconColor = tokens.onShellMuted,
                            cursorColor = tokens.onShell,
                        ),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                if (chat.conversations.isNotEmpty() && listed.isEmpty() && !(mineOnly && query.isBlank())) {
                    Text(
                        Words.t("conversation.noMatch"), style = MaterialTheme.typography.bodySmall, color = tokens.onShellMuted,
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp),
                    )
                }
                if (chat.conversations.isNotEmpty() && listed.isEmpty() && mineOnly && query.isBlank()) {
                    Text(
                        "No chats for " + chat.profile + " yet.",
                        style = MaterialTheme.typography.bodySmall, color = tokens.onShellMuted,
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp),
                    )
                }
                if (chat.conversations.isEmpty()) {
                    Text(
                        Words.t("conversation.none"),
                        style = MaterialTheme.typography.bodySmall, color = tokens.onShellMuted,
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp),
                    )
                }
                val rowColours = NavigationDrawerItemDefaults.colors(
                    selectedContainerColor = tokens.shellHi,
                    unselectedContainerColor = Color.Transparent,
                    selectedTextColor = tokens.onShell,
                    unselectedTextColor = tokens.onShell,
                    selectedBadgeColor = tokens.onShellMuted,
                    unselectedBadgeColor = tokens.onShellMuted,
                )
                LazyColumn(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                    items(listed, key = { it.id }) { c ->
                        var menu by remember { mutableStateOf(false) }
                        NavigationDrawerItem(
                            colors = rowColours,
                            selected = c.id == chat.open?.id,
                            onClick = { Chat.open(c.id); scope.launch { drawer.close() } },
                            label = {
                                Column {
                                    Text(c.title.ifEmpty { Words.t("conversation.untitled") }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        val meta = c.updated.takeIf { it > 0 }?.let { stamp.format(Date(it)) }.orEmpty()
                                        Text(meta, fontSize = 11.sp, color = tokens.onShellMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                        ConversationStateChip(c.state)
                                    }
                                }
                            },
                            badge = {
                                Box {
                                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More", tint = tokens.onShellMuted) }
                                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                        DropdownMenuItem(text = { Text(Words.t("conversation.rename")) }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { menu = false; renaming = c })
                                        DropdownMenuItem(text = { Text("Download PDF") }, onClick = { menu = false; downloadPdf(c) })
                                        DropdownMenuItem(text = { Text(Words.t("action.delete")) }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { menu = false; confirmDelete = c })
                                    }
                                }
                            },
                        )
                    }
                }
            }
        },
    ) {
        Column(modifier.fillMaxSize()) {
            TopAppBar(
                // The open conversation's title, and while it is answered the model writing it, in small words under it.
                title = { ChatTitle(chat.open?.title, if (chat.running || chat.sending) server.model else null) },
                navigationIcon = {
                    IconButton(onClick = { scope.launch { drawer.open() } }) { Icon(Icons.Filled.Menu, contentDescription = Words.t("conversation.list")) }
                },
                actions = {
                    ProfileChip(chat.profile, onClick = { showProfile = true }, onShell = true, modifier = Modifier.widthIn(max = 170.dp))
                    IconButton(onClick = { showSystem = true }) { Icon(Icons.Filled.Info, contentDescription = Words.t("system.show")) }
                    if (chat.open != null) {
                        IconButton(onClick = { Chat.newConversation() }) { Icon(Icons.Filled.Add, contentDescription = Words.t("conversation.new")) }
                    }
                },
                colors = shellTopBarColors(),
            )
            Transcript(Modifier.weight(1f))
            Composer()
        }
    }

    confirmDelete?.let { c ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete this conversation?") },
            text = { Text("\"" + c.title.ifEmpty { "New chat" } + "\" and everything in it is removed from the Vocal MOE server.") },
            confirmButton = { TextButton(onClick = { Chat.delete(c.id); confirmDelete = null }) { Text(Words.t("action.delete"), color = tokens.err) } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(Words.t("action.cancel")) } },
        )
    }
    if (showProfile) ProfileDialog(chat, server.serverUp) { showProfile = false }
    if (showMemories) MemoriesDialog(chat.profile) { showMemories = false }
    if (showSystem) SystemPromptDialog(chat.open?.id, chat.system) { showSystem = false }
    renaming?.let { c ->
        var title by remember(c.id) { mutableStateOf(c.title) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(Words.t("conversation.rename")) },
            text = { OutlinedTextField(value = title, onValueChange = { title = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = { Chat.rename(c.id, title.trim()); renaming = null }, enabled = title.isNotBlank()) { Text(Words.t("action.save")) } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text(Words.t("action.cancel")) } },
        )
    }
}

@Composable
fun ConversationStateChip(state: String) {
    when (state) {
        ConversationSummary.STATE_RUNNING -> Chip("running", tokens.accentInk)
        ConversationSummary.STATE_ERROR -> Chip("error", tokens.err)
    }
}

@Composable
private fun Transcript(modifier: Modifier) {
    val chat by Chat.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val shown = chat.items
    // The items with the /imagine images the PC keeps with this conversation, each after its item.
    val rows = remember(shown, chat.chatImages) { ChatRow.place(shown, chat.chatImages) }
    val againOn = remember(shown) { ItemReducer.answerAgainOn(shown) }
    val working = chat.running && shown.lastOrNull()?.streaming != true
    val total = shown.size + (if (working || chat.sending) 1 else 0) + (if (chat.error != null) 1 else 0)
    val lastText = chat.items.lastOrNull()?.let { it.text.length + it.reasoning.length } ?: 0

    // Follow the tail only while the person is parked at the bottom: scrolling back to re-read a
    // long answer must not fight a per-token scroll command.
    var followTail by remember { mutableStateOf(true) }
    val atBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            last == null || (last.index == info.totalItemsCount - 1 && last.offset + last.size <= info.viewportEndOffset)
        }
    }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) followTail = false }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling -> if (!scrolling) followTail = atBottom }
    }
    LaunchedEffect(total, lastText, followTail) {
        if (followTail && total > 0) runCatching { listState.scrollToItem(total - 1, Int.MAX_VALUE) }
    }

    Box(modifier.fillMaxWidth()) {
        if (chat.opening) {
            LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }
        val empty = shown.isEmpty() && chat.chatImages.isEmpty() && chat.error == null && !chat.sending && !chat.opening
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(rows) { row ->
                when (row) {
                    is ChatRow.Item -> ItemView(row.item, answerAgain = row.item.id == againOn, running = chat.running || chat.sending)
                    is ChatRow.Image -> ImagineImage(row.image)
                }
            }
            if (chat.imagining) {
                item(key = "imagining") {
                    Text(
                        if (chat.editing) "Editing the image on the PC…" else "Making the image on the PC…",
                        style = MaterialTheme.typography.bodySmall, color = tokens.muted,
                    )
                }
            }
            if (working || chat.sending) {
                item(key = "working") { WaitingRow(chat.sending, chat.prefill) }
            }
            chat.error?.let { err ->
                item(key = "error") { ErrorCard(err, chat.errorCode) }
            }
        }
        if (empty) EmptyChat(chat.unsupported)
        if (!followTail && !atBottom && total > 0) {
            val scope = rememberCoroutineScope()
            FilledTonalButton(
                shape = Corner,
                // Pinned again at once: the answer goes on streaming under the scroll.
                onClick = { followTail = true; scope.launch { listState.animateScrollToItem(total - 1, Int.MAX_VALUE) } },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
            ) { Text(Words.t("conversation.jump")) }
        }
    }
}

/** The empty conversation: the server's state in words, and the question. */
@Composable
private fun EmptyChat(unsupported: Boolean) {
    val server by Server.state.collectAsStateWithLifecycle()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (unsupported) {
                Text("This server keeps no conversations.", style = MaterialTheme.typography.titleMedium)
                Text(
                    "The Vocal MOE server does not offer conversations (/api/conversations). Update Vocal MOE on the computer.",
                    style = MaterialTheme.typography.bodyMedium, color = tokens.muted, textAlign = TextAlign.Center,
                )
                return@Column
            }
            val status = when {
                !server.serverUp -> server.error ?: "Connecting to " + server.baseUrl + "…"
                server.modelState == "loading" || server.modelState == "planning" -> Words.t("buddy.loading")
                server.model != null -> "Connected · " + server.model
                else -> "Connected to " + server.baseUrl
            }
            Text(
                status, style = MaterialTheme.typography.bodyLarge, color = if (server.serverUp) tokens.muted else tokens.err,
                textAlign = TextAlign.Center, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Spacer(Modifier.height(20.dp))
            Text(Words.t("conversation.welcome"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text("Type a message, tap the microphone, or start a call.", style = MaterialTheme.typography.bodyLarge, color = tokens.muted, textAlign = TextAlign.Center)
        }
    }
}

/** Why a send or a run failed, decided on by its code; the fix sits beside it. */
@Composable
private fun ErrorCard(err: String, code: String) {
    BmoeCard(colour = tokens.errTint, padding = 12.dp) {
        Text(err, color = tokens.text, style = MaterialTheme.typography.bodyMedium)
        val contextFull = code == ApiException.CODE_CONTEXT_FULL
        if (contextFull) {
            Text("The conversation has filled the model's context.", style = MaterialTheme.typography.bodySmall, color = tokens.muted)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Spacer(Modifier.weight(1f))
            if (contextFull) TextButton(onClick = { Chat.newConversation() }) { Text(Words.t("conversation.new")) }
            TextButton(onClick = { Chat.clearError() }) { Text(Words.t("action.dismiss")) }
        }
    }
}

/** The composer: the prompt and Send, or Stop while an answer is written, with DarkProof's voice controls. */
@Composable
private fun Composer() {
    val chat by Chat.state.collectAsStateWithLifecycle()
    val server by Server.state.collectAsStateWithLifecycle()
    // DarkProof voice: the switch for replies read aloud, and the microphone listening.
    val voiceOn by Voice.enabled.collectAsStateWithLifecycle()
    val listening by Voice.listening.collectAsStateWithLifecycle()
    // DarkProof voice: a hands-free call is on.
    val inCall by Call.active.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var prompt by rememberSaveable { mutableStateOf("") }
    // DarkProof voice: why the microphone could not listen.
    var voiceError by remember { mutableStateOf("") }
    // The images going with the next message, as the data URLs they will be sent as. Not saved
    // across a process death: a few photos are more than a saved state may hold.
    var images by remember { mutableStateOf(listOf<String>()) }
    var imageError by remember { mutableStateOf("") }
    // Vocal MOE: the file picked with "File", read into the labelled block that goes before the
    // question (a text file, or a PDF's text); a scanned PDF goes as its pages, in [images].
    var fileBlock by remember { mutableStateOf<String?>(null) }
    var fileName by remember { mutableStateOf("") }
    var fileNotice by remember { mutableStateOf("") }
    var analyzing by remember { mutableStateOf(false) }
    // Vocal MOE: the page images a scanned PDF put in [images], so removing its chip removes them.
    var filePages by remember { mutableStateOf(listOf<String>()) }
    // Where the camera writes: kept across the camera activity, which may have this one killed meanwhile.
    var cameraUri by rememberSaveable { mutableStateOf<String?>(null) }

    // The bytes are read off the main thread (a photo is megabytes); the rules (how many, how
    // large, images only: the web composer's, in ImageAttachments) and every write of the screen's
    // state run on it. Of a pick with several refusals the first reason stays under the thumbnails,
    // and nothing past the count limit is read: the rule the three UIs share.
    fun attach(uris: List<Uri>, deleteAfter: Boolean = false) {
        if (uris.isEmpty()) return
        scope.launch {
            imageError = ""
            for (uri in uris) {
                if (images.size >= ImageAttachments.MAX_IMAGES) {
                    if (imageError.isEmpty()) imageError = ImageAttachments.accept(ImageAttachments.DEFAULT_MIME, 0, images.size).orEmpty()
                    if (deleteAfter) withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.delete(uri, null, null) } }
                    break
                }
                val (mime, bytes) = withContext(Dispatchers.IO) {
                    val mime = ctx.contentResolver.getType(uri)
                    // Sent at the size Vocal MOE sends a photo at by default (shrunk and turned upright here),
                    // so a larger original may be read before it is.
                    val longSide = ImageShrink.LONG_SIDE
                    val limit = if (longSide > 0) 3 * ImageAttachments.MAX_BYTES else ImageAttachments.MAX_BYTES
                    val raw = runCatching { ctx.contentResolver.openInputStream(uri)?.use { readUpTo(it, limit + 1) } }.getOrNull()
                    if (deleteAfter) runCatching { ctx.contentResolver.delete(uri, null, null) }
                    if (raw == null || raw.size > limit || mime?.startsWith("image/") != true) mime to raw
                    else ImageShrink.shrink(mime, raw, longSide)
                }
                val why = if (bytes == null) Words.t("composer.image.unreadable") else ImageAttachments.accept(mime, bytes.size.toLong(), images.size)
                if (why != null) {
                    if (imageError.isEmpty()) imageError = why
                    continue
                }
                images = images + ImageAttachments.dataUrl(mime, bytes!!)
            }
        }
    }

    // Vocal MOE: the system file picker, for a text file or a PDF; no storage permission.
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            analyzing = true
            imageError = ""
            fileNotice = ""
            val budget = FileAttachments.charBudget(server.nCtx, -1)
            val slots = ImageAttachments.MAX_IMAGES - images.size
            val vision = server.vision
            val result = withContext(Dispatchers.IO) {
                DocumentFiles.read(ctx, uri, budget, vision, slots, ImageShrink.LONG_SIDE)
            }
            when (result) {
                is DocumentFiles.Result.Text -> {
                    images = images - filePages.toSet()
                    filePages = emptyList()
                    fileBlock = result.block
                    fileName = result.name
                    if (result.truncated) fileNotice = "\"" + result.name + "\" was cut to fit the model's context."
                }
                is DocumentFiles.Result.Pages -> {
                    images = (images - filePages.toSet()) + result.images
                    filePages = result.images
                    fileBlock = null
                    fileName = result.name
                    fileNotice = if (result.pagesTotal > result.images.size) {
                        "\"" + result.name + "\" is a scanned PDF: its first ${result.images.size} of ${result.pagesTotal} pages go as images."
                    } else {
                        "\"" + result.name + "\" is a scanned PDF: its pages go as images."
                    }
                }
                is DocumentFiles.Result.Error -> imageError = result.message
            }
            analyzing = false
        }
    }
    // The system photo picker: several at once, image types only, and no storage permission.
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(ImageAttachments.MAX_IMAGES)) { uris ->
        attach(uris)
    }
    // The camera app writes into this app's cache through the FileProvider; the bytes are read
    // into the message and the file dropped. The contract needs no CAMERA permission.
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val uri = cameraUri?.let(Uri::parse)
        cameraUri = null
        if (uri != null) {
            if (taken) attach(listOf(uri), deleteAfter = true) else runCatching { ctx.contentResolver.delete(uri, null, null) }
        }
    }
    fun capture() {
        val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", File(dir, "capture-${System.currentTimeMillis()}.jpg"))
        cameraUri = uri.toString()
        try {
            takePicture.launch(uri)
        } catch (_: ActivityNotFoundException) {
            cameraUri = null
            imageError = "No camera app is installed"
        }
    }

    // DarkProof voice: what was heard goes the Send button's way (the same Chat.send); a send not
    // taken puts the words in the field, with the images and the file, so nothing is lost. The typed prompt is left alone.
    fun sendHeard(text: String) {
        val attached = images
        val file = fileBlock
        val fileLabel = fileName
        val notice = fileNotice
        val pages = filePages
        images = emptyList()
        imageError = ""
        fileBlock = null
        fileName = ""
        fileNotice = ""
        filePages = emptyList()
        Chat.send(FileAttachments.compose(listOfNotNull(file), text), attached) { ok ->
            if (!ok) scope.launch {
                prompt = text
                images = attached
                fileBlock = file
                fileName = fileLabel
                fileNotice = notice
                filePages = pages
                // DarkProof voice: a call ends when its words were not taken.
                Call.hangUp()
            }
        }
    }
    fun listen() {
        Voice.startListening(ctx, onText = { text -> sendHeard(text) }, onProblem = { voiceError = it })
    }
    // DarkProof voice: a call sends what it hears the same way.
    fun startCall() {
        Call.start(ctx, send = { sendHeard(it) }, problem = { voiceError = it })
    }
    // DarkProof voice: whether the permission asked was for a call (else for the microphone).
    var callAsked by remember { mutableStateOf(false) }
    // DarkProof voice: the Bluetooth permission (Android 12+) for a headset's microphone, asked once after the microphone's; denied, the phone's mic is used.
    var btForCall by remember { mutableStateOf(false) }
    val askBt = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        if (btForCall) startCall() else listen()
        btForCall = false
    }
    fun proceed(call: Boolean) {
        if (Voice.needsBtPermission(ctx)) {
            Voice.markBtAsked(ctx)
            btForCall = call
            askBt.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else if (call) startCall() else listen()
    }
    // DarkProof voice: the microphone permission, asked the first time the microphone is tapped.
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) proceed(callAsked) else voiceError = "Microphone permission is required for voice input."
        callAsked = false
    }
    // DarkProof voice: Whisper listens in its own pop-up; what it returns goes back to Voice.
    val whisperPopup = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        Voice.whisperResult(r.resultCode, r.data)
    }
    DisposableEffect(whisperPopup) {
        Voice.whisperLaunch = { whisperPopup.launch(it) }
        onDispose { Voice.whisperLaunch = null }
    }
    // DarkProof voice: the microphone: stop while listening, else listen (asking for the permission first).
    fun mic() {
        voiceError = ""
        if (listening) {
            Voice.stopListening()
        } else if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askMic.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            proceed(false)
        }
    }
    // DarkProof voice: the handset: hang up during a call, else start one (asking for the permission first).
    fun call() {
        voiceError = ""
        if (inCall) {
            Call.hangUp()
        } else if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            callAsked = true
            askMic.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            proceed(true)
        }
    }
    // DarkProof voice: leaving the screen stops listening, and ends a call.
    DisposableEffect(Unit) { onDispose { Call.hangUp(); Voice.stopListening() } }
    // DarkProof voice: the screen stays on for the length of a call.
    val view = LocalView.current
    DisposableEffect(inCall) {
        view.keepScreenOn = inCall
        onDispose { view.keepScreenOn = false }
    }

    // A sheet with a field's edge: where the next message is written.
    Surface(
        color = tokens.surface, shape = SheetCorner, border = BorderStroke(1.dp, tokens.lineStrong),
        modifier = Modifier.fillMaxWidth().imePadding().padding(horizontal = 12.dp).padding(top = 4.dp, bottom = 10.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            if (images.isNotEmpty() || fileName.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    images.forEachIndexed { i, src ->
                        Box {
                            ImageThumb(src, ComposerThumb)
                            FilledIconButton(
                                onClick = { images = images.filterIndexed { k, _ -> k != i } },
                                modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(20.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(containerColor = tokens.surface, contentColor = tokens.text),
                            ) { Icon(Icons.Filled.Close, contentDescription = Words.t("composer.image.remove"), Modifier.size(14.dp)) }
                        }
                    }
                    // Vocal MOE: the file going with the next message, removed with its x.
                    if (fileName.isNotEmpty()) {
                        Surface(
                            shape = Corner, color = tokens.surface2, border = BorderStroke(1.dp, tokens.line),
                            modifier = Modifier.height(ComposerThumb),
                        ) {
                            Row(Modifier.padding(start = 12.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(fileName, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))
                                IconButton(onClick = { images = images - filePages.toSet(); filePages = emptyList(); fileBlock = null; fileName = ""; fileNotice = "" }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Filled.Close, contentDescription = "Remove file", Modifier.size(14.dp))
                                }
                            }
                        }
                    }
                }
            }
            // Vocal MOE: while a picked file is read, and a cut file or a scanned PDF's pages.
            if (analyzing) {
                Text("Analyzing document…", style = MaterialTheme.typography.bodySmall, color = tokens.muted, modifier = Modifier.padding(horizontal = 16.dp).padding(top = 6.dp))
            }
            if (fileNotice.isNotEmpty()) {
                Text(fileNotice, style = MaterialTheme.typography.bodySmall, color = tokens.muted, modifier = Modifier.padding(horizontal = 16.dp).padding(top = 6.dp))
            }
            if (imageError.isNotEmpty()) {
                Text(imageError, color = tokens.err, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp).padding(top = 6.dp))
            }
            var more by remember { mutableStateOf(false) }
            // Whether an image can go: the loaded model reads them (GET /api/info, model.vision).
            // The entries stay, disabled, with the reason: the feature is learnt by seeing it.
            val imageWhy = when {
                !server.serverUp || server.modelState != "ready" || server.model == null -> Words.t("composer.image.noModel")
                !server.vision -> Words.t("composer.image.noVision")
                else -> null
            }
            // DarkProof voice: why the microphone could not listen.
            if (voiceError.isNotEmpty()) {
                Text(voiceError, color = tokens.err, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp).padding(top = 6.dp))
            }
            TextField(
                value = prompt,
                onValueChange = { prompt = it },
                placeholder = { Text(Words.t("composer.label")) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp).padding(top = 4.dp),
                maxLines = 6,
                shape = Corner,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                ),
            )
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Vocal MOE: the "+" menu holds the other ways in: an image from the photos, a photo taken
                // now, a text file or a PDF.
                Box {
                    IconButton(onClick = { more = true }) { Icon(Icons.Filled.Add, contentDescription = Words.t("composer.more")) }
                    DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                        DropdownMenuItem(
                            text = { Text(Words.t("composer.image")) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_image), null) },
                            enabled = imageWhy == null,
                            onClick = { more = false; pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        )
                        DropdownMenuItem(
                            text = { Text(Words.t("composer.camera")) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_photo_camera), null) },
                            enabled = imageWhy == null,
                            onClick = { more = false; capture() },
                        )
                        // Vocal MOE: a text file or a PDF, for every model.
                        DropdownMenuItem(
                            text = { Text("File") },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_description), null) },
                            enabled = !analyzing,
                            onClick = { more = false; pickFile.launch(FileAttachments.PICKER_TYPES) },
                        )
                        if (imageWhy != null) {
                            Text(
                                imageWhy, style = MaterialTheme.typography.bodySmall, color = tokens.muted,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).widthIn(max = 240.dp),
                            )
                        }
                    }
                }
                // DarkProof voice: replies read aloud, on or off (off by default).
                IconButton(onClick = { Voice.setEnabled(ctx, !voiceOn) }) {
                    Icon(
                        painterResource(if (voiceOn) R.drawable.ic_volume_up else R.drawable.ic_volume_off),
                        contentDescription = if (voiceOn) "Voice replies on" else "Voice replies off",
                        tint = if (voiceOn) tokens.text else tokens.muted,
                    )
                }
                Spacer(Modifier.weight(1f))
                // DarkProof voice: the handset, usable when Send would be; during a call, hang up.
                if (inCall) {
                    FilledIconButton(onClick = { call() }, colors = primaryIconButtonColors()) {
                        Icon(painterResource(R.drawable.ic_call_end), contentDescription = "Hang up")
                    }
                } else {
                    IconButton(
                        onClick = { call() },
                        enabled = server.serverUp && !chat.sending && !chat.running,
                    ) { Icon(painterResource(R.drawable.ic_call), contentDescription = "Start a voice call") }
                }
                // DarkProof voice: the microphone, usable when Send would be; while listening, a stop to cancel.
                // During a call the call has the microphone.
                if (listening && !inCall) {
                    FilledIconButton(onClick = { mic() }, colors = primaryIconButtonColors()) {
                        Icon(painterResource(R.drawable.ic_stop), contentDescription = "Stop listening")
                    }
                } else {
                    IconButton(
                        onClick = { mic() },
                        enabled = !inCall && server.serverUp && !chat.sending && !chat.running,
                    ) { Icon(painterResource(R.drawable.ic_mic), contentDescription = "Speak") }
                }
                if (chat.running) {
                    // DarkProof voice: Stop also silences the voice, and the cut-off reply is not read.
                    FilledTonalButton(onClick = { Voice.onUserStopped(); Chat.stop() }, shape = Corner, contentPadding = PaddingValues(horizontal = 16.dp)) { Text(Words.t("composer.stop")) }
                } else {
                    FilledIconButton(
                        shape = Corner,
                        colors = primaryIconButtonColors(),
                        onClick = {
                            // Drop focus so the keyboard retracts: the answer streams into the space it covered.
                            focus.clearFocus()
                            val text = prompt
                            // /imagine <description>: drawn on the PC, without asking the model.
                            val imagine = if (images.isEmpty() && fileBlock == null) GeneratedImages.imaginePrompt(text) else null
                            if (imagine != null) {
                                prompt = ""
                                Chat.imagine(imagine) { ok -> if (!ok) scope.launch { prompt = text } }
                                return@FilledIconButton
                            }
                            // /edit <instructions>: edits the attached photo, or else the latest image
                            // made in this chat, on the PC, without asking the model.
                            val edit = if (fileBlock == null) GeneratedImages.editPrompt(text) else null
                            if (edit != null) {
                                val attachedPhoto = images.firstOrNull()
                                val attached = images
                                prompt = ""
                                images = emptyList()
                                Chat.edit(edit, attachedPhoto) { ok ->
                                    if (!ok) scope.launch {
                                        prompt = text
                                        images = attached
                                    }
                                }
                                return@FilledIconButton
                            }
                            val attached = images
                            val file = fileBlock
                            val fileLabel = fileName
                            val notice = fileNotice
                            val pages = filePages
                            prompt = ""
                            images = emptyList()
                            imageError = ""
                            fileBlock = null
                            fileName = ""
                            fileNotice = ""
                            filePages = emptyList()
                            // Not taken: what was to go comes back, and the error card says why.
                            Chat.send(FileAttachments.compose(listOfNotNull(file), text), attached) { ok ->
                                if (!ok) scope.launch {
                                    prompt = text
                                    images = attached
                                    fileBlock = file
                                    fileName = fileLabel
                                    fileNotice = notice
                                    filePages = pages
                                }
                            }
                        },
                        enabled = (prompt.isNotBlank() || images.isNotEmpty() || fileBlock != null) && !analyzing && server.serverUp && !chat.sending,
                    ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = Words.t("composer.send")) }
                }
            }
        }
    }
}

/**
 * Where the answer will be, before its first word: a few words on the stage, and while the prompt is
 * read a thin bar that fills with the server's own count ([Prefill]).
 */
@Composable
private fun WaitingRow(sending: Boolean, prefill: Prefill?) {
    val server by Server.state.collectAsStateWithLifecycle()
    val loading = server.modelState == "loading" || server.modelState == "planning"
    val reading = prefill?.reading == true
    var long by remember { mutableStateOf(false) }
    LaunchedEffect(reading) {
        long = false
        if (reading) {
            kotlinx.coroutines.delay(Prefill.LONG_READ_MS)
            long = true
        }
    }
    val share by androidx.compose.animation.core.animateFloatAsState(prefill?.share ?: 0f, label = "read")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = tokens.muted)
        Column(Modifier.widthIn(max = 240.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val words = when {
                loading -> Words.t("buddy.loading")
                sending -> Words.t("waiting.sending")
                reading -> if (long) Words.t("waiting.readingLong") else Words.t("waiting.reading")
                else -> Words.t("buddy.thinking")
            }
            Text(words, style = MaterialTheme.typography.bodySmall, color = tokens.muted, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (prefill?.worthABar == true) {
                LinearProgressIndicator(
                    progress = { share }, modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = tokens.seal, trackColor = tokens.line, drawStopIndicator = {},
                )
            }
        }
    }
}

/** The bar's title: the conversation's (or "New conversation"), and under it the model answering, if one is. */
@Composable
private fun ChatTitle(title: String?, model: String?) {
    Column {
        Text(title?.ifEmpty { null } ?: Words.t("conversation.new"), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        if (model != null) {
            Text(model, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = tokens.onShellMuted)
        }
    }
}

/**
 * The system prompt of conversation [id], or of the new chat when [id] is null, as in DarkProof's
 * ChatScreen, plus saved presets (personalities): save the prompt under a name, load one with a tap,
 * or delete one. Presets and the active prompt are kept on the phone.
 */
@Composable
private fun SystemPromptDialog(id: String?, current: String, onDismiss: () -> Unit) {
    val presets by Chat.presets.collectAsStateWithLifecycle()
    var own by remember(id) { mutableStateOf(current) }
    var name by remember(id) { mutableStateOf("") }
    var error by remember(id) { mutableStateOf("") }
    var note by remember(id) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Words.t("system.title")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    Words.t("system.lead"),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = own,
                    onValueChange = { own = it },
                    enabled = !saving,
                    placeholder = { Text(Words.t("system.placeholder")) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 10,
                )
                if (error.isNotEmpty()) Text(error, fontSize = 13.sp, color = warnColor())
                if (note.isNotEmpty()) Text(note, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider()
                Text("Saved prompts (personalities)", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        enabled = !saving,
                        placeholder = { Text("Preset name") },
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = {
                            val saved = Chat.savePreset(name, own)
                            if (saved != null) {
                                note = "Saved prompt \"" + saved.name + "\"."
                                name = ""
                            }
                        },
                        enabled = name.isNotBlank() && !saving,
                        shape = Corner,
                    ) { Text("Save preset") }
                }
                if (presets.isEmpty()) {
                    Text(
                        "No saved prompts yet. Name the system prompt and tap Save preset.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                presets.forEach { preset ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            preset.name,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).clickable(enabled = !saving) {
                                saving = true
                                error = ""
                                Chat.loadPreset(preset.id) { loaded ->
                                    saving = false
                                    if (loaded == null) error = Words.t("system.failed") + " " + Chat.state.value.error.orEmpty()
                                    else {
                                        own = loaded
                                        name = preset.name
                                        note = "Loaded prompt \"" + preset.name + "\"."
                                    }
                                }
                            }.padding(vertical = 10.dp),
                        )
                        TextButton(enabled = !saving, onClick = {
                            saving = true
                            error = ""
                            Chat.loadPreset(preset.id) { loaded ->
                                saving = false
                                if (loaded == null) error = Words.t("system.failed") + " " + Chat.state.value.error.orEmpty()
                                else {
                                    own = loaded
                                    name = preset.name
                                    note = "Loaded prompt \"" + preset.name + "\"."
                                }
                            }
                        }) { Text("Load") }
                        IconButton(enabled = !saving, onClick = {
                            Chat.deletePreset(preset.id)
                            note = "Deleted prompt \"" + preset.name + "\"."
                        }) { Icon(Icons.Filled.Delete, contentDescription = "Delete " + preset.name) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = own != current && !saving, onClick = {
                saving = true
                error = ""
                Chat.setSystem(own) { ok ->
                    saving = false
                    if (!ok) error = "${Words.t("system.failed")} ${Chat.state.value.error.orEmpty()}"
                    else onDismiss()
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(Words.t("action.close")) } },
    )
}


/** The thumbnail of an image waiting to be sent: smaller than in the transcript, it sits above the keyboard. */
private val ComposerThumb = 64.dp

/** Up to [limit] bytes of [input]: a file past the largest image allowed is refused without being read whole. */
private fun readUpTo(input: InputStream, limit: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    var left = limit
    while (left > 0) {
        val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
        if (n < 0) break
        out.write(buf, 0, n)
        left -= n
    }
    return out.toByteArray()
}
