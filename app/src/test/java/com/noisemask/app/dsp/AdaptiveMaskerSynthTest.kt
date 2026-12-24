package com.noisemask.app.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

class AdaptiveMaskerSynthTest {

    private fun computeRms(interleaved: ShortArray, frameCount: Int, channelOffset: Int? = null): Double {
        var sumSq = 0.0
        var count = 0
        if (channelOffset == null) {
            for (i in 0 until frameCount * 2) {
                val v = interleaved[i] / 32767.0
                sumSq += v * v
                count++
            }
        } else {
            for (f in 0 until frameCount) {
                val v = interleaved[f * 2 + channelOffset] / 32767.0
                sumSq += v * v
                count++
            }
        }
        return if (count > 0) sqrt(sumSq / count) else 0.0
    }

    private fun pearsonCorrelation(interleaved: ShortArray, frameCount: Int): Double {
        var sumL = 0.0
        var sumR = 0.0
        for (f in 0 until frameCount) {
            sumL += interleaved[f * 2].toDouble()
            sumR += interleaved[f * 2 + 1].toDouble()
        }
        val meanL = sumL / frameCount
        val meanR = sumR / frameCount

        var cov = 0.0
        var varL = 0.0
        var varR = 0.0
        for (f in 0 until frameCount) {
            val dl = interleaved[f * 2] - meanL
            val dr = interleaved[f * 2 + 1] - meanR
            cov += dl * dr
            varL += dl * dl
            varR += dr * dr
        }
        val denom = sqrt(varL * varR)
        return if (denom > 1e-12) cov / denom else 0.0
    }

    private fun measureLowMinusHighDb(synth: AdaptiveMaskerSynth, sampleRate: Int): Float {
        val frameCount = 2048
        val pcm = ShortArray(frameCount * 2)
        // Warm up filters/envelopes briefly
        repeat(4) {
            synth.renderStereoBlock(pcm, frameCount)
        }

        val analyzer = FftAnalyzer(sampleRate = sampleRate, fftSize = 2048)
        val monoFloat = FloatArray(frameCount)
        var lowDbAccum = 0.0
        var highDbAccum = 0.0
        val blocks = 12
        repeat(blocks) {
            synth.renderStereoBlock(pcm, frameCount)
            for (i in 0 until frameCount) {
                monoFloat[i] = pcm[i * 2] / 32767f
            }
            val result = analyzer.analyzeFrame(monoFloat)
            lowDbAccum += result.bands.lowDb
            highDbAccum += result.bands.highDb
        }
        return ((lowDbAccum - highDbAccum) / blocks).toFloat()
    }

    @Test
    fun quietAmbientStaysNearBaseFloor() {
        val frameCount = 2048
        val pcmLowFloor = ShortArray(frameCount * 2)
        val synthLow = AdaptiveMaskerSynth(sampleRate = 48000)
        synthLow.updateParams(
            MaskerParams(
                texture = MaskTexture.BROWN,
                baseFloor = 0.20f,
                triggerThreshold = 0.45f,
                adaptiveBoost = 0.65f,
                safetyCeiling = 0.75f
            )
        )
        synthLow.updateAmbientBands(BandLevelsDb(-90f, -90f, -90f))

        // Settle over several blocks
        repeat(8) { synthLow.renderStereoBlock(pcmLowFloor, frameCount) }
        val rmsLowFloor = computeRms(pcmLowFloor, frameCount)

        val pcmMidFloor = ShortArray(frameCount * 2)
        val synthMid = AdaptiveMaskerSynth(sampleRate = 48000)
        synthMid.updateParams(
            MaskerParams(
                texture = MaskTexture.BROWN,
                baseFloor = 0.50f,
                triggerThreshold = 0.45f,
                adaptiveBoost = 0.65f,
                safetyCeiling = 0.75f
            )
        )
        synthMid.updateAmbientBands(BandLevelsDb(-90f, -90f, -90f))
        repeat(8) { synthMid.renderStereoBlock(pcmMidFloor, frameCount) }
        val rmsMidFloor = computeRms(pcmMidFloor, frameCount)

        assertTrue("Expected audible steady output for baseFloor=0.20, got $rmsLowFloor", rmsLowFloor > 0.01)
        assertTrue(
            "Expected higher output RMS for baseFloor=0.50 ($rmsMidFloor) than 0.20 ($rmsLowFloor)",
            rmsMidFloor > rmsLowFloor * 1.8
        )
        for (s in pcmMidFloor) {
            val norm = abs(s / 32767f)
            assertTrue("Expected quiet sample < safetyCeiling (0.75f), got $norm", norm < 0.75f)
        }
    }

