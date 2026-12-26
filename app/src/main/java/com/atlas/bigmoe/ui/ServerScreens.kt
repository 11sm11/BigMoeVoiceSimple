package com.atlas.bigmoe.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.atlas.bigmoe.engine.Server

/**
 * The first screen until signed in: the BigMo server's address and key. BigMo desktop shows both
 * under Serve on the network (each http://<address>:<port> on the computer's networks, and the key).
 */
@Composable
fun ConnectScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val server by Server.state.collectAsStateWithLifecycle()
    val saved = remember { Server.saved(ctx) }
    var url by rememberSaveable { mutableStateOf(saved.baseUrl) }
    var key by rememberSaveable { mutableStateOf(saved.key) }
    var remember by rememberSaveable { mutableStateOf(saved.remember) }
    Column(
        modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        BrandMark(colour = tokens.text)
        Text("Sign in to your Vocal MOE server", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Hint("On the computer running Vocal MOE, turn on Serve on the network. It shows the address to use here and the key.")
        OutlinedTextField(
            value = url, onValueChange = { url = it }, singleLine = true,
            label = { Text("Server address") }, placeholder = { Text("http://<computer-address>:8765") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            enabled = !server.connecting, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = key, onValueChange = { key = it }, singleLine = true,
            label = { Text("Password or API key") }, placeholder = { Text("Chat password or admin API key from Vocal MOE") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            enabled = !server.connecting, modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = remember, onCheckedChange = { remember = it }, enabled = !server.connecting)
            Text("Remember the key on this phone (encrypted)", fontSize = 14.sp)
        }
        server.error?.let { Text(it, color = tokens.err, style = MaterialTheme.typography.bodyMedium) }
        Button(
            onClick = { Server.signIn(ctx, url, key, remember) },
            enabled = !server.connecting && url.isNotBlank(),
            shape = Corner, colors = primaryButtonColors(), modifier = Modifier.fillMaxWidth(),
        ) { Text(if (server.connecting) "Signing in…" else "Sign in") }
        Hint("The connection is plain HTTP on your home network, as Vocal MOE serves it: use it on a network you trust.")
    }
}

/** Settings: the server signed in to, and DarkProof's Input/Output Audio section. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val server by Server.state.collectAsStateWithLifecycle()
    var voiceOpen by rememberSaveable { mutableStateOf(true) }
    var alwaysListeningOpen by rememberSaveable { mutableStateOf(true) }
    val chat by com.atlas.bigmoe.chat.Chat.state.collectAsStateWithLifecycle()
    var showProfile by remember { mutableStateOf(false) }
    var showMemories by remember { mutableStateOf(false) }
    Column(modifier.fillMaxSize()) {
        TopAppBar(title = { Text("Settings") }, colors = shellTopBarColors())
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BmoeCard(padding = 12.dp) {
                Text("Vocal MOE server", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.primary)
                Text(server.baseUrl, fontSize = 14.sp)
                Text(
                    when {
                        !server.serverUp -> server.error ?: "Connecting…"
                        server.model != null -> "Connected · " + server.model
                        else -> "Connected · no model loaded"
                    },
                    fontSize = 13.sp, color = if (server.serverUp) MaterialTheme.colorScheme.onSurfaceVariant else tokens.err,
                )
                Row {
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(onClick = { Server.signOut(ctx) }, shape = Corner) { Text("Sign out") }
                }
            }
            BmoeCard(padding = 12.dp) {
                Text("Who's chatting?", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.primary)
                Hint("Each person's chats are kept apart, on this phone and in Vocal MOE.")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfileChip(chat.profile, onClick = { showProfile = true }, modifier = Modifier.weight(1f, fill = false))
                    MemoriesButton(onClick = { showMemories = true })
                }
            }
            VoiceSection(voiceOpen) { voiceOpen = !voiceOpen }
            AlwaysListeningSection(alwaysListeningOpen) { alwaysListeningOpen = !alwaysListeningOpen }
        }
    }
    if (showProfile) ProfileDialog(chat, server.serverUp) { showProfile = false }
    if (showMemories) MemoriesDialog(chat.profile) { showMemories = false }
}
