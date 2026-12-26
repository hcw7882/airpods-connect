package com.hcw7882.airpodsconnect.protocol

/**
 * Pure-JVM In-Ear Auto-Pause / Auto-Resume state machine driven by AACP 0x0006 EarDetectionReport.
 *
 * - Pauses local media when ear state drops from active in-ear (prevCount > 0 && inEarCount < prevCount)
 *   while local audio is playing and no remote peer owns audio.
 * - Resumes local media ONLY when both buds return in-ear within [graceWindowMs] (default 30 s)
 *   and this controller initiated the pause.
 * - Suppresses both actions whenever a remote peer owns audio (prevents toggling Android media
 *   while removing a bud during iPhone playback) or when disabled.
 * - Zero android.* imports.
 */
class InEarPlaybackController(
    private val graceWindowMs: Long = 30_000L,
) {
    enum class Action {
        NONE,
        PAUSE_MEDIA,
        RESUME_MEDIA,
    }

    private var lastInEarCount: Int? = null
    private var pausedByEarRemovalAtMs: Long? = null

    fun onEarStateChanged(
        nowMs: Long,
        earState: EarState,
        localAudioPlaying: Boolean,
        remotePeerOwnsAudio: Boolean,
        enabled: Boolean,
    ): Action = onEarStateChanged(
        nowMs = nowMs,
        leftInEar = earState.left == EarPlacement.IN_EAR,
        rightInEar = earState.right == EarPlacement.IN_EAR,
        localAudioPlaying = localAudioPlaying,
        remotePeerOwnsAudio = remotePeerOwnsAudio,
        enabled = enabled,
    )

    fun onEarStateChanged(
        nowMs: Long,
        leftInEar: Boolean,
        rightInEar: Boolean,
        localAudioPlaying: Boolean,
        remotePeerOwnsAudio: Boolean,
        enabled: Boolean,
    ): Action {
        val inEarCount = (if (leftInEar) 1 else 0) + (if (rightInEar) 1 else 0)
        val prevCount = lastInEarCount
        lastInEarCount = inEarCount

        if (!enabled || remotePeerOwnsAudio) {
            pausedByEarRemovalAtMs = null
            return Action.NONE
        }

        if (prevCount == null) {
            return Action.NONE
        }

        val pausedAt = pausedByEarRemovalAtMs
        if (pausedAt != null) {
            if (localAudioPlaying || nowMs < pausedAt || (nowMs - pausedAt) > graceWindowMs) {
                pausedByEarRemovalAtMs = null
            }
        }

        // Pause rule: local playback active and at least one bud was removed
        if (localAudioPlaying && prevCount > 0 && inEarCount < prevCount) {
            pausedByEarRemovalAtMs = nowMs
            return Action.PAUSE_MEDIA
        }

        // Resume rule: both buds back in-ear within the 30-second grace window
        val activePauseAt = pausedByEarRemovalAtMs
        if (activePauseAt != null && inEarCount == 2 && prevCount < 2 && (nowMs - activePauseAt) in 0L..graceWindowMs) {
            pausedByEarRemovalAtMs = null
            return Action.RESUME_MEDIA
        }

        return Action.NONE
    }

    fun onLocalAudioResumedManually() {
        pausedByEarRemovalAtMs = null
    }

    fun onDisconnected() {
        lastInEarCount = null
        pausedByEarRemovalAtMs = null
    }

    fun hasPendingResume(nowMs: Long): Boolean {
        val pausedAt = pausedByEarRemovalAtMs ?: return false
        return (nowMs - pausedAt) in 0L..graceWindowMs
    }

    fun reset() {
        lastInEarCount = null
        pausedByEarRemovalAtMs = null
    }
}
