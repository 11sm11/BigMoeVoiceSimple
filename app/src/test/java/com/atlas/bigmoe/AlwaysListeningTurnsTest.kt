package com.atlas.bigmoe

import com.atlas.bigmoe.voice.AlwaysListeningTurns
import com.atlas.bigmoe.voice.AlwaysListeningTurns.Phase
import com.atlas.bigmoe.voice.AlwaysListeningTurns.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlwaysListeningTurnsTest {
    @Test
    fun wakeTurnWithFollowUpWindowAndTimeoutReturnsToStandby() {
        val turns = AlwaysListeningTurns()
        assertEquals(Step.StartKws, turns.arm())
        assertEquals(Phase.STANDBY, turns.phase)
        assertTrue(turns.armed)

        assertEquals(Step.PlayChimeAndListen(isFollowUp = false), turns.wakeTriggered(fromEarbud = false))
        assertEquals(Phase.LISTENING, turns.phase)

        assertEquals(Step.Send("what time is it"), turns.heard("  what time is it  "))
        assertEquals(Phase.WAITING, turns.phase)

        assertEquals(Step.PlayChimeAndListen(isFollowUp = true), turns.replied(followUpEnabled = true))
        assertEquals(Phase.FOLLOW_UP, turns.phase)

        // User asks a follow-up within the 8-second window.
        assertEquals(Step.Send("and tomorrow's weather"), turns.heard("and tomorrow's weather"))
        assertEquals(Phase.WAITING, turns.phase)

        assertEquals(Step.PlayChimeAndListen(isFollowUp = true), turns.replied(followUpEnabled = true))
        assertEquals(Phase.FOLLOW_UP, turns.phase)

        // Silence after follow-up -> returns cleanly to KWS standby.
        assertEquals(Step.ReturnToStandby, turns.followUpTimeout())
        assertEquals(Phase.STANDBY, turns.phase)
    }

    @Test
    fun wakeTurnWithoutFollowUpReturnsDirectlyToStandby() {
        val turns = AlwaysListeningTurns()
        turns.arm()
        turns.wakeTriggered()
        turns.heard("hello")
        assertEquals(Step.ReturnToStandby, turns.replied(followUpEnabled = false))
        assertEquals(Phase.STANDBY, turns.phase)
    }

    @Test
    fun earbudTriggerWhilePausedReturnsToPausedWithoutReArming() {
        val turns = AlwaysListeningTurns()
        assertEquals(Step.StopKwsAndReleaseBt, turns.pause())
        assertEquals(Phase.PAUSED, turns.phase)
        assertFalse(turns.armed)

        // Voice wake ignored while paused, earbud trigger allowed.
        assertEquals(Step.None, turns.wakeTriggered(fromEarbud = false))
        assertEquals(Step.PlayChimeAndListen(isFollowUp = false), turns.wakeTriggered(fromEarbud = true))
        assertEquals(Phase.LISTENING, turns.phase)

        turns.heard("quick note")
        turns.replied(followUpEnabled = true)
        assertEquals(Phase.FOLLOW_UP, turns.phase)

        assertEquals(Step.Pause, turns.followUpTimeout())
        assertEquals(Phase.PAUSED, turns.phase)
        assertFalse(turns.armed)
    }

    @Test
    fun transientErrorsRetryThenReturnToStandby() {
        val turns = AlwaysListeningTurns(maxRetries = 2)
        turns.arm()
        turns.wakeTriggered()
        assertEquals(Step.RetryListen(isFollowUp = false), turns.transient())
        assertEquals(Step.RetryListen(isFollowUp = false), turns.transient())
        assertEquals(Step.ReturnToStandby, turns.transient())
        assertEquals(Phase.STANDBY, turns.phase)
    }

    @Test
    fun pauseDuringActiveTurnImmediatelyStopsKwsAndReleasesBt() {
        val turns = AlwaysListeningTurns()
        turns.arm()
        turns.wakeTriggered()
        assertEquals(Step.StopKwsAndReleaseBt, turns.pause())
        assertEquals(Phase.PAUSED, turns.phase)
        assertFalse(turns.armed)
    }
}
