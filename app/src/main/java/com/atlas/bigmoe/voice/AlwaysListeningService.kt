package com.atlas.bigmoe.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.atlas.bigmoe.MainActivity
import com.atlas.bigmoe.R
import com.atlas.bigmoe.chat.Chat
import com.atlas.bigmoe.chat.ChatItem
import com.atlas.bigmoe.engine.Server
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Always-present Foreground Service for BigMoe Voice (matching Vocal MOE's ongoing notification):
 * - Runs in `specialUse` foreground mode whenever the app is open (zero mic permission needed when OFF)
 * - Promotes to `microphone` foreground mode only when Always Listening is ON (and RECORD_AUDIO is granted)
 * - Sherpa-ONNX KWS wake-word detection (customizable phrases in Settings)
 * - Bluetooth headset mic routing (API 31+ setCommunicationDevice / API 26-30 SCO) with phone mic fallback
 * - Earbud / headset button wake via MediaSession
 * - Notification bar with Always Listening ON/OFF and Exit buttons
 * - Wake -> Chime -> Settings STT -> Chat/LLM -> Settings TTS -> 8-second follow-up window
 */
class AlwaysListeningService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val turns = AlwaysListeningTurns()

    private lateinit var kws: KwsEngine
    private lateinit var audioManager: AudioManager
    private lateinit var notificationManager: NotificationManager

    private var mediaSession: MediaSession? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var stepJob: Job? = null
    private var followUpTimeoutJob: Job? = null
    private var watchJob: Job? = null
    private var callWatchJob: Job? = null

    private var foregroundHasMic = false
    private var btHeld = false
    private var btSavedMode = AudioManager.MODE_NORMAL
    private var voiceWasOnBeforeTurn: Boolean? = null
    private var sentAt = 0L
    private var errorAtSend: String? = null
    private var lastKwsRestartMs = 0L

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (addedDevices.any { isBluetoothHeadset(it) }) onBluetoothTopologyChanged()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (removedDevices.any { isBluetoothHeadset(it) }) onBluetoothTopologyChanged()
        }
    }

    override fun onCreate() {
        super.onCreate()
        AlwaysListening.init(this)
        Chat.init(this)
        Voice.init(this)
        if (!Server.state.value.signedIn) {
            Server.autoSignIn(this)
        }
        kws = KwsEngine(applicationContext)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        createNotificationChannel()
        runCatching { audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler) }
        setupMediaSession()
        startCallWatcher()
        AlwaysListening.updateRuntime(
            running = true,
            phase = AlwaysListeningTurns.Phase.PAUSED,
            status = "Always Listening: OFF",
            error = null,
        )
        // Always start in non-mic specialUse mode first so onCreate never throws SecurityException
        // when RECORD_AUDIO has not been granted yet.
        promoteForeground(requireMic = false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promoteForeground(requireMic = foregroundHasMic && AlwaysListening.hasMicPermission(this))
        when (intent?.action) {
            ACTION_ENSURE_RUNNING -> {
                if (AlwaysListening.enabled.value && AlwaysListening.hasMicPermission(this)) {
                    if (!turns.armed) armListening() else updateNotification()
                } else if (!turns.armed) {
                    pauseListening(clearError = false)
                } else {
                    updateNotification()
                }
            }
            ACTION_START_ARMED -> armListening()
            ACTION_PAUSE -> pauseListening(clearError = true)
            ACTION_TOGGLE -> {
                if (turns.armed) {
                    pauseListening(clearError = true)
                } else if (!AlwaysListening.hasMicPermission(this)) {
                    AlwaysListening.updateRuntime(
                        running = true,
                        phase = AlwaysListeningTurns.Phase.PAUSED,
                        status = "Always Listening: OFF",
                        error = "Microphone permission is required for Always Listening.",
                    )
                    updateNotification()
                    openAppForMicPermission()
                } else {
                    armListening()
                }
            }
            ACTION_RELOAD_CONFIG -> {
                setupMediaSession()
                if (turns.phase == AlwaysListeningTurns.Phase.STANDBY) {
                    startKwsStandby()
                }
                updateNotification()
            }
            ACTION_TRIGGER_WAKE -> onWakeTriggered(fromEarbud = true)
            ACTION_EXIT -> exitService()
            else -> {
                if (AlwaysListening.enabled.value && AlwaysListening.hasMicPermission(this)) {
                    armListening()
                } else {
                    pauseListening(clearError = false)
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Matching Vocal MOE: when idle (Always Listening OFF), swiping the app from Recents
        // closes the ongoing notification cleanly. When armed, stay alive in the background.
        if (!turns.armed) {
            exitService()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        cleanupAll()
        super.onDestroy()
    }

    private fun openAppForMicPermission() {
        runCatching {
            val i = Intent(this, MainActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )
                .putExtra(MainActivity.EXTRA_REQUEST_ALWAYS_LISTENING, true)
            startActivity(i)
        }.onFailure { t ->
            Log.w(TAG, "Could not open MainActivity for mic permission", t)
        }
    }

    private fun armListening() {
        if (!AlwaysListening.hasMicPermission(this)) {
            AlwaysListening.setEnabledFromService(this, false)
            AlwaysListening.updateRuntime(
                running = true,
                phase = AlwaysListeningTurns.Phase.PAUSED,
                status = "Always Listening: OFF",
                error = "Microphone permission is required for Always Listening.",
            )
            promoteForeground(requireMic = false)
            return
        }
        if (!promoteForeground(requireMic = true)) {
            AlwaysListening.setEnabledFromService(this, false)
            AlwaysListening.updateRuntime(
                running = true,
                phase = AlwaysListeningTurns.Phase.PAUSED,
                status = "Always Listening: OFF",
                error = "Open Vocal MOE Remote to enable Always Listening.",
            )
            promoteForeground(requireMic = false)
            return
        }
        AlwaysListening.setEnabledFromService(this, true)
        act(turns.arm())
    }

    private fun pauseListening(clearError: Boolean = true) {
        AlwaysListening.setEnabledFromService(this, false)
        act(turns.pause())
        if (clearError) {
            AlwaysListening.updateRuntime(error = null)
        }
        promoteForeground(requireMic = false)
    }

    private fun exitService() {
        AlwaysListening.setEnabledFromService(this, false)
        act(turns.stop())
        cleanupAll()
        AlwaysListening.emitExit()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun onWakeTriggered(fromEarbud: Boolean) {
        if (Call.active.value) return
        if (!AlwaysListening.hasMicPermission(this)) {
            AlwaysListening.updateRuntime(error = "Microphone permission is required.")
            return
        }
        if (!foregroundHasMic && !promoteForeground(requireMic = true)) {
            AlwaysListening.updateRuntime(error = "Open Vocal MOE Remote to use the microphone.")
            return
        }
        act(turns.wakeTriggered(fromEarbud = fromEarbud))
    }

    private fun act(step: AlwaysListeningTurns.Step) {
        when (step) {
            AlwaysListeningTurns.Step.None -> {}
            AlwaysListeningTurns.Step.StartKws -> {
                releaseTurnResources(restoreVoice = true)
                startKwsStandby()
            }
            AlwaysListeningTurns.Step.StopKwsAndReleaseBt -> {
                kws.stopListening()
                Voice.stopListening()
                releaseTurnResources(restoreVoice = true)
                releaseBluetoothMic()
                AlwaysListening.updateRuntime(
                    running = true,
                    phase = turns.phase,
                    status = if (turns.phase == AlwaysListeningTurns.Phase.STOPPED) "Off" else "Always Listening: OFF",
                )
                if (turns.phase != AlwaysListeningTurns.Phase.STOPPED) {
                    promoteForeground(requireMic = false)
                }
            }
            is AlwaysListeningTurns.Step.PlayChimeAndListen -> {
                beginVoiceTurn(isFollowUp = step.isFollowUp, playChime = true)
            }
            is AlwaysListeningTurns.Step.RetryListen -> {
                beginVoiceTurn(isFollowUp = step.isFollowUp, playChime = false)
            }
            is AlwaysListeningTurns.Step.Send -> {
                followUpTimeoutJob?.cancel()
                followUpTimeoutJob = null
                sendToChat(step.text)
            }
            AlwaysListeningTurns.Step.ReturnToStandby -> {
                releaseTurnResources(restoreVoice = true)
                startKwsStandby()
            }
            AlwaysListeningTurns.Step.Pause -> {
                kws.stopListening()
                releaseTurnResources(restoreVoice = true)
                releaseBluetoothMic()
                AlwaysListening.updateRuntime(
                    running = true,
                    phase = AlwaysListeningTurns.Phase.PAUSED,
                    status = "Always Listening: OFF",
                )
                promoteForeground(requireMic = false)
            }
        }
    }

    private fun startKwsStandby() {
        if (Call.active.value) {
            kws.stopListening()
            releaseBluetoothMic()
            AlwaysListening.updateRuntime(running = true, phase = turns.phase, status = "Paused during call")
            updateNotification()
            return
        }
        val useBt = routeBluetoothMicIfAvailable()
        val primary = WakeWordTokenizer.primaryPhrase(AlwaysListening.wakeWords.value)
        AlwaysListening.updateRuntime(
            running = true,
            phase = AlwaysListeningTurns.Phase.STANDBY,
            status = "Listening for \"$primary\"",
            error = null,
        )
        updateNotification()

        kws.start(
            wakeWordsRaw = AlwaysListening.wakeWords.value,
            threshold = AlwaysListening.threshold.value,
            useCommunicationSource = useBt,
            onDetected = { keyword ->
                Log.i(TAG, "Wake word detected: $keyword")
                onWakeTriggered(fromEarbud = false)
            },
            onError = { msg ->
                Log.w(TAG, "KWS error: $msg")
                AlwaysListening.updateRuntime(
                    running = true,
                    phase = AlwaysListeningTurns.Phase.PAUSED,
                    status = "Always Listening: OFF",
                    error = msg,
                )
                turns.pause()
                AlwaysListening.setEnabledFromService(this, false)
                releaseBluetoothMic()
                promoteForeground(requireMic = false)
            },
        )
    }

    private fun beginVoiceTurn(isFollowUp: Boolean, playChime: Boolean) {
        kws.stopListening()
        followUpTimeoutJob?.cancel()
        followUpTimeoutJob = null
        stepJob?.cancel()

        acquireTurnWakeLock()

        if (voiceWasOnBeforeTurn == null) {
            voiceWasOnBeforeTurn = Voice.enabled.value
            if (!Voice.enabled.value) Voice.setEnabled(this, true)
        }

        val followSec = AlwaysListening.followUpSeconds.value
        val status = if (isFollowUp) "Follow-up window (${followSec}s)…" else "Listening…"
        AlwaysListening.updateRuntime(running = true, phase = turns.phase, status = status, error = null)
        updateNotification()

        stepJob = scope.launch {
            if (playChime) {
                Voice.speaking.first { !it }
            }
            fun stillInTurn() =
                turns.phase == AlwaysListeningTurns.Phase.LISTENING || turns.phase == AlwaysListeningTurns.Phase.FOLLOW_UP

            if (playChime) {
                // Bluetooth headset: nothing plays while the headset mic link (call mode) is held, so the
                // spoken cue and the ding play over normal media audio with the link released.
                if (!isFollowUp) {
                    val wasHeld = btHeld
                    releaseBluetoothMic()
                    if (wasHeld) delay(BT_WAKE_RELEASE_SETTLE_MS)
                    if (!stillInTurn()) return@launch
                    val cue = AlwaysListening.wakeResponse.value.trim()
                    if (cue.isNotEmpty()) {
                        Voice.speakCue(this@AlwaysListeningService, cue)
                        if (!stillInTurn()) return@launch
                    }
                }
                // Follow-up: the reply just finished over media audio, so the headset is already in media mode.
                playChimeTone(isFollowUp)
                if (!stillInTurn()) return@launch
            } else {
                delay(RETRY_DELAY_MS)
            }

            // The ding is the cue to start talking: take the headset mic and listen right away.
            routeBluetoothMicIfAvailable()

            if (isFollowUp) {
                followUpTimeoutJob?.cancel()
                followUpTimeoutJob = scope.launch {
                    delay(followSec * 1000L)
                    if (turns.phase == AlwaysListeningTurns.Phase.FOLLOW_UP) {
                        Voice.stopListening()
                        act(turns.followUpTimeout())
                    }
                }
            }

            Voice.startListening(
                ctx = this@AlwaysListeningService,
                onText = { heard ->
                    followUpTimeoutJob?.cancel()
                    followUpTimeoutJob = null
                    act(turns.heard(heard))
                },
                onProblem = { reason ->
                    followUpTimeoutJob?.cancel()
                    followUpTimeoutJob = null
                    AlwaysListening.updateRuntime(error = reason)
                    act(turns.problem())
                },
                onNothing = {
                    followUpTimeoutJob?.cancel()
                    followUpTimeoutJob = null
                    act(turns.nothing())
                },
                onTransient = {
                    act(turns.transient())
                },
                onDismissed = {
                    followUpTimeoutJob?.cancel()
                    followUpTimeoutJob = null
                    act(turns.nothing())
                },
                allowBackgroundFallback = true,
            )
        }
    }

    private fun sendToChat(text: String) {
        // Bluetooth headset: let go of the headset mic link (call mode) so the ack tone and the spoken
        // reply play over the headset's normal media audio; standby or the follow-up takes it again.
        val btWasHeld = btHeld
        releaseBluetoothMic()
        AlwaysListening.updateRuntime(running = true, phase = AlwaysListeningTurns.Phase.WAITING, status = "Thinking / Speaking…")
        updateNotification()

        sentAt = Voice.turnEnd.value.seq
        errorAtSend = Chat.state.value.error
        watchReplyEnd()

        stepJob?.cancel()
        stepJob = scope.launch {
            if (btWasHeld) delay(BT_RELEASE_SETTLE_MS)
            playAckTone()
        }

        Chat.send(text) { ok ->
            if (!ok) {
                AlwaysListening.updateRuntime(error = Chat.state.value.error ?: "Could not send message to server.")
                act(turns.problem())
            }
        }
    }

    private fun watchReplyEnd() {
        watchJob?.cancel()
        watchJob = scope.launch {
            launch {
                Voice.turnEnd.collect { end ->
                    if (turns.phase != AlwaysListeningTurns.Phase.WAITING || end.seq <= sentAt) return@collect
                    val problem = end.problem ?: replyError()
                    watchJob?.cancel()
                    watchJob = null
                    if (problem != null) {
                        AlwaysListening.updateRuntime(error = problem)
                        act(turns.problem())
                    } else {
                        act(turns.replied(followUpEnabled = AlwaysListening.followUpEnabled.value))
                    }
                }
            }
            launch {
                Chat.state.collect { s ->
                    if (turns.phase == AlwaysListeningTurns.Phase.WAITING && s.error != null && s.error != errorAtSend) {
                        watchJob?.cancel()
                        watchJob = null
                        AlwaysListening.updateRuntime(error = s.error)
                        act(turns.problem())
                    }
                }
            }
        }
    }

    private fun replyError(): String? {
        val items = Chat.state.value.items
        val lastUser = items.indexOfLast { it.kind == ChatItem.KIND_USER }
        return items.drop(lastUser + 1).lastOrNull { it.kind == ChatItem.KIND_NOTICE && it.level == "error" }
            ?.text?.takeIf { it.isNotBlank() }
    }

    private fun startCallWatcher() {
        callWatchJob?.cancel()
        callWatchJob = scope.launch {
            Call.active.collect { inCall ->
                if (inCall) {
                    // Bluetooth headset: let go of the headset mic link so Call mode can use the headset.
                    releaseBluetoothMic()
                }
                if (inCall && turns.phase == AlwaysListeningTurns.Phase.STANDBY) {
                    kws.stopListening()
                    AlwaysListening.updateRuntime(status = "Paused during call")
                    updateNotification()
                } else if (!inCall && turns.armed && turns.phase == AlwaysListeningTurns.Phase.STANDBY) {
                    startKwsStandby()
                }
            }
        }
    }

    private fun releaseTurnResources(restoreVoice: Boolean) {
        stepJob?.cancel()
        stepJob = null
        followUpTimeoutJob?.cancel()
        followUpTimeoutJob = null
        watchJob?.cancel()
        watchJob = null
        if (restoreVoice) {
            val prev = voiceWasOnBeforeTurn
            voiceWasOnBeforeTurn = null
            if (prev == false) {
                Voice.setEnabled(this, false)
            }
        }
        releaseTurnWakeLock()
    }

    // ---- Bluetooth headset mic routing ----

    private fun btPermitted(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun isBluetoothHeadset(device: AudioDeviceInfo): Boolean {
        val type = device.type
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET) return true
        return false
    }

    private fun findBluetoothCommDevice(): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return runCatching {
            audioManager.availableCommunicationDevices.firstOrNull { isBluetoothHeadset(it) }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun routeBluetoothMicIfAvailable(): Boolean {
        if (!Voice.btMic.value || !btPermitted()) {
            releaseBluetoothMic()
            return false
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val device = findBluetoothCommDevice()
                if (device == null) {
                    releaseBluetoothMic()
                    return@runCatching false
                }
                if (!btHeld) btSavedMode = audioManager.mode
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                val ok = audioManager.setCommunicationDevice(device)
                if (ok) {
                    btHeld = true
                    AlwaysListening.setHoldsBluetooth(true)
                    true
                } else {
                    releaseBluetoothMic()
                    false
                }
            } else {
                val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
                val connected = audioManager.isBluetoothScoAvailableOffCall && adapter != null &&
                    adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED
                if (!connected) {
                    releaseBluetoothMic()
                    return@runCatching false
                }
                if (!btHeld) btSavedMode = audioManager.mode
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                audioManager.startBluetoothSco()
                audioManager.isBluetoothScoOn = true
                btHeld = true
                AlwaysListening.setHoldsBluetooth(true)
                true
            }
        }.getOrElse {
            releaseBluetoothMic()
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun releaseBluetoothMic() {
        val wasHeld = btHeld
        btHeld = false
        AlwaysListening.setHoldsBluetooth(false)
        if (!wasHeld) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                audioManager.isBluetoothScoOn = false
                audioManager.stopBluetoothSco()
            }
        }
        runCatching { audioManager.mode = btSavedMode }
    }

    private fun onBluetoothTopologyChanged() {
        if (turns.phase != AlwaysListeningTurns.Phase.STANDBY) return
        val now = System.currentTimeMillis()
        if (now - lastKwsRestartMs < 800L) return
        lastKwsRestartMs = now
        startKwsStandby()
    }

    // ---- Earbud / Headset Button MediaSession ----

    private fun setupMediaSession() {
        if (!AlwaysListening.earbudButton.value) {
            releaseMediaSession()
            return
        }
        if (mediaSession != null) return
        runCatching {
            val session = MediaSession(this, "BigMoeAlwaysListening")
            session.setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val keyEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                    }
                    if (keyEvent != null && keyEvent.action == KeyEvent.ACTION_DOWN && keyEvent.repeatCount == 0) {
                        when (keyEvent.keyCode) {
                            KeyEvent.KEYCODE_HEADSETHOOK,
                            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                            KeyEvent.KEYCODE_MEDIA_PLAY,
                            KeyEvent.KEYCODE_VOICE_ASSIST,
                            -> {
                                mainHandler.post { onWakeTriggered(fromEarbud = true) }
                                return true
                            }
                        }
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }

                override fun onPlay() {
                    mainHandler.post { onWakeTriggered(fromEarbud = true) }
                }
            }, mainHandler)

            val state = PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or
                        PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE,
                )
                .setState(PlaybackState.STATE_PAUSED, 0L, 1f)
                .build()
            session.setPlaybackState(state)
            session.isActive = true
            mediaSession = session
        }.onFailure { t ->
            Log.w(TAG, "MediaSession setup failed", t)
        }
    }

    private fun releaseMediaSession() {
        mediaSession?.let {
            runCatching { it.isActive = false }
            runCatching { it.release() }
        }
        mediaSession = null
    }

    // ---- Wake lock & chimes ----

    private fun acquireTurnWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BigMoe:AlwaysListeningTurn")
        wl.setReferenceCounted(false)
        runCatching { wl.acquire(WAKE_LOCK_TIMEOUT_MS) }
        wakeLock = wl
    }

    private fun releaseTurnWakeLock() {
        wakeLock?.let { wl ->
            runCatching { if (wl.isHeld) wl.release() }
        }
        wakeLock = null
    }

    /**
     * "Ready to talk" ding: a short rising two-note tink (880 -> 1175 Hz) after the wake word (and the
     * spoken wake response), or a single crisp 1046 Hz ding when the follow-up window opens. Always
     * played as media audio (USAGE_MEDIA): some Bluetooth headsets play nothing while the headset mic
     * link (call mode) is held, so the link is released before this plays.
     */
    private suspend fun playChimeTone(isFollowUp: Boolean) {
        val notes = if (isFollowUp) listOf(1046.5 to 140) else listOf(880.0 to 70, 1174.7 to 90)
        val pcm = synthesizeChime(notes)
        val usage = AudioAttributes.USAGE_MEDIA
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(CHIME_SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
        }.getOrNull()
        if (track == null || track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track?.release() }
            playChimeFallback(isFollowUp)
            return
        }
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            delay(pcm.size * 1000L / CHIME_SAMPLE_RATE + 60L)
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    /** Sine-wave notes at 16 kHz mono PCM16, each with a smooth 8 ms fade-in and fade-out. */
    private fun synthesizeChime(notes: List<Pair<Double, Int>>): ShortArray {
        val fade = CHIME_SAMPLE_RATE * 8 / 1000
        val out = ArrayList<Short>()
        for ((freq, ms) in notes) {
            val n = CHIME_SAMPLE_RATE * ms / 1000
            for (i in 0 until n) {
                val env = minOf(1.0, i.toDouble() / fade, (n - 1 - i).toDouble() / fade).coerceAtLeast(0.0)
                val v = Math.sin(2.0 * Math.PI * freq * i / CHIME_SAMPLE_RATE) * env * CHIME_AMPLITUDE
                out.add((v * Short.MAX_VALUE).toInt().toShort())
            }
        }
        return out.toShortArray()
    }

    private suspend fun playChimeFallback(isFollowUp: Boolean) {
        val stream = AudioManager.STREAM_MUSIC
        val toneType = if (isFollowUp) ToneGenerator.TONE_PROP_BEEP2 else ToneGenerator.TONE_PROP_BEEP
        val ms = if (isFollowUp) 120 else 160
        val tg = runCatching { ToneGenerator(stream, TONE_VOLUME) }.getOrNull() ?: return
        try {
            runCatching { tg.startTone(toneType, ms) }
            delay(ms + TONE_TAIL_MS)
        } finally {
            runCatching { tg.release() }
        }
    }

    private suspend fun playAckTone() {
        val stream = if (btHeld) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
        val tg = runCatching { ToneGenerator(stream, TONE_VOLUME) }.getOrNull() ?: return
        try {
            runCatching { tg.startTone(ToneGenerator.TONE_PROP_ACK, 150) }
            delay(150 + TONE_TAIL_MS)
        } finally {
            runCatching { tg.release() }
        }
    }

    // ---- Notification bar ----

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Vocal MOE Remote",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Ongoing Vocal MOE Remote controls for Always Listening and Exit."
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val toggleIntent = Intent(this, AlwaysListeningService::class.java).setAction(ACTION_TOGGLE)
        val togglePi = PendingIntent.getService(
            this,
            1,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val exitIntent = Intent(this, AlwaysListeningService::class.java).setAction(ACTION_EXIT)
        val exitPi = PendingIntent.getService(
            this,
            2,
            exitIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val toggleLabel = if (turns.armed) "Always Listening: OFF" else "Always Listening: ON"
        val toggleIcon = if (turns.armed) R.drawable.ic_stop else R.drawable.ic_mic

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Vocal MOE Remote")
            .setContentText(AlwaysListening.statusText.value)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openPi)
            .addAction(toggleIcon, toggleLabel, togglePi)
            .addAction(R.drawable.ic_call_end, "Exit", exitPi)
            .build()
    }

    private fun promoteForeground(requireMic: Boolean): Boolean {
        val type = if (requireMic) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }
        }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
            foregroundHasMic = requireMic
            true
        } catch (t: Throwable) {
            Log.e(TAG, "startForeground(requireMic=$requireMic, type=$type) failed", t)
            if (requireMic) {
                val fallbackType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    0
                }
                runCatching {
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), fallbackType)
                    foregroundHasMic = false
                }
            }
            false
        }
    }

    private fun updateNotification() {
        runCatching { notificationManager.notify(NOTIFICATION_ID, buildNotification()) }
    }

    private fun cleanupAll() {
        callWatchJob?.cancel()
        callWatchJob = null
        releaseTurnResources(restoreVoice = true)
        runCatching { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) }
        kws.release()
        releaseMediaSession()
        releaseBluetoothMic()
        foregroundHasMic = false
        AlwaysListening.updateRuntime(
            running = false,
            phase = AlwaysListeningTurns.Phase.STOPPED,
            status = "Always Listening: OFF",
        )
        scope.cancel()
    }

    companion object {
        private const val TAG = "AlwaysListeningService"
        private const val CHANNEL_ID = "bigmoe_always_listening"
        private const val NOTIFICATION_ID = 4401

        const val ACTION_ENSURE_RUNNING = "com.atlas.bigmoe.action.ALWAYS_LISTENING_ENSURE"
        const val ACTION_START_ARMED = "com.atlas.bigmoe.action.ALWAYS_LISTENING_START"
        const val ACTION_PAUSE = "com.atlas.bigmoe.action.ALWAYS_LISTENING_PAUSE"
        const val ACTION_TOGGLE = "com.atlas.bigmoe.action.ALWAYS_LISTENING_TOGGLE"
        const val ACTION_RELOAD_CONFIG = "com.atlas.bigmoe.action.ALWAYS_LISTENING_RELOAD"
        const val ACTION_TRIGGER_WAKE = "com.atlas.bigmoe.action.ALWAYS_LISTENING_WAKE"
        const val ACTION_EXIT = "com.atlas.bigmoe.action.ALWAYS_LISTENING_EXIT"

        private const val TONE_VOLUME = 65
        private const val TONE_TAIL_MS = 120L
        private const val RETRY_DELAY_MS = 500L
        private const val BT_SWITCH_SETTLE_MS = 450L
        private const val BT_RELEASE_SETTLE_MS = 250L
        private const val BT_WAKE_RELEASE_SETTLE_MS = 350L
        private const val HAL_SETTLE_MS = 150L
        private const val CHIME_SAMPLE_RATE = 16000
        private const val CHIME_AMPLITUDE = 0.6
        private const val WAKE_LOCK_TIMEOUT_MS = 120_000L
    }
}
