package com.atlas.bigmoe.voice

/**
 * Pure state machine for Always Listening mode:
 * wake-word standby (KWS) -> wake chime & STT -> LLM + TTS -> optional 8s follow-up window -> standby.
 *
 * Also supports earbud-button triggers while voice wake is paused (returning cleanly to PAUSED
 * afterwards rather than unexpectedly re-arming voice wake).
 */
class AlwaysListeningTurns(private val maxRetries: Int = 2) {
    enum class Phase {
        STOPPED,
        PAUSED,
        STANDBY,
        LISTENING,
        WAITING,
        FOLLOW_UP,
    }

    sealed class Step {
        data object None : Step()
        data object StartKws : Step()
        data object StopKwsAndReleaseBt : Step()
        data class PlayChimeAndListen(val isFollowUp: Boolean) : Step()
        data class RetryListen(val isFollowUp: Boolean) : Step()
        data class Send(val text: String) : Step()
        data object ReturnToStandby : Step()
        data object Pause : Step()
    }

    var phase: Phase = Phase.STOPPED
        private set

    /** Whether continuous KWS voice wake is armed (ON) vs paused (OFF). */
    var armed: Boolean = false
        private set

    private var retries = 0

    /** Turns Always Listening ON: enters KWS wake-word standby. */
    fun arm(): Step {
        armed = true
        retries = 0
        if (phase == Phase.LISTENING || phase == Phase.WAITING || phase == Phase.FOLLOW_UP) {
            return Step.None
        }
        phase = Phase.STANDBY
        return Step.StartKws
    }

    /** Turns Always Listening OFF: stops KWS and releases Bluetooth SCO immediately. */
    fun pause(): Step {
        armed = false
        retries = 0
        phase = Phase.PAUSED
        return Step.StopKwsAndReleaseBt
    }

    /** Stops the service completely. */
    fun stop(): Step {
        armed = false
        retries = 0
        phase = Phase.STOPPED
        return Step.StopKwsAndReleaseBt
    }

    /**
     * Triggered by a detected wake word (while in STANDBY) or an earbud button press (in STANDBY or PAUSED).
     * Ignored if already actively listening or waiting on a turn.
     */
    fun wakeTriggered(fromEarbud: Boolean = false): Step {
        if (phase == Phase.LISTENING || phase == Phase.WAITING || phase == Phase.FOLLOW_UP) return Step.None
        if (!fromEarbud && phase != Phase.STANDBY) return Step.None
        if (phase == Phase.STOPPED) return Step.None
        retries = 0
        phase = Phase.LISTENING
        return Step.PlayChimeAndListen(isFollowUp = false)
    }

    /** Speech-to-text returned text during initial listen or follow-up window. */
    fun heard(text: String): Step {
        if (phase != Phase.LISTENING && phase != Phase.FOLLOW_UP) return Step.None
        if (text.isBlank()) return nothing()
        retries = 0
        phase = Phase.WAITING
        return Step.Send(text.trim())
    }

    /** Assistant reply finished speaking via TTS. */
    fun replied(followUpEnabled: Boolean): Step {
        if (phase != Phase.WAITING) return Step.None
        retries = 0
        if (followUpEnabled) {
            phase = Phase.FOLLOW_UP
            return Step.PlayChimeAndListen(isFollowUp = true)
        }
        return finishTurn()
    }

    /** Silence, no match, or follow-up window timeout. */
    fun nothing(): Step {
        if (phase != Phase.LISTENING && phase != Phase.FOLLOW_UP) return Step.None
        retries = 0
        return finishTurn()
    }

    /** Follow-up window timed out after ~8s without a reply. */
    fun followUpTimeout(): Step {
        if (phase != Phase.FOLLOW_UP) return Step.None
        retries = 0
        return finishTurn()
    }

    /** Passing recognizer error (busy/disconnected): retry briefly before returning to standby. */
    fun transient(): Step {
        if (phase != Phase.LISTENING && phase != Phase.FOLLOW_UP) return Step.None
        val isFollowUp = phase == Phase.FOLLOW_UP
        retries++
        if (retries <= maxRetries) return Step.RetryListen(isFollowUp)
        retries = 0
        return finishTurn()
    }

    /** Recoverable error during a turn: never gets stuck; returns to standby or paused. */
    fun problem(): Step {
        if (phase == Phase.STOPPED || phase == Phase.PAUSED || phase == Phase.STANDBY) return Step.None
        retries = 0
        return finishTurn()
    }

    private fun finishTurn(): Step {
        return if (armed) {
            phase = Phase.STANDBY
            Step.ReturnToStandby
        } else {
            phase = Phase.PAUSED
            Step.Pause
        }
    }
}
