package com.hcw7882.airpodsconnect.audio

import android.content.Context
import android.media.AudioManager
import android.util.Log
import kotlinx.coroutines.*
import kotlin.math.roundToInt

/**
 * Smoothly ducks STREAM_MUSIC volume when AirPods Pro 2 report Conversational Awareness speech,
 * and restores the original volume once speech finishes (unless the user manually adjusted volume).
 */
class ConversationalAwarenessDucker(
    context: Context,
    private val scope: CoroutineScope,
) {
    companion object {
        private const val TAG = "AirPodsConnect"
        private const val DUCK_RATIO = 0.22f
    }

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var rampJob: Job? = null
    private var savedVolume: Int? = null
    private var targetDuckedVolume: Int? = null

    fun onSpeechStateChanged(speaking: Boolean, enabled: Boolean, bothInEar: Boolean, requireBothInEar: Boolean) {
        if (!enabled) {
            restoreIfDucked()
            return
        }
        if (speaking && requireBothInEar && !bothInEar) return

        if (speaking) {
            duck()
        } else {
            restoreIfDucked()
        }
    }

    fun release() {
        restoreIfDucked()
    }

    private fun duck() {
        if (savedVolume != null) return // already ducked
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (current <= 1) return

        val ducked = (current * DUCK_RATIO).roundToInt().coerceAtLeast(1)
        savedVolume = current
        targetDuckedVolume = ducked
        Log.i(TAG, "CA Ducker: ducking media volume $current -> $ducked")
        rampVolume(from = current, to = ducked, durationMs = 250L)
    }

    private fun restoreIfDucked() {
        val original = savedVolume ?: return
        val expectedDucked = targetDuckedVolume
        savedVolume = null
        targetDuckedVolume = null

        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        // Respect manual user volume edits during speech
        if (expectedDucked != null && kotlin.math.abs(current - expectedDucked) > 2) {
            Log.i(TAG, "CA Ducker: skipping restore because user changed volume manually ($current)")
            return
        }
        Log.i(TAG, "CA Ducker: restoring media volume $current -> $original")
        rampVolume(from = current, to = original, durationMs = 550L)
    }

    private fun rampVolume(from: Int, to: Int, durationMs: Long) {
        rampJob?.cancel()
        val steps = kotlin.math.abs(to - from).coerceAtLeast(1)
        val stepDelay = (durationMs / steps).coerceAtLeast(25L)
        val delta = if (to > from) 1 else -1

        rampJob = scope.launch(Dispatchers.Main) {
            var v = from
            repeat(steps) {
                v += delta
                runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) }
                delay(stepDelay)
            }
        }
    }
}