    @Test
    fun midAndLowSpikesBoostCorrespondingMaskerBands() {
        val frameCount = 2048
        val pcm = ShortArray(frameCount * 2)
        val synth = AdaptiveMaskerSynth(sampleRate = 48000)
        synth.updateParams(
            MaskerParams(
                texture = MaskTexture.PINK,
                baseFloor = 0.25f,
                triggerThreshold = 0.45f,
                adaptiveBoost = 0.80f,
                safetyCeiling = 0.80f
            )
        )

        synth.updateAmbientBands(BandLevelsDb(-90f, -90f, -90f))
        var quietLevels = FloatArray(3)
        repeat(10) {
            quietLevels = synth.renderStereoBlock(pcm, frameCount)
        }
        val quietRms = computeRms(pcm, frameCount)

        // Feed loud mid and low spikes (-20 dBFS), keep high quiet (-90 dBFS)
        synth.updateAmbientBands(BandLevelsDb(lowDb = -20f, midDb = -20f, highDb = -90f))
        var boostedLevels = FloatArray(3)
        // ~500 ms so asymmetric ~150 ms attack rises solidly
        repeat(12) {
            boostedLevels = synth.renderStereoBlock(pcm, frameCount)
        }
        val boostedRms = computeRms(pcm, frameCount)

        assertTrue(
            "Expected boosted RMS ($boostedRms) > quiet RMS * 1.4 (${quietRms * 1.4})",
            boostedRms > quietRms * 1.4
        )
        assertTrue(
            "Expected low band level to rise: quiet=${quietLevels[0]}, boosted=${boostedLevels[0]}",
            boostedLevels[0] > quietLevels[0] * 1.35f
        )
        assertTrue(
            "Expected mid band level to rise (Pure Isolation, no speech dip): quiet=${quietLevels[1]}, boosted=${boostedLevels[1]}",
            boostedLevels[1] > quietLevels[1] * 1.35f
        )
        assertTrue(
            "Expected quiet high band to remain near baseline: quiet=${quietLevels[2]}, boosted=${boostedLevels[2]}",
            abs(boostedLevels[2] - quietLevels[2]) < quietLevels[2] * 0.35f + 0.03f
        )
    }

    @Test
    fun sharpImpulseAboveFullScaleIsStrictlyClamped() {
        val frameCount = 2048
        val pcm = ShortArray(frameCount * 2)

        // Case 1: User safetyCeiling = 0.60f
        val synthCapped60 = AdaptiveMaskerSynth(sampleRate = 48000)
        synthCapped60.updateParams(
            MaskerParams(
                texture = MaskTexture.BROWN,
                baseFloor = 0.90f,
                triggerThreshold = 0.0f,
                adaptiveBoost = 1.0f,
                safetyCeiling = 0.60f
            )
        )
        synthCapped60.updateAmbientBands(BandLevelsDb(10f, 0f, 10f))
        repeat(10) {
            synthCapped60.renderStereoBlock(pcm, frameCount)
            for (s in pcm) {
                val norm = abs(s / 32767f)
                assertTrue("Sample exceeded 0.601f ceiling: $norm", norm <= 0.601f)
            }
        }

        // Case 2: User safetyCeiling = 1.0f -> capped globally at 0.85f brickwall
        val synthGlobal85 = AdaptiveMaskerSynth(sampleRate = 48000)
        synthGlobal85.updateParams(
            MaskerParams(
                texture = MaskTexture.PINK,
                baseFloor = 1.0f,
                triggerThreshold = 0.0f,
                adaptiveBoost = 1.0f,
                safetyCeiling = 1.0f
            )
        )
        synthGlobal85.updateAmbientBands(BandLevelsDb(10f, 10f, 0f))
        repeat(10) {
            synthGlobal85.renderStereoBlock(pcm, frameCount)
            for (s in pcm) {
                val norm = abs(s / 32767f)
                assertTrue("Sample exceeded global 0.851f brickwall: $norm", norm <= 0.851f)
            }
        }
    }

