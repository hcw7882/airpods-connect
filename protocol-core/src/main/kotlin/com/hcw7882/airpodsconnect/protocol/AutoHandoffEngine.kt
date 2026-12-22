package com.hcw7882.airpodsconnect.protocol

/**
 * Pure-JVM Software Auto-Handoff state machine (works on any firmware without VendorID 0x004C spoofing).
 *
 * - Pull-on-Play / Pull-on-Call: pulls audio to this phone when media playback or a voice call starts,
 *   AirPods are bonded & not currently active here, and an IRK-verified BLE report was seen recently.
 *   Enforces a cooldown (default 15 s), with voice-call priority able to override a recent media pull once.
 * - Idle Hand-Back: when audio profiles are connected here with no media or call active for the
 *   configured timeout, emits [HandoffAction.ReleaseIdleAudio] once so paired Apple devices can reclaim audio.
 */
class AutoHandoffEngine(
    private val cooldownMs: Long = 15_000L,
) {
    enum class HandoffTrigger {
        MEDIA_PLAYBACK,
        VOICE_CALL,
    }

    sealed interface HandoffAction {
        data object None : HandoffAction
        data class PullAudioToThisPhone(val trigger: HandoffTrigger) : HandoffAction
        data class ReleaseIdleAudio(val idleDurationMs: Long) : HandoffAction
    }

    data class HandoffSnapshot(
        val nowMs: Long,
        val isBonded: Boolean,
        val isAudioConnectedHere: Boolean,
        val isMediaPlaying: Boolean,
        val isCallActive: Boolean,
        val lastVerifiedBleSeenMs: Long?,
        val bleNearbyOrInEar: Boolean = true,
        val pullEnabled: Boolean,
        val recencyWindowMs: Long = 60_000L,
        val idleHandBackTimeoutMs: Long = 0L,
    )

    private var lastPullMs: Long = 0L
    private var lastPullTrigger: HandoffTrigger? = null
    private var idleSinceMs: Long? = null
    private var idleReleased: Boolean = false

    fun evaluate(snapshot: HandoffSnapshot): HandoffAction {
        val audioActive = snapshot.isCallActive || snapshot.isMediaPlaying

        if (!snapshot.isAudioConnectedHere) {
            idleSinceMs = null
            idleReleased = false

            if (!snapshot.pullEnabled || !snapshot.isBonded || !audioActive || !snapshot.bleNearbyOrInEar) {
                return HandoffAction.None
            }
            val seenMs = snapshot.lastVerifiedBleSeenMs ?: return HandoffAction.None
            val ageMs = snapshot.nowMs - seenMs
            if (ageMs !in 0..snapshot.recencyWindowMs) {
                return HandoffAction.None
            }

            val trigger = if (snapshot.isCallActive) HandoffTrigger.VOICE_CALL else HandoffTrigger.MEDIA_PLAYBACK
            val inCooldown = lastPullMs != 0L && (snapshot.nowMs - lastPullMs) < cooldownMs
            val allowCallOverride = trigger == HandoffTrigger.VOICE_CALL && lastPullTrigger != HandoffTrigger.VOICE_CALL
            if (inCooldown && !allowCallOverride) {
                return HandoffAction.None
            }

            lastPullMs = snapshot.nowMs
            lastPullTrigger = trigger
            return HandoffAction.PullAudioToThisPhone(trigger)
        }

        // Audio is currently connected on this phone: manage idle hand-back timer
        if (audioActive || snapshot.idleHandBackTimeoutMs <= 0L) {
            idleSinceMs = null
            idleReleased = false
            return HandoffAction.None
        }
        if (idleReleased) {
            return HandoffAction.None
        }
        val startedIdle = idleSinceMs
        if (startedIdle == null) {
            idleSinceMs = snapshot.nowMs
            return HandoffAction.None
        }
        val elapsed = snapshot.nowMs - startedIdle
        return if (elapsed >= snapshot.idleHandBackTimeoutMs) {
            idleReleased = true
            HandoffAction.ReleaseIdleAudio(elapsed)
        } else {
            HandoffAction.None
        }
    }

    fun remainingIdleMs(nowMs: Long, timeoutMs: Long): Long? {
        if (timeoutMs <= 0L || idleReleased) return null
        val startedIdle = idleSinceMs ?: return null
        return (timeoutMs - (nowMs - startedIdle)).coerceAtLeast(0L)
    }

    fun reset() {
        lastPullMs = 0L
        lastPullTrigger = null
        idleSinceMs = null
        idleReleased = false
    }
}
