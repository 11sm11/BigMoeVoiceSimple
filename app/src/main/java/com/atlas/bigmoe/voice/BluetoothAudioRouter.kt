package com.atlas.bigmoe.voice

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pure-Kotlin Bluetooth headset routing policy, unit-testable on the JVM without Android.
 */
object BluetoothRoutePolicy {
    enum class Owner {
        ALWAYS_LISTENING,
        VOICE,
    }

    // Standard Android AudioDeviceInfo type constants kept here so JVM tests do not rely on stubs.
    const val TYPE_BLUETOOTH_SCO = 7
    const val TYPE_BLUETOOTH_A2DP = 8
    const val TYPE_BLE_HEADSET = 26
    const val API_S = 31

    /** True only for Bluetooth devices that expose a microphone (HFP/SCO or API 31+ LE Audio headset). */
    fun isBluetoothHeadsetType(type: Int, sdkInt: Int): Boolean {
        if (type == TYPE_BLUETOOTH_SCO) return true
        if (sdkInt >= API_S && type == TYPE_BLE_HEADSET) return true
        return false
    }

    /** Picks the first eligible Bluetooth headset device matching Android's reported order. */
    fun <T> pickHeadsetDevice(devices: List<T>, sdkInt: Int, typeOf: (T) -> Int): T? =
        devices.firstOrNull { isBluetoothHeadsetType(typeOf(it), sdkInt) }

    /**
     * VOICE (Call mode and tap-to-talk) may take over from ALWAYS_LISTENING.
     * ALWAYS_LISTENING never preempts VOICE.
     */
    fun canPreempt(currentOwner: Owner?, requester: Owner): Boolean = when {
        currentOwner == null -> true
        currentOwner == requester -> true
        currentOwner == Owner.ALWAYS_LISTENING && requester == Owner.VOICE -> true
        else -> false
    }

    /** Only the active owner may release the Bluetooth route. */
    fun canRelease(currentOwner: Owner?, requester: Owner): Boolean =
        currentOwner != null && currentOwner == requester

    /**
     * Whether attempting Bluetooth headset routing is allowed right now.
     * Blocks on real cellular calls (MODE_IN_CALL) and external VoIP calls
     * (MODE_IN_COMMUNICATION when we do not own the route).
     */
    fun shouldAttemptBluetooth(
        btMicEnabled: Boolean,
        btPermitted: Boolean,
        audioMode: Int,
        hasOwner: Boolean,
    ): Boolean {
        if (!btMicEnabled || !btPermitted) return false
        if (audioMode == AudioManager.MODE_IN_CALL) return false
        if (audioMode == AudioManager.MODE_IN_COMMUNICATION && !hasOwner) return false
        return true
    }

    /**
     * Computes the audio mode to restore upon release.
     * Never records MODE_IN_COMMUNICATION or MODE_IN_CALL as the restore target so audio
     * cannot get stranded in call mode.
     */
    fun computeSavedMode(currentMode: Int, existingSavedMode: Int, alreadyHeld: Boolean): Int {
        if (alreadyHeld) return existingSavedMode
        return if (currentMode == AudioManager.MODE_IN_COMMUNICATION || currentMode == AudioManager.MODE_IN_CALL) {
            AudioManager.MODE_NORMAL
        } else {
            currentMode
        }
    }
}

/**
 * Shared coordinator for Bluetooth headset microphone routing across Call mode, tap-to-talk,
 * Whisper, and Always Listening (both KWS AudioRecord and follow-up SpeechRecognizer).
 *
 * Uses a single owner so Always Listening cannot tear down Call mode's Bluetooth route,
 * supports both classic SCO and API 31+ LE Audio headsets, and waits briefly for the
 * communication device / SCO link to activate before returning to capture code.
 */
object BluetoothAudioRouter {
    private const val TAG = "BluetoothAudioRouter"
    private const val API31_ROUTE_TIMEOUT_MS = 2000L
    private const val SCO_TIMEOUT_MS = 3000L
    private const val BT_READY_SETTLE_MS = 100L

