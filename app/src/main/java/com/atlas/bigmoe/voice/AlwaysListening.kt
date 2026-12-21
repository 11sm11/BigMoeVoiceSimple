package com.atlas.bigmoe.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persisted settings and runtime state for Always Listening (Sherpa-ONNX KWS wake word,
 * Bluetooth headset mic routing, earbud button trigger, and follow-up window).
 */
object AlwaysListening {
    private const val TAG = "AlwaysListening"
    private const val PREFS = "darkproof_voice"
    private const val KEY_ENABLED = "always_listening_on"
    private const val KEY_WAKE_WORDS = "always_listening_wake_words"
    private const val KEY_EARBUD_BUTTON = "always_listening_earbud_button"
    private const val KEY_FOLLOW_UP = "always_listening_follow_up"
    private const val KEY_FOLLOW_UP_SEC = "always_listening_follow_up_sec"
    private const val KEY_THRESHOLD = "always_listening_threshold"
    private const val KEY_WAKE_RESPONSE = "always_listening_wake_response"

    const val THRESHOLD_LOW = 0.40f
    const val THRESHOLD_BALANCED = 0.25f
    const val THRESHOLD_HIGH = 0.15f
    const val DEFAULT_FOLLOW_UP_SECONDS = 8
    /** Spoken after the wake word, before the ready ding. Blank means ding only. */
    const val DEFAULT_WAKE_RESPONSE = "I'm listening"

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _wakeWords = MutableStateFlow(WakeWordTokenizer.DEFAULT_WAKE_WORDS)
    val wakeWords: StateFlow<String> = _wakeWords.asStateFlow()

    private val _earbudButton = MutableStateFlow(true)
    val earbudButton: StateFlow<Boolean> = _earbudButton.asStateFlow()

    private val _followUpEnabled = MutableStateFlow(true)
    val followUpEnabled: StateFlow<Boolean> = _followUpEnabled.asStateFlow()

    private val _followUpSeconds = MutableStateFlow(DEFAULT_FOLLOW_UP_SECONDS)
    val followUpSeconds: StateFlow<Int> = _followUpSeconds.asStateFlow()

    private val _threshold = MutableStateFlow(THRESHOLD_BALANCED)
    val threshold: StateFlow<Float> = _threshold.asStateFlow()

    private val _wakeResponse = MutableStateFlow(DEFAULT_WAKE_RESPONSE)
    val wakeResponse: StateFlow<String> = _wakeResponse.asStateFlow()

    private val _serviceRunning = MutableStateFlow(false)
    val serviceRunning: StateFlow<Boolean> = _serviceRunning.asStateFlow()

    private val _phase = MutableStateFlow(AlwaysListeningTurns.Phase.STOPPED)
    val phase: StateFlow<AlwaysListeningTurns.Phase> = _phase.asStateFlow()

    private val _statusText = MutableStateFlow("Always Listening: OFF")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _holdsBluetooth = MutableStateFlow(false)
    val holdsBluetooth: StateFlow<Boolean> = _holdsBluetooth.asStateFlow()

    private val _exitEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val exitEvents: SharedFlow<Unit> = _exitEvents.asSharedFlow()

    fun init(ctx: Context) {
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _enabled.value = p.getBoolean(KEY_ENABLED, false)
        _wakeWords.value = p.getString(KEY_WAKE_WORDS, WakeWordTokenizer.DEFAULT_WAKE_WORDS)
            ?.takeIf { it.isNotBlank() } ?: WakeWordTokenizer.DEFAULT_WAKE_WORDS
        _earbudButton.value = p.getBoolean(KEY_EARBUD_BUTTON, true)
        _followUpEnabled.value = p.getBoolean(KEY_FOLLOW_UP, true)
        _followUpSeconds.value = p.getInt(KEY_FOLLOW_UP_SEC, DEFAULT_FOLLOW_UP_SECONDS).coerceIn(4, 20)
        _threshold.value = p.getFloat(KEY_THRESHOLD, THRESHOLD_BALANCED).coerceIn(0.05f, 0.80f)
        _wakeResponse.value = (p.getString(KEY_WAKE_RESPONSE, DEFAULT_WAKE_RESPONSE) ?: DEFAULT_WAKE_RESPONSE).trim()
    }

