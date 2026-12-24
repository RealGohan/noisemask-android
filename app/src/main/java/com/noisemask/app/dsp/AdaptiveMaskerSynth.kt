package com.noisemask.app.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tanh

enum class MaskTexture {
    BROWN,
    PINK,
    RAIN
}

data class MaskerParams(
    val texture: MaskTexture = MaskTexture.BROWN,
    val baseFloor: Float = 0.30f,
    val triggerThreshold: Float = 0.45f,
    val adaptiveBoost: Float = 0.65f,
    val safetyCeiling: Float = 0.75f
)

class AdaptiveMaskerSynth(val sampleRate: Int = 48000) {

    @Volatile
    private var pendingParams: MaskerParams = MaskerParams()

    @Volatile
    private var pendingAmbientBands: BandLevelsDb = BandLevelsDb(SILENT_DB, SILENT_DB, SILENT_DB)

    private val attackCoeff: Float
    private val releaseCoeff: Float
    private val paramSmoothCoeff: Float
    private val textureCrossfadeCoeff: Float
    private val brownLeak: Float
    private val brownInputGain: Float
    private val rainHpCoeff: Float
    private val rainDropDecay: Float
    private val rainDropTriggerProb: Float
    private val rainSwellInc: Float

    private var hasRenderedAnyFrame = false

    private var weightBrown = 1f
    private var weightPink = 0f
    private var weightRain = 0f

    private var smoothedBaseFloor = 0.30f
    private var smoothedAdaptiveBoost = 0.65f
    private var smoothedThresholdShiftDb = 0f

    private var envLow = 0f
    private var envMid = 0f
    private var envHigh = 0f

    private val leftChannel: ChannelState
    private val rightChannel: ChannelState

    init {
        require(sampleRate > 0) { "sampleRate must be positive, got $sampleRate" }

        val fs = sampleRate.toDouble()
        attackCoeff = (1.0 - exp(-1.0 / (ATTACK_TAU_SEC * fs))).toFloat()
        releaseCoeff = (1.0 - exp(-1.0 / (RELEASE_TAU_SEC * fs))).toFloat()
        paramSmoothCoeff = (1.0 - exp(-1.0 / (PARAM_SMOOTH_TAU_SEC * fs))).toFloat()
        textureCrossfadeCoeff = (1.0 - exp(-1.0 / (TEXTURE_XFADE_TAU_SEC * fs))).toFloat()

        brownLeak = exp(-2.0 * PI * BROWN_CORNER_HZ / fs).toFloat()
        brownInputGain = (BROWN_RMS_SCALE * sqrt((1.0 - brownLeak * brownLeak).coerceAtLeast(1e-6))).toFloat()

        val rainHpOmega = 2.0 * PI * min(RAIN_HP_HZ, 0.45 * fs) / fs
        rainHpCoeff = exp(-rainHpOmega).toFloat()
        rainDropDecay = exp(-1.0 / (RAIN_DROP_TAU_SEC * fs)).toFloat()
        rainDropTriggerProb = (RAIN_DROPS_PER_SEC / fs).toFloat()
        rainSwellInc = (2.0 * PI * RAIN_SWELL_HZ / fs).toFloat()

        leftChannel = ChannelState(
            seed = 0x13579BDF,
            initialSwellPhase = 0f,
            sampleRate = sampleRate
        )
        rightChannel = ChannelState(
            seed = 0x2468ACE1,
            initialSwellPhase = 1.9f,
            sampleRate = sampleRate
        )
    }

    fun updateParams(params: MaskerParams) {
        pendingParams = params
    }

    fun updateAmbientBands(bands: BandLevelsDb) {
        pendingAmbientBands = bands
    }

    fun reset() {
        hasRenderedAnyFrame = false
        envLow = 0f
        envMid = 0f
        envHigh = 0f
        leftChannel.reset()
        rightChannel.reset()
    }