    private var owner: BluetoothRoutePolicy.Owner? = null
    private var savedMode: Int = AudioManager.MODE_NORMAL
    private var audioManager: AudioManager? = null
    private var activeToken: Int = 0
    @Volatile internal var lastReleaseMs: Long = 0L

    internal fun btPermitted(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    internal fun isBluetoothHeadset(device: AudioDeviceInfo): Boolean =
        BluetoothRoutePolicy.isBluetoothHeadsetType(device.type, Build.VERSION.SDK_INT)

    /** Returns the connected Bluetooth headset communication device (API 31+), or null. */
    internal fun findCommunicationDevice(am: AudioManager): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return runCatching {
            BluetoothRoutePolicy.pickHeadsetDevice(am.availableCommunicationDevices, Build.VERSION.SDK_INT) { it.type }
        }.getOrNull()
    }

    /**
     * Returns the connected Bluetooth headset INPUT device for AudioRecord.setPreferredDevice(),
     * or null when no Bluetooth headset with a mic is connected (phone mic fallback).
     */
    internal fun findPreferredInputDevice(ctx: Context): AudioDeviceInfo? {
        if (!Voice.btMic.value || !btPermitted(ctx)) return null
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        return runCatching {
            val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()
            BluetoothRoutePolicy.pickHeadsetDevice(inputs, Build.VERSION.SDK_INT) { it.type }
        }.getOrNull()
    }

    internal fun isHeld(): Boolean = owner != null

    internal fun isHeldBy(requester: BluetoothRoutePolicy.Owner): Boolean = owner == requester

