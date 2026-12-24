package com.adampodcast.app.player

import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import com.adampodcast.app.model.AudioEnhancementPreset

class AudioEnhancementController {
    private var attachedSessionId: Int = -1
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var equalizer: Equalizer? = null

    var isDspAttached: Boolean = false
        private set

    fun attachToSession(sessionId: Int) {
        if (sessionId <= 0 || sessionId == attachedSessionId) return
        release()
        attachedSessionId = sessionId
        val leOk = runCatching {
            loudnessEnhancer = LoudnessEnhancer(sessionId)
            true
        }.getOrDefault(false)
        val eqOk = runCatching {
            equalizer = Equalizer(0, sessionId)
            true
        }.getOrDefault(false)
        isDspAttached = leOk || eqOk
    }

    fun applySettings(enabled: Boolean, preset: AudioEnhancementPreset) {
        val active = enabled && preset != AudioEnhancementPreset.OFF
        runCatching {
            loudnessEnhancer?.apply {
                setTargetGain(if (active) preset.loudnessGainMb else 0)
                this.enabled = active
            }
        }
        runCatching {
            equalizer?.let { eq ->
                eq.enabled = active
                if (active) {
                    applyEqualizerCurve(eq, preset)
                }
            }
        }
    }

    private fun applyEqualizerCurve(eq: Equalizer, preset: AudioEnhancementPreset) {
        val bands = eq.numberOfBands.toInt()
        val range = eq.bandLevelRange
        val minLevel = range[0].toInt()
        val maxLevel = range[1].toInt()

        for (b in 0 until bands) {
            val centerHz = eq.getCenterFreq(b.toShort()) / 1000
            val targetMb = when (preset) {
                AudioEnhancementPreset.OFF -> 0
                AudioEnhancementPreset.VOICE_BOOST -> when {
                    centerHz < 120 -> -300
                    centerHz in 120..350 -> -150
                    centerHz in 900..2500 -> 400
                    centerHz in 2501..4500 -> 450
                    else -> 150
                }
                AudioEnhancementPreset.LOUDNESS_NORMALIZE -> when {
                    centerHz < 100 -> -150
                    centerHz in 1000..4000 -> 150
                    else -> 0
                }
                AudioEnhancementPreset.DE_MUD_CRISP -> when {
                    centerHz < 120 -> -200
                    centerHz in 200..500 -> -400
                    centerHz in 2500..9000 -> 400
                    else -> 100
                }
            }
            val clamped = targetMb.coerceIn(minLevel, maxLevel).toShort()
            eq.setBandLevel(b.toShort(), clamped)
        }
    }

    fun release() {
        runCatching { loudnessEnhancer?.release() }
        runCatching { equalizer?.release() }
        loudnessEnhancer = null
        equalizer = null
        attachedSessionId = -1
        isDspAttached = false
    }
}