    fun renderStereoBlock(outInterleavedPcm: ShortArray, frameCount: Int): FloatArray {
        val safeFrames = min(frameCount.coerceAtLeast(0), outInterleavedPcm.size / 2)
        if (safeFrames <= 0) {
            return floatArrayOf(0f, 0f, 0f)
        }

        val params = pendingParams
        val bands = pendingAmbientBands

        val targetBaseFloor = sanitizeUnit(params.baseFloor, DEFAULT_BASE_FLOOR)
        val targetTrigger = sanitizeUnit(params.triggerThreshold, DEFAULT_TRIGGER_THRESHOLD)
        val targetBoost = sanitizeUnit(params.adaptiveBoost, DEFAULT_ADAPTIVE_BOOST)
        val rawCeiling = if (params.safetyCeiling.isFinite()) params.safetyCeiling else DEFAULT_SAFETY_CEILING
        val effectiveCeiling = min(rawCeiling.coerceIn(MIN_SAFETY_CEILING, 1.0f), GLOBAL_BRICKWALL_CEILING)

        val targetThreshShiftDb = (-70f + targetTrigger * 45f) - MID_BASELINE_DB
        val targetBrown = if (params.texture == MaskTexture.BROWN) 1f else 0f
        val targetPink = if (params.texture == MaskTexture.PINK) 1f else 0f
        val targetRain = if (params.texture == MaskTexture.RAIN) 1f else 0f

        if (!hasRenderedAnyFrame) {
            weightBrown = targetBrown
            weightPink = targetPink
            weightRain = targetRain
            smoothedBaseFloor = targetBaseFloor
            smoothedAdaptiveBoost = targetBoost
            smoothedThresholdShiftDb = targetThreshShiftDb
            hasRenderedAnyFrame = true
        }

        val ambientLowDb = sanitizeDb(bands.lowDb)
        val ambientMidDb = sanitizeDb(bands.midDb)
        val ambientHighDb = sanitizeDb(bands.highDb)

        var sumSqLow = 0.0
        var sumSqMid = 0.0
        var sumSqHigh = 0.0

        for (i in 0 until safeFrames) {
            weightBrown = flushDenormal(weightBrown + textureCrossfadeCoeff * (targetBrown - weightBrown))
            weightPink = flushDenormal(weightPink + textureCrossfadeCoeff * (targetPink - weightPink))
            weightRain = flushDenormal(weightRain + textureCrossfadeCoeff * (targetRain - weightRain))

            smoothedBaseFloor = flushDenormal(
                smoothedBaseFloor + paramSmoothCoeff * (targetBaseFloor - smoothedBaseFloor)
            )
            smoothedAdaptiveBoost = flushDenormal(
                smoothedAdaptiveBoost + paramSmoothCoeff * (targetBoost - smoothedAdaptiveBoost)
            )
            smoothedThresholdShiftDb = flushDenormal(
                smoothedThresholdShiftDb + paramSmoothCoeff * (targetThreshShiftDb - smoothedThresholdShiftDb)
            )

            val threshLowDb = LOW_BASELINE_DB + smoothedThresholdShiftDb
            val threshMidDb = MID_BASELINE_DB + smoothedThresholdShiftDb
            val threshHighDb = HIGH_BASELINE_DB + smoothedThresholdShiftDb

            val targetEnvLow = ((ambientLowDb - threshLowDb) / EXCESS_RANGE_DB).coerceIn(0f, 1f)
            val targetEnvMid = ((ambientMidDb - threshMidDb) / EXCESS_RANGE_DB).coerceIn(0f, 1f)
            val targetEnvHigh = ((ambientHighDb - threshHighDb) / EXCESS_RANGE_DB).coerceIn(0f, 1f)

            envLow = stepEnvelope(envLow, targetEnvLow)
            envMid = stepEnvelope(envMid, targetEnvMid)
            envHigh = stepEnvelope(envHigh, targetEnvHigh)

            val gainLow = smoothedBaseFloor + smoothedAdaptiveBoost * BOOST_HEADROOM * envLow
            val gainMid = smoothedBaseFloor + smoothedAdaptiveBoost * BOOST_HEADROOM * envMid
            val gainHigh = smoothedBaseFloor + smoothedAdaptiveBoost * BOOST_HEADROOM * envHigh

            val rawL = leftChannel.nextTextureSample(weightBrown, weightPink, weightRain)
            val rawR = rightChannel.nextTextureSample(weightBrown, weightPink, weightRain)

            val stereoL = DRY_CROSSFEED_NORM * rawL + CROSSFEED_GAIN * rawR
            val stereoR = DRY_CROSSFEED_NORM * rawR + CROSSFEED_GAIN * rawL

            val lowL = leftChannel.lowFilter.process(stereoL) * gainLow
            val midL = leftChannel.midFilter.process(stereoL) * gainMid
            val highL = leftChannel.highFilter.process(stereoL) * gainHigh

            val lowR = rightChannel.lowFilter.process(stereoR) * gainLow
            val midR = rightChannel.midFilter.process(stereoR) * gainMid
            val highR = rightChannel.highFilter.process(stereoR) * gainHigh

            sumSqLow += (lowL * lowL + lowR * lowR).toDouble()
            sumSqMid += (midL * midL + midR * midR).toDouble()
            sumSqHigh += (highL * highL + highR * highR).toDouble()

            val mixedL = (lowL + midL + highL) * MASTER_MIX_GAIN
            val mixedR = (lowR + midR + highR) * MASTER_MIX_GAIN

            val outIdx = i * 2
            outInterleavedPcm[outIdx] = saturateAndQuantize(mixedL, effectiveCeiling)
            outInterleavedPcm[outIdx + 1] = saturateAndQuantize(mixedR, effectiveCeiling)
        }

        val invSampleCount = 1.0 / (2.0 * safeFrames)
        val meterLow = (sqrt(sumSqLow * invSampleCount).toFloat() * METER_SCALE).coerceIn(0f, 1f)
        val meterMid = (sqrt(sumSqMid * invSampleCount).toFloat() * METER_SCALE).coerceIn(0f, 1f)
        val meterHigh = (sqrt(sumSqHigh * invSampleCount).toFloat() * METER_SCALE).coerceIn(0f, 1f)

        return floatArrayOf(
            if (meterLow.isFinite()) meterLow else 0f,
            if (meterMid.isFinite()) meterMid else 0f,
            if (meterHigh.isFinite()) meterHigh else 0f
        )
    }

