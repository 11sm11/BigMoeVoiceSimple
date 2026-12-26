package com.atlas.bigmoe.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlas.bigmoe.chat.Chat

/** The "Memories" button, placed next to or below "Chatting as Name". [onShell] for the drawer's colours. */
@Composable
fun MemoriesButton(onClick: () -> Unit, modifier: Modifier = Modifier, onShell: Boolean = false) {
    OutlinedButton(
        onClick = onClick,
        shape = Corner,
        border = BorderStroke(1.dp, if (onShell) tokens.onShellMuted else MaterialTheme.colorScheme.outline),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (onShell) tokens.onShell else MaterialTheme.colorScheme.onSurface),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        modifier = modifier,
    ) { Text("Memories", style = MaterialTheme.typography.labelLarge) }
}

/**
 * Edits the memories kept on the Vocal MOE computer, like the system prompt: the active chatter's
 * notes (when someone is named) and the household's family facts, then Save.
 */
@Composable
fun MemoriesDialog(profile: String, onDismiss: () -> Unit) {
    val named = profile.isNotEmpty()
    var loading by remember { mutableStateOf(true) }
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var mine by remember { mutableStateOf("") }
    var household by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(profile) {
        Chat.loadMemories { m, err ->
            loading = false
            if (m != null) {
                mine = m.forChatter(profile)
                household = m.household
                loaded = true
            } else error = err.orEmpty()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Memories") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (loading) Text("Loading…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (named) {
                    Text(profile + "'s memories", fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    OutlinedTextField(
                        value = mine, onValueChange = { mine = it },
                        enabled = loaded && !saving,
                        placeholder = { Text("Things to remember about " + profile) },
                        modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8,
                    )
                }
                Text("Household (family facts)", fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                OutlinedTextField(
                    value = household, onValueChange = { household = it },
                    enabled = loaded && !saving,
                    placeholder = { Text("Common facts for everyone in the family") },
                    modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8,
                )
                if (!named) Hint("Pick who's chatting to edit that person's memories.")
                if (error.isNotEmpty()) Text(error, fontSize = 13.sp, color = warnColor())
            }
        },
        confirmButton = {
            TextButton(
                enabled = loaded && !saving,
                onClick = {
                    saving = true
                    error = ""
                    Chat.saveMemories(household, profile, if (named) mine else null) { ok, err ->
                        saving = false
                        if (ok) onDismiss() else error = err.orEmpty()
                    }
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
