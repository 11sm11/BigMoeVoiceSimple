package com.atlas.bigmoe.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.atlas.bigmoe.voice.AlwaysListening
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.atlas.bigmoe.voice.Voice
import com.atlas.bigmoe.voice.VoxNexusAsr
import com.atlas.bigmoe.voice.WakeWordTokenizer

/**
 * DarkProof voice: Settings > Input/Output Audio: which engine reads a reply aloud and which one
 * hears the microphone. Defaults keep the voice as it was: SherpaTTS out, the phone's recognizer in.
 * Laid out like Settings > Images (ImageSettings.kt).
 */
@Composable
fun VoiceSection(open: Boolean, onToggle: () -> Unit) {
    val ctx = LocalContext.current
    val tts by Voice.ttsEngine.collectAsStateWithLifecycle()
    val stt by Voice.sttEngine.collectAsStateWithLifecycle()
    val stream by Voice.streamOutput.collectAsStateWithLifecycle()
    val btMic by Voice.btMic.collectAsStateWithLifecycle()
    val listenFloor by Voice.sttListenFloorSec.collectAsStateWithLifecycle()
    val silenceAfter by Voice.sttSilenceAfterSec.collectAsStateWithLifecycle()
    val voxState by VoxNexusAsr.modelState.collectAsStateWithLifecycle()
    var hfToken by remember { mutableStateOf("") }
    val importZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) VoxNexusAsr.importFromZipUri(ctx, uri)
    }
    LaunchedEffect(open, stt) {
        if (open || stt == Voice.STT_VOXNEXUS) VoxNexusAsr.refreshStatus(ctx)
    }
    val ttsEngines = remember(open, tts) { Voice.availableTtsEngines(ctx) }
    val ttsLabel = ttsEngines.firstOrNull { it.packageName == tts }?.label ?: Voice.ttsName(tts)
    BmoeCard(padding = 12.dp) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onToggle)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Input/Output Audio", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                Text(
                    "$ttsLabel · ${Voice.sttName(stt)}",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
                Text(if (open) "v" else ">", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Hint("The voice that reads replies, and the ear behind the microphone.")
        }
        if (!open) return@BmoeCard
        Text("Voice output", fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        ttsEngines.forEach { option ->
            val label = if (option.packageName == Voice.SHERPA_ENGINE) "${option.label} (default)" else option.label
            val help = when (option.packageName) {
                Voice.SHERPA_ENGINE -> "On this phone. Speaks in the voice picked in the SherpaTTS app."
                Voice.GOOGLE_TTS -> "Google's engine. Some voices are made on Google's servers."
                Voice.NEUVOICE_TTS -> "On this phone. Uses the voice picked in the NeuVoice app, including a cloned voice."
                Voice.SYSTEM_TTS -> "The phone's default text-to-speech engine."
                else -> "Installed text-to-speech engine."
            }
            VoiceChoice(label, help, tts == option.packageName) {
                Voice.setTtsEngine(ctx, option.packageName)
            }
        }
        OutlinedButton(
            onClick = { Voice.testVoice(ctx) },
            shape = Corner,
            modifier = Modifier.padding(top = 4.dp),
        ) {
            Text("Test voice")
        }
        SwitchRow(
            "Stream voice output",
            "Start reading while the reply is still being written, sentence by sentence. Off: the reply is read once it is finished.",
            stream,
        ) { Voice.setStreamOutput(ctx, it) }
        Text("Voice input", fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        VoiceChoice("Android default", "The phone's own recognizer. On most phones that is Google's.", stt == Voice.STT_ANDROID) {
            Voice.setSttEngine(ctx, Voice.STT_ANDROID)
        }
        VoiceChoice("Whisper", "On this phone, through the Whisper app (F-Droid). Fetches its model once, then works offline.", stt == Voice.STT_WHISPER) {
            Voice.setSttEngine(ctx, Voice.STT_WHISPER)
        }
        VoiceChoice("VoxNexus", "24M-parameter English ASR (~27 MB), runs on this phone with no separate app.", stt == Voice.STT_VOXNEXUS) {
            Voice.setSttEngine(ctx, Voice.STT_VOXNEXUS)
        }
        if (stt == Voice.STT_VOXNEXUS) {
            VoxNexusModelPanel(
                state = voxState,
                hfToken = hfToken,
                onHfTokenChange = { hfToken = it },
                onDownload = { VoxNexusAsr.downloadFromHuggingFace(ctx, hfToken) },
                onImportZip = { importZip.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                onDelete = { VoxNexusAsr.deleteModel(ctx) },
            )
        }
        SecondsStepper(
            "Listening floor",
            "Keeps listening at least this long, whatever you say. Applies to Android default, Whisper and VoxNexus.",
            listenFloor,
            com.atlas.bigmoe.voice.STT_LISTEN_FLOOR_MIN_SEC,
            com.atlas.bigmoe.voice.STT_LISTEN_FLOOR_MAX_SEC,
        ) { Voice.setSttListenFloorSec(ctx, it) }
        SecondsStepper(
            "Silence after",
            "After the floor, ends the listen once it has been quiet this long. Applies to Android default, Whisper and VoxNexus.",
            silenceAfter,
            com.atlas.bigmoe.voice.STT_SILENCE_AFTER_MIN_SEC,
            com.atlas.bigmoe.voice.STT_SILENCE_AFTER_MAX_SEC,
        ) { Voice.setSttSilenceAfterSec(ctx, it) }
        SwitchRow(
            "Use Bluetooth headset mic",
            "Listen through a connected Bluetooth headset's microphone. With none connected, the phone's microphone is used.",
            btMic,
        ) { Voice.setBtMic(ctx, it) }
        Hint(VOICE_PRIVACY)
    }
}

@Composable
private fun VoxNexusModelPanel(
    state: VoxNexusAsr.ModelState,
    hfToken: String,
    onHfTokenChange: (String) -> Unit,
    onDownload: () -> Unit,
    onImportZip: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(start = 32.dp, top = 4.dp, bottom = 6.dp)) {
        when (state) {
            is VoxNexusAsr.ModelState.Ready -> {
                Text("VoxNexus-ASR-en-24M-v1 ready (on-device).", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                OutlinedButton(
                    onClick = onDelete,
                    shape = Corner,
                    modifier = Modifier.padding(top = 4.dp),
                ) { Text("Remove model") }
            }
            is VoxNexusAsr.ModelState.Downloading -> {
                Text(state.detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            is VoxNexusAsr.ModelState.NotInstalled, is VoxNexusAsr.ModelState.Error -> {
                val msg = if (state is VoxNexusAsr.ModelState.Error) state.message else
                    "Model not installed (~25 MB). Download from Hugging Face (accept license at huggingface.co/voxnexusai/VoxNexus-ASR-en-24M-v1) or import VoxNexus-ASR-en-mnn.zip."
                Text(
                    msg,
                    fontSize = 12.sp,
                    color = if (state is VoxNexusAsr.ModelState.Error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = hfToken,
                    onValueChange = onHfTokenChange,
                    label = { Text("Hugging Face token (optional for zip import)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = onDownload, shape = Corner) { Text("Download") }
                    OutlinedButton(onClick = onImportZip, shape = Corner) { Text("Import .zip") }
                }
            }
        }
    }
}

/** What leaves the phone, said where the engines are picked. */
internal const val VOICE_PRIVACY =
    "Google's engines may send your voice, and the replies read to you, to Google. " +
        "For voice that never leaves this phone: SherpaTTS or NeuVoice out, Whisper or VoxNexus in."

@Composable
private fun VoiceChoice(label: String, help: String, selected: Boolean, onPick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton) { if (!selected) onPick() }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp)
            Text(help, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}


@Composable
fun AlwaysListeningSection(open: Boolean, onToggle: () -> Unit) {
    val ctx = LocalContext.current
    val enabled by AlwaysListening.enabled.collectAsStateWithLifecycle()
    val wakeWords by AlwaysListening.wakeWords.collectAsStateWithLifecycle()
    val wakeResponse by AlwaysListening.wakeResponse.collectAsStateWithLifecycle()
    val earbudButton by AlwaysListening.earbudButton.collectAsStateWithLifecycle()
    val followUpEnabled by AlwaysListening.followUpEnabled.collectAsStateWithLifecycle()
    val followUpSeconds by AlwaysListening.followUpSeconds.collectAsStateWithLifecycle()
    val threshold by AlwaysListening.threshold.collectAsStateWithLifecycle()
    val statusText by AlwaysListening.statusText.collectAsStateWithLifecycle()
    val lastError by AlwaysListening.lastError.collectAsStateWithLifecycle()

    var wakeDraft by remember(wakeWords) { mutableStateOf(wakeWords) }
    var wakeResponseDraft by remember(wakeResponse) { mutableStateOf(wakeResponse) }
    var pendingArm by remember { mutableStateOf(false) }

    val askPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        val micOk = results[Manifest.permission.RECORD_AUDIO] == true || AlwaysListening.hasMicPermission(ctx)
        if (pendingArm && micOk) {
            AlwaysListening.setEnabled(ctx, true)
        }
        pendingArm = false
    }

    fun enableWithPermissions() {
        val needed = ArrayList<String>()
        if (!AlwaysListening.hasMicPermission(ctx)) needed.add(Manifest.permission.RECORD_AUDIO)
        if (AlwaysListening.needsNotificationPermission(ctx)) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        if (Voice.needsBtPermission(ctx)) {
            Voice.markBtAsked(ctx)
            needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (needed.isNotEmpty()) {
            pendingArm = true
            askPerms.launch(needed.toTypedArray())
        } else {
            AlwaysListening.setEnabled(ctx, true)
        }
    }

    BmoeCard(padding = 12.dp) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onToggle)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Always Listening", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                Text(
                    if (enabled) "ON" else "OFF",
                    fontSize = 13.sp,
                    color = if (enabled) okColor() else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
                Text(if (open) "v" else ">", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Hint(if (enabled) statusText else "Hands-free wake word with Sherpa-ONNX, Bluetooth headset mic, and notification controls.")
        }
        if (!open) return@BmoeCard

        SwitchRow(
            "Always Listening",
            "Listen continuously for your wake word in the background and show notification bar controls (ON/OFF and Exit).",
            enabled,
        ) { on ->
            if (on) enableWithPermissions() else AlwaysListening.setEnabled(ctx, false)
        }

        if (!lastError.isNullOrBlank()) {
            Text(lastError!!, fontSize = 12.sp, color = tokens.err)
        }

        OutlinedTextField(
            value = wakeDraft,
            onValueChange = { wakeDraft = it },
            label = { Text("Wake words") },
            placeholder = { Text(WakeWordTokenizer.DEFAULT_WAKE_WORDS) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                "Comma-separated phrases (e.g. hey atlas, atlas).",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (wakeDraft.trim() != wakeWords.trim()) {
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = { AlwaysListening.setWakeWords(ctx, wakeDraft) },
                    shape = Corner,
                ) { Text("Apply") }
            }
        }

        OutlinedTextField(
            value = wakeResponseDraft,
            onValueChange = { wakeResponseDraft = it },
            label = { Text("Wake response") },
            placeholder = { Text(AlwaysListening.DEFAULT_WAKE_RESPONSE) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                "Spoken after the wake word before the ready ding. Leave blank for ding only.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (wakeResponseDraft.trim() != wakeResponse.trim()) {
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = { AlwaysListening.setWakeResponse(ctx, wakeResponseDraft) },
                    shape = Corner,
                ) { Text("Apply") }
            }
        }

        SwitchRow(
            "Earbud button trigger",
            "Tap your Bluetooth headset/earbud button to wake immediately, even when voice wake is paused.",
            earbudButton,
        ) { AlwaysListening.setEarbudButton(ctx, it) }

        SwitchRow(
            "Follow-up window (${followUpSeconds}s)",
            "Stay open for ${followUpSeconds} seconds after each answer so you can reply without repeating the wake word.",
            followUpEnabled,
        ) { AlwaysListening.setFollowUpEnabled(ctx, it) }

        Text("Wake sensitivity", fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val presets = listOf(
                "Low" to AlwaysListening.THRESHOLD_LOW,
                "Balanced" to AlwaysListening.THRESHOLD_BALANCED,
                "High" to AlwaysListening.THRESHOLD_HIGH,
            )
            presets.forEach { (label, value) ->
                val selected = kotlin.math.abs(threshold - value) < 0.03f
                FilterChip(
                    selected = selected,
                    onClick = { AlwaysListening.setThreshold(ctx, value) },
                    label = { Text(label) },
                )
            }
        }
        Hint("Uses on-device Sherpa-ONNX for wake word detection, then hands off to your Input/Output Audio STT and TTS settings.")
    }
}

/** A seconds setting with minus and plus buttons, showing its current value (e.g. "5s", "0s (off)"). */
@Composable
private fun SecondsStepper(label: String, description: String, value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("$label (${com.atlas.bigmoe.voice.sttSecondsLabel(value)})", fontSize = 15.sp)
            Text(description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton(onClick = { onChange(value - 1) }, enabled = value > min, shape = Corner) { Text("−") }
        Spacer(Modifier.width(4.dp))
        OutlinedButton(onClick = { onChange(value + 1) }, enabled = value < max, shape = Corner) { Text("+") }
    }
}