    private fun stepEnvelope(current: Float, target: Float): Float {
        val coeff = if (target > current) attackCoeff else releaseCoeff
        return flushDenormal(current + coeff * (target - current))
    }

    private fun saturateAndQuantize(sample: Float, ceiling: Float): Short {
        val safeSample = if (sample.isFinite()) sample else 0f
        val soft = ceiling * tanh((safeSample / ceiling).toDouble()).toFloat()
        val clamped = if (soft.isFinite()) soft.coerceIn(-ceiling, ceiling) else 0f
        return (clamped * 32767f).toInt().coerceIn(-32767, 32767).toShort()
    }

    private fun sanitizeUnit(value: Float, fallback: Float): Float {
        return if (value.isFinite()) value.coerceIn(0f, 1f) else fallback
    }

    private fun sanitizeDb(db: Float): Float = when {
        db.isNaN() -> SILENT_DB
        db == Float.NEGATIVE_INFINITY -> SILENT_DB
        db == Float.POSITIVE_INFINITY -> MAX_INPUT_DB
        else -> db.coerceIn(SILENT_DB, MAX_INPUT_DB)
    }

    private inner class ChannelState(
        private val seed: Int,
        private val initialSwellPhase: Float,
        sampleRate: Int
    ) {
        private var rngState = seed
        private var b0 = 0f
        private var b1 = 0f
        private var b2 = 0f
        private var b3 = 0f
        private var b4 = 0f
        private var b5 = 0f
        private var b6 = 0f
        private var brownState = 0f
        private var rainHpState = 0f
        private var rainPrevWhite = 0f
        private var rainDropEnv = 0f
        private var rainSwellPhase = initialSwellPhase

        val lowFilter = BiquadBandpass(sampleRate, LOW_CENTER_HZ, LOW_BW_OCTAVES)
        val midFilter = BiquadBandpass(sampleRate, MID_CENTER_HZ, MID_BW_OCTAVES)
        val highFilter = BiquadBandpass(sampleRate, HIGH_CENTER_HZ, HIGH_BW_OCTAVES)

        fun reset() {
            rngState = seed
            b0 = 0f
            b1 = 0f
            b2 = 0f
            b3 = 0f
            b4 = 0f
            b5 = 0f
            b6 = 0f
            brownState = 0f
            rainHpState = 0f
            rainPrevWhite = 0f
            rainDropEnv = 0f
            rainSwellPhase = initialSwellPhase
            lowFilter.reset()
            midFilter.reset()
            highFilter.reset()
        }

        fun nextTextureSample(wBrown: Float, wPink: Float, wRain: Float): Float {
            val white = nextWhite()
            val uniform01 = 0.5f * (white + 1f)

            // Paul Kellet refined pink filter
            b0 = flushDenormal(0.99886f * b0 + white * 0.0555179f)
            b1 = flushDenormal(0.99332f * b1 + white * 0.0750759f)
            b2 = flushDenormal(0.96900f * b2 + white * 0.1538520f)
            b3 = flushDenormal(0.86650f * b3 + white * 0.3104856f)
            b4 = flushDenormal(0.55000f * b4 + white * 0.5329522f)
            b5 = flushDenormal(-0.7616f * b5 - white * 0.0168980f)
            val pink = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362f) * PINK_NORM_GAIN
            b6 = flushDenormal(white * 0.115926f)

            // Leaky integrator brown filter with minimal pink upper warmth
            brownState = flushDenormal(brownLeak * brownState + brownInputGain * white)
            val brownTex = 0.94f * brownState + 0.06f * pink

            // High-passed white + slow swell + droplet modulation for rain texture
            rainHpState = flushDenormal(rainHpCoeff * (rainHpState + white - rainPrevWhite))
            rainPrevWhite = white
            rainSwellPhase += rainSwellInc
            if (rainSwellPhase > TWO_PI_FLOAT) {
                rainSwellPhase -= TWO_PI_FLOAT
            }
            val swell = 0.88f + 0.12f * sin(rainSwellPhase)
            if (uniform01 < rainDropTriggerProb) {
                val dropStrength = 0.35f + 0.45f * abs(nextWhite())
                if (dropStrength > rainDropEnv) {
                    rainDropEnv = dropStrength
                }
            } else {
                rainDropEnv = flushDenormal(rainDropEnv * rainDropDecay)
            }
            val rainBed = 0.62f * pink + 0.38f * rainHpState
            val rainTex = rainBed * swell + 0.25f * rainDropEnv * rainHpState

            return wBrown * brownTex + wPink * pink + wRain * rainTex
        }

