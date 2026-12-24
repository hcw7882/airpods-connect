package com.hcw7882.airpodsconnect.protocol

/**
 * Pure-JVM state machine decoupling fast True 2-Device Multipoint ownership signaling
 * (AACP Control Command 0x06 OwnsConnection=true/false) from legacy A2DP idle hand-back.
 *
 * - Claims 0x06=1 immediately when local media/call audio starts while connected/in-ear.
 * - Debounces pause/stop by [OwnershipSnapshot.releaseDelaySec] (default 3 s) so track skips
 *   and brief pauses do not flap; releases 0x06=0 without tearing down A2DP/ACL.
 * - Zero android.* imports.
 */
class MultipointOwnershipEngine(
    private val claimCooldownMs: Long = 3_000L,
) {
    sealed interface OwnershipAction {
        data object None : OwnershipAction
        data class ClaimOwnership(val reason: String) : OwnershipAction
        data class ReleaseOwnership(val pauseDurationMs: Long, val delaySec: Int) : OwnershipAction
    }

    data class OwnershipSnapshot(
        val nowMs: Long,
        val isAacpConnected: Boolean,
        val isMultipointLive: Boolean,
        val isInEarOrConnected: Boolean,
        val isMediaPlaying: Boolean,
        val isCallActive: Boolean,
        val multipointState: MultipointState,
        val releaseDelaySec: Int,
    )

    private var claimedByThisPhone: Boolean = false
    private var wasAudioActive: Boolean = false
    private var lastClaimSentMs: Long = 0L
    private var pauseSinceMs: Long? = null
    private var releasedAfterPause: Boolean = false

    fun evaluate(snapshot: OwnershipSnapshot): OwnershipAction {
        if (!snapshot.isAacpConnected) {
            reset()
            return OwnershipAction.None
        }

        val audioActive = snapshot.isCallActive || snapshot.isMediaPlaying
        if (audioActive) {
            pauseSinceMs = null
            releasedAfterPause = false
            wasAudioActive = true

            if (snapshot.isInEarOrConnected) {
                val cooldownElapsed = lastClaimSentMs == 0L || (snapshot.nowMs - lastClaimSentMs) >= claimCooldownMs
                val shouldClaim = !claimedByThisPhone ||
                    (snapshot.multipointState == MultipointState.OTHER_DEVICE_ACTIVE && cooldownElapsed)
                if (shouldClaim) {
                    claimedByThisPhone = true
                    lastClaimSentMs = snapshot.nowMs
                    val reason = if (snapshot.isCallActive) "local call started" else "local media playback started"
                    return OwnershipAction.ClaimOwnership(reason)
                }
            }
            return OwnershipAction.None
        }

        wasAudioActive = false
        if (!snapshot.isMultipointLive || snapshot.releaseDelaySec <= 0) {
            pauseSinceMs = null
            return OwnershipAction.None
        }

        if (!claimedByThisPhone || releasedAfterPause) {
            pauseSinceMs = null
            return OwnershipAction.None
        }

        val delayMs = snapshot.releaseDelaySec * 1_000L
        val startedPause = pauseSinceMs
        if (startedPause == null) {
            pauseSinceMs = snapshot.nowMs
            return OwnershipAction.None
        }

        val elapsed = snapshot.nowMs - startedPause
        return if (elapsed >= delayMs) {
            claimedByThisPhone = false
            releasedAfterPause = true
            pauseSinceMs = null
            OwnershipAction.ReleaseOwnership(
                pauseDurationMs = elapsed,
                delaySec = snapshot.releaseDelaySec,
            )
        } else {
            OwnershipAction.None
        }
    }

    fun remainingReleaseMs(nowMs: Long, delaySec: Int): Long? {
        if (delaySec <= 0 || !claimedByThisPhone || releasedAfterPause) return null
        val start = pauseSinceMs ?: return null
        return (delaySec * 1_000L - (nowMs - start)).coerceAtLeast(0L)
    }

    fun onRemotePeerClaimed() {
        claimedByThisPhone = false
        pauseSinceMs = null
        releasedAfterPause = true
    }

    fun onOwnershipConfirmed(owns: Boolean) {
        if (owns) {
            claimedByThisPhone = true
            releasedAfterPause = false
        } else {
            claimedByThisPhone = false
            pauseSinceMs = null
            releasedAfterPause = true
        }
    }

    fun isReleased(): Boolean = !claimedByThisPhone || releasedAfterPause

    fun reset() {
        claimedByThisPhone = false
        wasAudioActive = false
        lastClaimSentMs = 0L
        pauseSinceMs = null
        releasedAfterPause = false
    }
}
