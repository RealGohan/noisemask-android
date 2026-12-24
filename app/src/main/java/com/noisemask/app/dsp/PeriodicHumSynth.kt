package com.noisemask.app.dsp

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

data class HumParams(
    val targetFreqHz: Float = 60.0f,
    val phaseDegrees: Float = 180.0f,
    val cancelGain: Float = 0.20f,
    val includeSecondHarmonic: Boolean = false
)

/**
 * Open-loop periodic low-frequency hum synthesizer with per-sample parameter smoothing
 * and a hard 0.35 normalized peak amplitude cap.
 */
class PeriodicHumSynth(val sampleRate: Int = 48000) {

    @Volatile
    private var pendingParams: HumParams = HumParams()

    private val pendingReset = AtomicBoolean(false)
    private val paramSmoothCoeff: Double
    private val phaseIncScale: Double

    private var basePhase = 0.0
    private var hasRenderedAnyFrame = false

    private var smoothedFreqHz = DEFAULT_FREQ_HZ
    private var smoothedPhaseRad = DEFAULT_PHASE_RAD
    private var smoothedGain = DEFAULT_CANCEL_GAIN
    private var smoothedHarmonicMix = 0.0

    init {
        require(sampleRate >= MIN_SAMPLE_RATE) {
            "sampleRate must be >= $MIN_SAMPLE_RATE, got $sampleRate"
        }
        val fs = sampleRate.toDouble()
        paramSmoothCoeff = 1.0 - exp(-1.0 / (PARAM_SMOOTH_TAU_SEC * fs))
        phaseIncScale = TWO_PI / fs
    }

    fun updateParams(params: HumParams) {
        pendingParams = params
    }

    fun reset() {
        pendingReset.set(true)
    }

    fun renderStereoBlock(outInterleavedPcm: ShortArray, frameCount: Int) {
        if (pendingReset.getAndSet(false)) {
            basePhase = 0.0
            hasRenderedAnyFrame = false
        }

        val safeFrames = min(frameCount.coerceAtLeast(0), outInterleavedPcm.size / 2)
        if (safeFrames <= 0) {
            return
        }

        val params = pendingParams
        val nyquistSafeMax = 0.45 * sampleRate.toDouble()
        val targetFreqHz = if (params.targetFreqHz.isFinite()) {
            params.targetFreqHz.toDouble().coerceIn(MIN_FREQ_HZ, nyquistSafeMax)
        } else {
            DEFAULT_FREQ_HZ
        }
        val targetPhaseRad = if (params.phaseDegrees.isFinite()) {
            wrapZeroToTwoPi(params.phaseDegrees.toDouble() * DEG_TO_RAD)
        } else {
            DEFAULT_PHASE_RAD
        }
        val targetGain = if (params.cancelGain.isFinite()) {
            params.cancelGain.toDouble().coerceIn(0.0, 1.0)
        } else {
            DEFAULT_CANCEL_GAIN
        }
        val targetHarmonicMix = if (params.includeSecondHarmonic) 1.0 else 0.0

        if (!hasRenderedAnyFrame) {
            smoothedFreqHz = targetFreqHz
            smoothedPhaseRad = targetPhaseRad
            smoothedGain = targetGain
            smoothedHarmonicMix = targetHarmonicMix
            hasRenderedAnyFrame = true
        }

        for (i in 0 until safeFrames) {
            smoothedFreqHz += paramSmoothCoeff * (targetFreqHz - smoothedFreqHz)

            // Smooth phase offset along the shortest circular path in [-pi, pi]
            val rawDiff = targetPhaseRad - smoothedPhaseRad
            val phaseDiff = if (rawDiff > PI || rawDiff < -PI) {
                wrapMinusPiToPi(rawDiff)
            } else {
                rawDiff
            }
            smoothedPhaseRad = wrapZeroToTwoPi(smoothedPhaseRad + paramSmoothCoeff * phaseDiff)

            smoothedGain += paramSmoothCoeff * (targetGain - smoothedGain)
            smoothedHarmonicMix += paramSmoothCoeff * (targetHarmonicMix - smoothedHarmonicMix)

            val totalPhase = basePhase + smoothedPhaseRad
            val fundamental = sin(totalPhase)
            val waveform = if (smoothedHarmonicMix > HARMONIC_MIX_EPSILON) {
                val harmonicTerm = SECOND_HARMONIC_RATIO * smoothedHarmonicMix * sin(2.0 * totalPhase)
                (fundamental + harmonicTerm) / (1.0 + SECOND_HARMONIC_RATIO * smoothedHarmonicMix)
            } else {
                fundamental
            }

            val scaled = (waveform * smoothedGain * HARD_AMPLITUDE_CAP)
                .coerceIn(-HARD_AMPLITUDE_CAP, HARD_AMPLITUDE_CAP)
            val pcm = (scaled * 32767.0).toInt().coerceIn(-32767, 32767).toShort()

            val outIdx = i * 2
            outInterleavedPcm[outIdx] = pcm
            outInterleavedPcm[outIdx + 1] = pcm

            basePhase += smoothedFreqHz * phaseIncScale
            if (basePhase >= TWO_PI) {
                basePhase -= TWO_PI
            }
        }
    }

    private companion object {
        const val MIN_SAMPLE_RATE = 8000
        const val MIN_FREQ_HZ = 10.0
        const val DEFAULT_FREQ_HZ = 60.0
        const val DEFAULT_PHASE_RAD = PI
        const val DEFAULT_CANCEL_GAIN = 0.20

        const val PARAM_SMOOTH_TAU_SEC = 0.010
        const val SECOND_HARMONIC_RATIO = 0.35
        const val HARMONIC_MIX_EPSILON = 1e-6
        const val HARD_AMPLITUDE_CAP = 0.35

        const val TWO_PI = 2.0 * PI
        const val DEG_TO_RAD = PI / 180.0

        fun wrapZeroToTwoPi(angleRad: Double): Double {
            val wrapped = angleRad % TWO_PI
            return if (wrapped < 0.0) wrapped + TWO_PI else wrapped
        }

        fun wrapMinusPiToPi(angleRad: Double): Double {
            return wrapZeroToTwoPi(angleRad + PI) - PI
        }
    }
}