        private fun nextWhite(): Float {
            var x = rngState
            x = x xor (x shl 13)
            x = x xor (x ushr 17)
            x = x xor (x shl 5)
            rngState = if (x != 0) x else seed
            return rngState.toFloat() / 2147483648f
        }
    }

    private class BiquadBandpass(
        sampleRate: Int,
        centerHz: Double,
        bwOctaves: Double
    ) {
        private val b0: Float
        private val b2: Float
        private val a1: Float
        private val a2: Float

        private var z1 = 0f
        private var z2 = 0f

        init {
            val safeCenter = centerHz.coerceIn(10.0, 0.45 * sampleRate)
            val w0 = 2.0 * PI * safeCenter / sampleRate.toDouble()
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val q = 1.0 / (2.0 * sinh((ln(2.0) / 2.0) * bwOctaves))
            val alpha = sinW0 / (2.0 * q)
            val a0 = 1.0 + alpha

            b0 = (alpha / a0).toFloat()
            b2 = (-alpha / a0).toFloat()
            a1 = (-2.0 * cosW0 / a0).toFloat()
            a2 = ((1.0 - alpha) / a0).toFloat()
        }

        fun reset() {
            z1 = 0f
            z2 = 0f
        }

        fun process(input: Float): Float {
            val out = b0 * input + z1
            z1 = flushDenormal(z2 - a1 * out)
            z2 = flushDenormal(b2 * input - a2 * out)
            return if (out.isFinite()) out else 0f
        }
    }

    private companion object {
        const val SILENT_DB = -120f
        const val MAX_INPUT_DB = 12f

        const val DEFAULT_BASE_FLOOR = 0.30f
        const val DEFAULT_TRIGGER_THRESHOLD = 0.45f
        const val DEFAULT_ADAPTIVE_BOOST = 0.65f
        const val DEFAULT_SAFETY_CEILING = 0.75f
        const val MIN_SAFETY_CEILING = 0.05f
        const val GLOBAL_BRICKWALL_CEILING = 0.85f

        const val LOW_BASELINE_DB = -55f
        const val MID_BASELINE_DB = -58f
        const val HIGH_BASELINE_DB = -62f
        const val EXCESS_RANGE_DB = 32f

        const val ATTACK_TAU_SEC = 0.150
        const val RELEASE_TAU_SEC = 1.500
        const val PARAM_SMOOTH_TAU_SEC = 0.010
        const val TEXTURE_XFADE_TAU_SEC = 0.004

        const val LOW_CENTER_HZ = 100.0
        const val LOW_BW_OCTAVES = 2.643856
        const val MID_CENTER_HZ = 707.10678
        const val MID_BW_OCTAVES = 3.0
        const val HIGH_CENTER_HZ = 4000.0
        const val HIGH_BW_OCTAVES = 2.0

        const val BROWN_CORNER_HZ = 24.0
        const val BROWN_RMS_SCALE = 0.82
        const val PINK_NORM_GAIN = 0.155f

        const val RAIN_HP_HZ = 650.0
        const val RAIN_DROP_TAU_SEC = 0.022
        const val RAIN_DROPS_PER_SEC = 12.0
        const val RAIN_SWELL_HZ = 0.25
        const val TWO_PI_FLOAT = (2.0 * PI).toFloat()

        const val CROSSFEED_GAIN = 0.15f
        const val DRY_CROSSFEED_NORM = 0.85f

        const val BOOST_HEADROOM = 0.85f
        const val MASTER_MIX_GAIN = 1.10f
        const val METER_SCALE = 2.8f

        const val DENORMAL_FLOOR = 1e-15f

        fun flushDenormal(value: Float): Float {
            return if (!value.isFinite() || abs(value) < DENORMAL_FLOOR) 0f else value
        }
    }
}