    @Test
    fun nanAmbientInputsProduceFiniteSamples() {
        val frameCount = 1024
        val pcm = ShortArray(frameCount * 2)
        val synth = AdaptiveMaskerSynth(sampleRate = 48000)
        synth.updateParams(MaskerParams(texture = MaskTexture.RAIN, baseFloor = 0.35f))
        synth.updateAmbientBands(
            BandLevelsDb(
                lowDb = Float.NaN,
                midDb = Float.NEGATIVE_INFINITY,
                highDb = Float.NaN
            )
        )

        repeat(6) {
            val levels = synth.renderStereoBlock(pcm, frameCount)
            assertEquals(3, levels.size)
            for (lvl in levels) {
                assertTrue("Expected finite meter level, got $lvl", lvl.isFinite())
                assertTrue("Expected meter level in [0f, 1f], got $lvl", lvl in 0f..1f)
            }
        }

        val rms = computeRms(pcm, frameCount)
        assertTrue("Expected finite non-zero floor RMS after NaN bands, got $rms", rms.isFinite() && rms > 0.01)
    }

    @Test
    fun stereoChannelsAreDecorrelated() {
        val frameCount = 8192
        val pcm = ShortArray(frameCount * 2)
        val synth = AdaptiveMaskerSynth(sampleRate = 48000)
        synth.updateParams(MaskerParams(texture = MaskTexture.PINK, baseFloor = 0.45f))
        synth.updateAmbientBands(BandLevelsDb(-50f, -50f, -50f))

        // Warm up
        synth.renderStereoBlock(pcm, frameCount)
        synth.renderStereoBlock(pcm, frameCount)

        val corr = pearsonCorrelation(pcm, frameCount)
        val rmsL = computeRms(pcm, frameCount, channelOffset = 0)
        val rmsR = computeRms(pcm, frameCount, channelOffset = 1)
        val imbalance = abs(rmsL - rmsR) / rmsL

        assertTrue("Expected L/R Pearson correlation < 0.6, got $corr", corr < 0.6)
        assertTrue("Expected balanced L/R RMS (< 0.25 imbalance), got $imbalance", imbalance < 0.25)
    }

    @Test
    fun texturesProduceDistinctSpectralProfiles() {
        val sampleRate = 48000

        val brownSynth = AdaptiveMaskerSynth(sampleRate = sampleRate)
        brownSynth.updateParams(MaskerParams(texture = MaskTexture.BROWN, baseFloor = 0.40f))
        brownSynth.updateAmbientBands(BandLevelsDb(-80f, -80f, -80f))
        val brownRatioDb = measureLowMinusHighDb(brownSynth, sampleRate)

        val pinkSynth = AdaptiveMaskerSynth(sampleRate = sampleRate)
        pinkSynth.updateParams(MaskerParams(texture = MaskTexture.PINK, baseFloor = 0.40f))
        pinkSynth.updateAmbientBands(BandLevelsDb(-80f, -80f, -80f))
        val pinkRatioDb = measureLowMinusHighDb(pinkSynth, sampleRate)

        val rainSynth = AdaptiveMaskerSynth(sampleRate = sampleRate)
        rainSynth.updateParams(MaskerParams(texture = MaskTexture.RAIN, baseFloor = 0.40f))
        rainSynth.updateAmbientBands(BandLevelsDb(-80f, -80f, -80f))
        val rainRatioDb = measureLowMinusHighDb(rainSynth, sampleRate)

        assertTrue(
            "Expected BROWN low-to-high dB ($brownRatioDb) > PINK ($pinkRatioDb) + 6f",
            brownRatioDb > pinkRatioDb + 6f
        )
        assertTrue(
            "Expected BROWN low-to-high dB ($brownRatioDb) > RAIN ($rainRatioDb) + 6f",
            brownRatioDb > rainRatioDb + 6f
        )
    }

