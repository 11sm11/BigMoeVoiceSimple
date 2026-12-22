package com.atlas.bigmoe

import android.media.AudioManager
import com.atlas.bigmoe.voice.BluetoothRoutePolicy
import com.atlas.bigmoe.voice.BluetoothRoutePolicy.Owner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothRoutePolicyTest {
    @Test
    fun matchesOnlyBluetoothHeadsetsWithMicrophone() {
        // Classic HFP/SCO headset matches on all API levels.
        assertTrue(BluetoothRoutePolicy.isBluetoothHeadsetType(BluetoothRoutePolicy.TYPE_BLUETOOTH_SCO, sdkInt = 26))
        assertTrue(BluetoothRoutePolicy.isBluetoothHeadsetType(BluetoothRoutePolicy.TYPE_BLUETOOTH_SCO, sdkInt = 35))

        // LE Audio headset matches on API 31+ only.
        assertFalse(BluetoothRoutePolicy.isBluetoothHeadsetType(BluetoothRoutePolicy.TYPE_BLE_HEADSET, sdkInt = 30))
        assertTrue(BluetoothRoutePolicy.isBluetoothHeadsetType(BluetoothRoutePolicy.TYPE_BLE_HEADSET, sdkInt = 31))
        assertTrue(BluetoothRoutePolicy.isBluetoothHeadsetType(BluetoothRoutePolicy.TYPE_BLE_HEADSET, sdkInt = 35))

        // Output-only A2DP headphones/speakers and built-in mic are rejected.
        assertFalse(BluetoothRoutePolicy.isBluetoothHeadsetType(BluetoothRoutePolicy.TYPE_BLUETOOTH_A2DP, sdkInt = 35))
        assertFalse(BluetoothRoutePolicy.isBluetoothHeadsetType(15, sdkInt = 35)) // TYPE_BUILTIN_MIC
        assertFalse(BluetoothRoutePolicy.isBluetoothHeadsetType(3, sdkInt = 35))  // TYPE_WIRED_HEADSET
    }

    @Test
    fun pickHeadsetDevicePrefersReportedOrderAndFallsBackToNull() {
        val a2dpOnly = listOf(BluetoothRoutePolicy.TYPE_BLUETOOTH_A2DP, 15)
        assertNull(BluetoothRoutePolicy.pickHeadsetDevice(a2dpOnly, sdkInt = 35) { it })

        val bleOnly = listOf(BluetoothRoutePolicy.TYPE_BLUETOOTH_A2DP, BluetoothRoutePolicy.TYPE_BLE_HEADSET)
        assertNull(BluetoothRoutePolicy.pickHeadsetDevice(bleOnly, sdkInt = 30) { it })
        assertEquals(
            BluetoothRoutePolicy.TYPE_BLE_HEADSET,
            BluetoothRoutePolicy.pickHeadsetDevice(bleOnly, sdkInt = 31) { it },
        )

        val both = listOf(BluetoothRoutePolicy.TYPE_BLE_HEADSET, BluetoothRoutePolicy.TYPE_BLUETOOTH_SCO)
        assertEquals(
            BluetoothRoutePolicy.TYPE_BLE_HEADSET,
            BluetoothRoutePolicy.pickHeadsetDevice(both, sdkInt = 34) { it },
        )
        assertEquals(
            BluetoothRoutePolicy.TYPE_BLUETOOTH_SCO,
            BluetoothRoutePolicy.pickHeadsetDevice(both, sdkInt = 30) { it },
        )
    }

    @Test
    fun voiceCanPreemptAlwaysListeningButNotViceVersa() {
        assertTrue(BluetoothRoutePolicy.canPreempt(currentOwner = null, requester = Owner.ALWAYS_LISTENING))
        assertTrue(BluetoothRoutePolicy.canPreempt(currentOwner = null, requester = Owner.VOICE))
        assertTrue(BluetoothRoutePolicy.canPreempt(currentOwner = Owner.ALWAYS_LISTENING, requester = Owner.ALWAYS_LISTENING))
        assertTrue(BluetoothRoutePolicy.canPreempt(currentOwner = Owner.VOICE, requester = Owner.VOICE))
        assertTrue(BluetoothRoutePolicy.canPreempt(currentOwner = Owner.ALWAYS_LISTENING, requester = Owner.VOICE))
        assertFalse(BluetoothRoutePolicy.canPreempt(currentOwner = Owner.VOICE, requester = Owner.ALWAYS_LISTENING))
    }

    @Test
    fun onlyCurrentOwnerCanReleaseBluetoothRoute() {
        assertFalse(BluetoothRoutePolicy.canRelease(currentOwner = null, requester = Owner.VOICE))
        assertFalse(BluetoothRoutePolicy.canRelease(currentOwner = null, requester = Owner.ALWAYS_LISTENING))
        assertFalse(BluetoothRoutePolicy.canRelease(currentOwner = Owner.VOICE, requester = Owner.ALWAYS_LISTENING))
        assertFalse(BluetoothRoutePolicy.canRelease(currentOwner = Owner.ALWAYS_LISTENING, requester = Owner.VOICE))
        assertTrue(BluetoothRoutePolicy.canRelease(currentOwner = Owner.VOICE, requester = Owner.VOICE))
        assertTrue(BluetoothRoutePolicy.canRelease(currentOwner = Owner.ALWAYS_LISTENING, requester = Owner.ALWAYS_LISTENING))
    }

    @Test
    fun shouldAttemptBluetoothRespectsSwitchPermissionAndActiveCalls() {
        assertFalse(
            BluetoothRoutePolicy.shouldAttemptBluetooth(
                btMicEnabled = false,
                btPermitted = true,
                audioMode = AudioManager.MODE_NORMAL,
                hasOwner = false,
            ),
        )
        assertFalse(
            BluetoothRoutePolicy.shouldAttemptBluetooth(
                btMicEnabled = true,
                btPermitted = false,
                audioMode = AudioManager.MODE_NORMAL,
                hasOwner = false,
            ),
        )
        assertFalse(
            BluetoothRoutePolicy.shouldAttemptBluetooth(
                btMicEnabled = true,
                btPermitted = true,
                audioMode = AudioManager.MODE_IN_CALL,
                hasOwner = false,
            ),
        )
        assertFalse(
            BluetoothRoutePolicy.shouldAttemptBluetooth(
                btMicEnabled = true,
                btPermitted = true,
                audioMode = AudioManager.MODE_IN_COMMUNICATION,
                hasOwner = false,
            ),
        )
        // Allowed when our own app already holds the route (e.g., Call mode taking over from Always Listening).
        assertTrue(
            BluetoothRoutePolicy.shouldAttemptBluetooth(
                btMicEnabled = true,
                btPermitted = true,
                audioMode = AudioManager.MODE_IN_COMMUNICATION,
                hasOwner = true,
            ),
        )
        assertTrue(
            BluetoothRoutePolicy.shouldAttemptBluetooth(
                btMicEnabled = true,
                btPermitted = true,
                audioMode = AudioManager.MODE_NORMAL,
                hasOwner = false,
            ),
        )
    }

    @Test
    fun computeSavedModeNeverStrandsAudioInCallMode() {
        assertEquals(
            AudioManager.MODE_NORMAL,
            BluetoothRoutePolicy.computeSavedMode(
                currentMode = AudioManager.MODE_IN_COMMUNICATION,
                existingSavedMode = AudioManager.MODE_RINGTONE,
                alreadyHeld = false,
            ),
        )
        assertEquals(
            AudioManager.MODE_NORMAL,
            BluetoothRoutePolicy.computeSavedMode(
                currentMode = AudioManager.MODE_IN_CALL,
                existingSavedMode = AudioManager.MODE_RINGTONE,
                alreadyHeld = false,
            ),
        )
        assertEquals(
            AudioManager.MODE_RINGTONE,
            BluetoothRoutePolicy.computeSavedMode(
                currentMode = AudioManager.MODE_RINGTONE,
                existingSavedMode = AudioManager.MODE_NORMAL,
                alreadyHeld = false,
            ),
        )
        assertEquals(
            AudioManager.MODE_RINGTONE,
            BluetoothRoutePolicy.computeSavedMode(
                currentMode = AudioManager.MODE_IN_COMMUNICATION,
                existingSavedMode = AudioManager.MODE_RINGTONE,
                alreadyHeld = true,
            ),
        )
    }
}