    fun hasMicPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun needsNotificationPermission(ctx: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    /**
     * Ensures the ongoing BigMoe Voice notification service is running whenever the app is open
     * (matching Vocal MOE's always-present notification bar), without requiring mic permission
     * while Always Listening is OFF.
     */
    fun ensureNotificationRunning(ctx: Context) {
        startServiceAction(ctx.applicationContext, AlwaysListeningService.ACTION_ENSURE_RUNNING)
    }

    fun setEnabled(ctx: Context, on: Boolean) {
        val app = ctx.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, on).apply()
        _enabled.value = on
        _lastError.value = null
        if (on) {
            startServiceAction(app, AlwaysListeningService.ACTION_START_ARMED)
        } else {
            startServiceAction(app, AlwaysListeningService.ACTION_PAUSE)
        }
    }

    fun setWakeWords(ctx: Context, raw: String) {
        val app = ctx.applicationContext
        val cleaned = raw.trim().ifEmpty { WakeWordTokenizer.DEFAULT_WAKE_WORDS }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_WAKE_WORDS, cleaned).apply()
        _wakeWords.value = cleaned
        if (_serviceRunning.value) {
            startServiceAction(app, AlwaysListeningService.ACTION_RELOAD_CONFIG)
        }
    }

    /** Trimmed; blank is kept and turns the spoken wake cue off (ding only). */
    fun setWakeResponse(ctx: Context, value: String) {
        val cleaned = value.trim()
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_WAKE_RESPONSE, cleaned).apply()
        _wakeResponse.value = cleaned
    }

    fun setEarbudButton(ctx: Context, on: Boolean) {
        val app = ctx.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_EARBUD_BUTTON, on).apply()
        _earbudButton.value = on
        if (_serviceRunning.value) {
            startServiceAction(app, AlwaysListeningService.ACTION_RELOAD_CONFIG)
        }
    }

    fun setFollowUpEnabled(ctx: Context, on: Boolean) {
        val app = ctx.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_FOLLOW_UP, on).apply()
        _followUpEnabled.value = on
    }

    fun setFollowUpSeconds(ctx: Context, seconds: Int) {
        val sec = seconds.coerceIn(4, 20)
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_FOLLOW_UP_SEC, sec).apply()
        _followUpSeconds.value = sec
    }

    fun setThreshold(ctx: Context, threshold: Float) {
        val t = threshold.coerceIn(0.05f, 0.80f)
        val app = ctx.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat(KEY_THRESHOLD, t).apply()
        _threshold.value = t
        if (_serviceRunning.value) {
            startServiceAction(app, AlwaysListeningService.ACTION_RELOAD_CONFIG)
        }
    }

    fun stopAndExit(ctx: Context) {
        val app = ctx.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, false).apply()
        _enabled.value = false
        if (_serviceRunning.value) {
            startServiceAction(app, AlwaysListeningService.ACTION_EXIT)
        } else {
            _exitEvents.tryEmit(Unit)
        }
    }

    internal fun updateRuntime(
        running: Boolean = _serviceRunning.value,
        phase: AlwaysListeningTurns.Phase = _phase.value,
        status: String = _statusText.value,
        error: String? = _lastError.value,
    ) {
        _serviceRunning.value = running
        _phase.value = phase
        _statusText.value = status
        _lastError.value = error
    }

    internal fun setEnabledFromService(ctx: Context, on: Boolean) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, on).apply()
        _enabled.value = on
    }

    internal fun setHoldsBluetooth(holds: Boolean) {
        _holdsBluetooth.value = holds
    }

    internal fun emitExit() {
        _exitEvents.tryEmit(Unit)
    }

    private fun startServiceAction(app: Context, action: String) {
        val intent = Intent(app, AlwaysListeningService::class.java).setAction(action)
        runCatching {
            if (_serviceRunning.value) {
                app.startService(intent)
            } else {
                ContextCompat.startForegroundService(app, intent)
            }
        }.onFailure { t ->
            Log.e(TAG, "Failed to start AlwaysListeningService for action $action", t)
            _lastError.value = "Could not start Always Listening service: ${t.message ?: "permission/background limit"}"
        }
    }
}