    @Test
    fun supports44100HzSampleRateCleanly() {
        val frameCount = 2048
        val pcm = ShortArray(frameCount * 2)
        val synth = AdaptiveMaskerSynth(sampleRate = 44100)
        synth.updateParams(
            MaskerParams(
                texture = MaskTexture.BROWN,
                baseFloor = 0.35f,
                adaptiveBoost = 0.70f,
                safetyCeiling = 0.75f
            )
        )
        synth.updateAmbientBands(BandLevelsDb(-25f, -30f, -80f))

        var levels = FloatArray(3)
        repeat(10) {
            levels = synth.renderStereoBlock(pcm, frameCount)
        }
        val rms = computeRms(pcm, frameCount)
        assertTrue("Expected finite audible RMS at 44100 Hz, got $rms", rms.isFinite() && rms > 0.02)
        for (lvl in levels) {
            assertTrue(lvl.isFinite() && lvl in 0f..1f)
        }
        for (s in pcm) {
            assertTrue(abs(s / 32767f) <= 0.751f)
        }
    }

    @Test
    fun triggerThresholdGatesModerateAmbientAndRapidChangesStayBounded() {
        val frameCount = 1024
        val pcm = ShortArray(frameCount * 2)

        // Moderate -40 dBFS ambient: triggers boost when triggerThreshold=0.10f, stays gated when triggerThreshold=0.95f
        val lowThreshSynth = AdaptiveMaskerSynth(sampleRate = 48000)
        lowThreshSynth.updateParams(
            MaskerParams(
                texture = MaskTexture.PINK,
                baseFloor = 0.25f,
                triggerThreshold = 0.10f,
                adaptiveBoost = 0.80f,
                safetyCeiling = 0.80f
            )
        )
        lowThreshSynth.updateAmbientBands(BandLevelsDb(-40f, -40f, -40f))
        repeat(15) { lowThreshSynth.renderStereoBlock(pcm, frameCount) }
        val boostedRms = computeRms(pcm, frameCount)

        val highThreshSynth = AdaptiveMaskerSynth(sampleRate = 48000)
        highThreshSynth.updateParams(
            MaskerParams(
                texture = MaskTexture.PINK,
                baseFloor = 0.25f,
                triggerThreshold = 0.95f,
                adaptiveBoost = 0.80f,
                safetyCeiling = 0.80f
            )
        )
        highThreshSynth.updateAmbientBands(BandLevelsDb(-40f, -40f, -40f))
        repeat(15) { highThreshSynth.renderStereoBlock(pcm, frameCount) }
        val gatedRms = computeRms(pcm, frameCount)

        assertTrue(
            "Expected low triggerThreshold RMS ($boostedRms) > high triggerThreshold RMS ($gatedRms) * 1.3",
            boostedRms > gatedRms * 1.3
        )

        // Rapidly switch textures and drop safetyCeiling mid-stream: must stay bounded and finite immediately
        val textures = listOf(MaskTexture.BROWN, MaskTexture.PINK, MaskTexture.RAIN)
        for (i in 0 until 6) {
            lowThreshSynth.updateParams(
                MaskerParams(
                    texture = textures[i % textures.size],
                    baseFloor = if (i % 2 == 0) 0.9f else 0.1f,
                    triggerThreshold = 0.2f,
                    adaptiveBoost = 1.0f,
                    safetyCeiling = 0.50f
                )
            )
            val levels = lowThreshSynth.renderStereoBlock(pcm, frameCount)
            for (lvl in levels) {
                assertTrue(lvl.isFinite() && lvl in 0f..1f)
            }
            for (s in pcm) {
                assertTrue("Sample exceeded dropped 0.501f ceiling", abs(s / 32767f) <= 0.501f)
            }
        }
    }
}