    /** True if a Bluetooth headset with a mic is connected, permitted, enabled, and eligible for [requester]. */
    internal fun canRoute(ctx: Context, requester: BluetoothRoutePolicy.Owner): Boolean = runCatching {
        if (!BluetoothRoutePolicy.canPreempt(owner, requester)) return@runCatching false
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@runCatching false
        if (!BluetoothRoutePolicy.shouldAttemptBluetooth(
                btMicEnabled = Voice.btMic.value,
                btPermitted = btPermitted(ctx),
                audioMode = am.mode,
                hasOwner = owner != null,
            )
        ) {
            return@runCatching false
        }
        hasConnectedHeadset(ctx, am)
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun hasConnectedHeadset(ctx: Context, am: AudioManager): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            findCommunicationDevice(am) != null
        } else {
            val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            am.isBluetoothScoAvailableOffCall && adapter != null &&
                adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED
        }
    }

    /**
     * Routes audio input to a connected Bluetooth headset with a mic and waits briefly until
     * the link is active (bounded timeout). Returns true when routed to a Bluetooth headset,
     * or false for clean fallback to the phone's built-in microphone. Never throws.
     */
    @Suppress("DEPRECATION")
    internal suspend fun acquire(ctx: Context, requester: BluetoothRoutePolicy.Owner): Boolean {
        if (!BluetoothRoutePolicy.canPreempt(owner, requester)) return false
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val alreadyHeld = owner != null
        val eligible = runCatching {
            BluetoothRoutePolicy.shouldAttemptBluetooth(
                btMicEnabled = Voice.btMic.value,
                btPermitted = btPermitted(ctx),
                audioMode = am.mode,
                hasOwner = alreadyHeld,
            ) && hasConnectedHeadset(ctx, am)
        }.getOrDefault(false)

        if (!eligible) {
            // If this requester previously held Bluetooth (e.g., headset just disconnected), release cleanly.
            if (owner == requester) release(requester)
            return false
        }

        val token = ++activeToken
        savedMode = BluetoothRoutePolicy.computeSavedMode(am.mode, savedMode, alreadyHeld)
        audioManager = am
        owner = requester
        AlwaysListening.setHoldsBluetooth(requester == BluetoothRoutePolicy.Owner.ALWAYS_LISTENING)

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                acquireApi31(ctx, am, token)
            } else {
                acquireLegacySco(ctx, am, token, alreadyHeld)
            }
        } catch (e: CancellationException) {
            if (token == activeToken) forceRelease()
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "Bluetooth headset routing failed; falling back to phone mic", t)
            if (token == activeToken) forceRelease()
            false
        }
    }

    private suspend fun acquireApi31(ctx: Context, am: AudioManager, token: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val device = findCommunicationDevice(am) ?: run {
            if (token == activeToken) forceRelease()
            return false
        }
        if (am.mode != AudioManager.MODE_IN_COMMUNICATION) {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
        }
        if (am.communicationDevice?.id == device.id) {
            return true
        }

        val ready = CompletableDeferred<Boolean>()
        val listener = AudioManager.OnCommunicationDeviceChangedListener { updated ->
            if (updated != null && (updated.id == device.id || isBluetoothHeadset(updated))) {
                ready.complete(true)
            }
        }
        runCatching { am.addOnCommunicationDeviceChangedListener(ctx.mainExecutor, listener) }
        return try {
            val ok = am.setCommunicationDevice(device)
            if (!ok) {
                if (token == activeToken) forceRelease()
                return false
            }
            if (am.communicationDevice?.id == device.id) {
                ready.complete(true)
            }
            val connected = withTimeoutOrNull(API31_ROUTE_TIMEOUT_MS) { ready.await() } == true ||
                am.communicationDevice?.let { it.id == device.id || isBluetoothHeadset(it) } == true
            if (!connected || token != activeToken) {
                if (token == activeToken) forceRelease()
                return false
            }
            kotlinx.coroutines.delay(BT_READY_SETTLE_MS)
            token == activeToken
        } finally {
            runCatching { am.removeOnCommunicationDeviceChangedListener(listener) }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun acquireLegacySco(ctx: Context, am: AudioManager, token: Int, alreadyHeld: Boolean): Boolean {
        if (am.mode != AudioManager.MODE_IN_COMMUNICATION) {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
        }
        if (alreadyHeld && am.isBluetoothScoOn) {
            return true
        }

        val app = ctx.applicationContext
        val linked = CompletableDeferred<Boolean>()
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1) == AudioManager.SCO_AUDIO_STATE_CONNECTED) {
                    linked.complete(true)
                }
            }
        }
        app.registerReceiver(rx, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
        return try {
            am.startBluetoothSco()
            am.isBluetoothScoOn = true
            val connected = withTimeoutOrNull(SCO_TIMEOUT_MS) { linked.await() } == true
            if (!connected || token != activeToken) {
                if (token == activeToken) forceRelease()
                return false
            }
            kotlinx.coroutines.delay(BT_READY_SETTLE_MS)
            token == activeToken
        } finally {
            runCatching { app.unregisterReceiver(rx) }
        }
    }

    /**
     * Releases the Bluetooth headset mic and restores the saved audio mode if [requester] owns it.
     * Returns true when Bluetooth was actually released.
     */
    internal fun release(requester: BluetoothRoutePolicy.Owner): Boolean {
        if (!BluetoothRoutePolicy.canRelease(owner, requester)) return false
        forceRelease()
        return true
    }

    /** Unconditionally releases any held Bluetooth route (e.g., user disabled BT mic setting). */
    internal fun releaseAll(): Boolean {
        if (owner == null) return false
        forceRelease()
        return true
    }

    @Suppress("DEPRECATION")
    private fun forceRelease() {
        activeToken++
        val am = audioManager
        val restoreMode = savedMode
        owner = null
        audioManager = null
        savedMode = AudioManager.MODE_NORMAL
        AlwaysListening.setHoldsBluetooth(false)
        lastReleaseMs = android.os.SystemClock.elapsedRealtime()
        if (am == null) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            } else {
                am.isBluetoothScoOn = false
                am.stopBluetoothSco()
            }
        }
        runCatching { am.mode = restoreMode }
    }
}
