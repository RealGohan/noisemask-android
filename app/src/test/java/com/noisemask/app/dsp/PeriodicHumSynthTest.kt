package com.noisemask.app.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

class PeriodicHumSynthTest {

    private fun extractLeftNormalized(interleaved: ShortArray, frameCount: Int): FloatArray {
        return FloatArray(frameCount) { i -> interleaved[i * 2] / 32767f }
    }

    private fun computeSingleTonePhasor(
        samples: FloatArray,
        sampleRate: Int,
        freqHz: Double
    ): Pair<Double, Double> {
        var re = 0.0
        var im = 0.0
        val omega = 2.0 * PI * freqHz / sampleRate.toDouble()
        for (n in samples.indices) {
            val angle = omega * n
            re += samples[n] * cos(angle)
            im += samples[n] * sin(angle)
        }
        val scale = 2.0 / samples.size.toDouble()
        return (re * scale) to (im * scale)
    }

    @Test
    fun generatesExactTargetFrequency() {
        val sampleRate = 48000
        val fftSize = 2048
        val hopSize = fftSize / 2
        val totalFrames = (1.6f * sampleRate).toInt()

        val synth = PeriodicHumSynth(sampleRate = sampleRate)
        synth.updateParams(
            HumParams(
                targetFreqHz = 60.3f,
                phaseDegrees = 0f,
                cancelGain = 0.5f,
                includeSecondHarmonic = false
            )
        )

        val pcm = ShortArray(totalFrames * 2)
        synth.renderStereoBlock(pcm, totalFrames)
        val mono = extractLeftNormalized(pcm, totalFrames)

        val analyzer = FftAnalyzer(sampleRate = sampleRate, fftSize = fftSize)
        val window = FloatArray(fftSize)
        var lastResult: AnalysisResult? = null
        var offset = 0
        while (offset + fftSize <= totalFrames) {
            mono.copyInto(window, startIndex = offset, endIndex = offset + fftSize)
            lastResult = analyzer.analyzeFrame(window)
            offset += hopSize
        }

        val drone = lastResult?.drone
        assertNotNull("Expected steady drone peak for 60.3 Hz hum synth", drone)
        assertTrue(
            "Expected FFT peak within 0.35 Hz of 60.3 Hz, got ${drone!!.frequencyHz}",
            abs(drone.frequencyHz - 60.3f) <= 0.35f
        )
    }

    @Test
    fun phase180CancelsPhase0Wave() {
        val sampleRate = 48000
        val frameCount = 4800

        val synth0 = PeriodicHumSynth(sampleRate = sampleRate)
        synth0.updateParams(
            HumParams(
                targetFreqHz = 60.0f,
                phaseDegrees = 0.0f,
                cancelGain = 0.6f,
                includeSecondHarmonic = false
            )
        )

        val synth180 = PeriodicHumSynth(sampleRate = sampleRate)
        synth180.updateParams(
            HumParams(
                targetFreqHz = 60.0f,
                phaseDegrees = 180.0f,
                cancelGain = 0.6f,
                includeSecondHarmonic = false
            )
        )

        val pcm0 = ShortArray(frameCount * 2)
        val pcm180 = ShortArray(frameCount * 2)
        synth0.renderStereoBlock(pcm0, frameCount)
        synth180.renderStereoBlock(pcm180, frameCount)

        var sumSqResidual = 0.0
        for (i in 0 until frameCount) {
            val s0 = pcm0[i * 2] / 32767.0
            val s180 = pcm180[i * 2] / 32767.0
            val diffSum = s0 + s180
            sumSqResidual += diffSum * diffSum
        }
        val residualRms = sqrt(sumSqResidual / frameCount).toFloat()
        assertTrue(
            "Expected residual RMS < 0.002f when summing 0° and 180° waves, got $residualRms",
            residualRms < 0.002f
        )
    }

    @Test
    fun secondHarmonicAdds2fAt035RatioAndDoublePhase() {
        val sampleRate = 48000
        // 0.1s = 4800 samples: exact integer cycles for both 60 Hz (6) and 120 Hz (12)
        val frameCount = 4800

        val synth = PeriodicHumSynth(sampleRate = sampleRate)
        synth.updateParams(
            HumParams(
                targetFreqHz = 60.0f,
                phaseDegrees = 180.0f,
                cancelGain = 0.8f,
                includeSecondHarmonic = true
            )
        )

        val pcm = ShortArray(frameCount * 2)
        synth.renderStereoBlock(pcm, frameCount)
        val mono = extractLeftNormalized(pcm, frameCount)

        val (re1, im1) = computeSingleTonePhasor(mono, sampleRate, 60.0)
        val (re2, im2) = computeSingleTonePhasor(mono, sampleRate, 120.0)

        val mag1 = hypot(re1, im1)
        val mag2 = hypot(re2, im2)
        val ratio = (mag2 / mag1).toFloat()
        assertEquals("Expected 120 Hz / 60 Hz amplitude ratio of 0.35f", 0.35f, ratio, 0.005f)

        // For waveform A*sin(wt + phi1) + B*sin(2wt + phi2):
        // cos(phi) = im / mag, sin(phi) = re / mag (because sin(wt + phi) = sin(phi)cos(wt) + cos(phi)sin(wt))
        // At phaseDegrees = 180°, phi1 = 180° (negative sin) while 2*180° = 360° ≡ 0° (positive sin).
        val phase2Rad = atan2(re2, im2)
        val ref2PhaseAngle = 2.0 * PI // 2 * 180°
        val phaseError = atan2(sin(phase2Rad - ref2PhaseAngle), cos(phase2Rad - ref2PhaseAngle))
        assertTrue(
            "Expected 2f phase aligned with 2 * 180° (error < 0.02 rad), got $phaseError",
            abs(phaseError) < 0.02
        )

        // Also check non-trivial phase (45° -> 2f at 90°) to verify 2x scaling
        val synth45 = PeriodicHumSynth(sampleRate = sampleRate)
        synth45.updateParams(
            HumParams(
                targetFreqHz = 60.0f,
                phaseDegrees = 45.0f,
                cancelGain = 0.8f,
                includeSecondHarmonic = true
            )
        )
        synth45.renderStereoBlock(pcm, frameCount)
        val mono45 = extractLeftNormalized(pcm, frameCount)
        val (re45_2, im45_2) = computeSingleTonePhasor(mono45, sampleRate, 120.0)
        val phase45_2Rad = atan2(re45_2, im45_2)
        val expected90Rad = 2.0 * (45.0 * PI / 180.0)
        val phaseError45 = atan2(sin(phase45_2Rad - expected90Rad), cos(phase45_2Rad - expected90Rad))
        assertTrue(
            "Expected 2f phase aligned with 2 * 45° (error < 0.02 rad), got $phaseError45",
            abs(phaseError45) < 0.02
        )
    }

    @Test
    fun outputNeverExceedsHard035AmplitudeCap() {
        val sampleRate = 48000
        val frameCount = 4800
        val synth = PeriodicHumSynth(sampleRate = sampleRate)
        val pcm = ShortArray(frameCount * 2)

        for (include2f in listOf(false, true)) {
            synth.reset()
            synth.updateParams(
                HumParams(
                    targetFreqHz = 60.0f,
                    phaseDegrees = 0.0f,
                    cancelGain = 1.0f,
                    includeSecondHarmonic = include2f
                )
            )
            synth.renderStereoBlock(pcm, frameCount)
            for (i in 0 until frameCount * 2) {
                val normalized = abs(pcm[i] / 32767f)
                assertTrue(
                    "Sample exceeded 0.351f hard cap (includeSecondHarmonic=$include2f): $normalized",
                    normalized <= 0.351f
                )
            }
        }
    }

    @Test
    fun smoothParamChangesAvoidStepDiscontinuities() {
        val sampleRate = 48000
        val blockFrames = 1024
        val synth = PeriodicHumSynth(sampleRate = sampleRate)
        synth.updateParams(
            HumParams(
                targetFreqHz = 60.0f,
                phaseDegrees = 0.0f,
                cancelGain = 0.8f,
                includeSecondHarmonic = false
            )
        )

        val pcm = ShortArray(blockFrames * 2)
        synth.renderStereoBlock(pcm, blockFrames)
        var prevSample = pcm[(blockFrames - 1) * 2] / 32767f
        var maxDelta = 0f

        synth.updateParams(
            HumParams(
                targetFreqHz = 110.0f,
                phaseDegrees = 180.0f,
                cancelGain = 0.8f,
                includeSecondHarmonic = true
            )
        )

        repeat(4) {
            synth.renderStereoBlock(pcm, blockFrames)
            for (i in 0 until blockFrames) {
                val current = pcm[i * 2] / 32767f
                val delta = abs(current - prevSample)
                if (delta > maxDelta) {
                    maxDelta = delta
                }
                prevSample = current
            }
        }

        assertTrue(
            "Expected smooth sample-to-sample transition (maxDelta < 0.05f), got $maxDelta",
            maxDelta < 0.05f
        )
    }

    @Test
    fun phaseSmoothingTakesShortestPathAcrossZeroAnd360() {
        val sampleRate = 48000
        val blockFrames = 1024
        val synth = PeriodicHumSynth(sampleRate = sampleRate)
        synth.updateParams(
            HumParams(
                targetFreqHz = 60.0f,
                phaseDegrees = 355.0f,
                cancelGain = 1.0f,
                includeSecondHarmonic = false
            )
        )

        val pcm = ShortArray(blockFrames * 2)
        synth.renderStereoBlock(pcm, blockFrames)
        var prevSample = pcm[(blockFrames - 1) * 2] / 32767f
        var maxDelta = 0f

        synth.updateParams(
            HumParams(
                targetFreqHz = 60.0f,
                phaseDegrees = 5.0f,
                cancelGain = 1.0f,
                includeSecondHarmonic = false
            )
        )

        repeat(4) {
            synth.renderStereoBlock(pcm, blockFrames)
            for (i in 0 until blockFrames) {
                val current = pcm[i * 2] / 32767f
                val delta = abs(current - prevSample)
                if (delta > maxDelta) {
                    maxDelta = delta
                }
                prevSample = current
            }
        }

        // 10° wrap across 355° -> 5° at 0.35 peak should have tiny sample-to-sample delta (< 0.005f),
        // whereas wrapping backwards by -350° would jump rapidly.
        assertTrue(
            "Expected tiny shortest-path delta across 355° -> 5° (< 0.01f), got $maxDelta",
            maxDelta < 0.01f
        )
    }

    @Test
    fun sanitizesNonFiniteParametersAndEnforcesMinimumSampleRate() {
        var threw = false
        try {
            PeriodicHumSynth(sampleRate = 7999)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected IllegalArgumentException for sampleRate < 8000", threw)

        val synth = PeriodicHumSynth(sampleRate = 48000)
        synth.updateParams(
            HumParams(
                targetFreqHz = Float.NaN,
                phaseDegrees = Float.POSITIVE_INFINITY,
                cancelGain = Float.NEGATIVE_INFINITY,
                includeSecondHarmonic = true
            )
        )

        val frameCount = 512
        val pcm = ShortArray(frameCount * 2)
        synth.renderStereoBlock(pcm, frameCount)

        for (i in 0 until frameCount) {
            val left = pcm[i * 2]
            val right = pcm[i * 2 + 1]
            assertEquals("Expected stereo L/R symmetry", left, right)
            assertTrue(abs(left / 32767f) <= 0.351f)
        }
    }

    @Test
    fun resetRestoresDeterministicInitialPhaseAndSafetyOnTinyBuffers() {
        val synth = PeriodicHumSynth(sampleRate = 48000)
        synth.updateParams(
            HumParams(
                targetFreqHz = 60.0f,
                phaseDegrees = 90.0f,
                cancelGain = 0.5f,
                includeSecondHarmonic = false
            )
        )

        val first = ShortArray(512 * 2)
        synth.renderStereoBlock(first, 512)

        // Advance phase
        val advance = ShortArray(512 * 2)
        synth.renderStereoBlock(advance, 512)

        synth.reset()
        val afterReset = ShortArray(512 * 2)
        synth.renderStereoBlock(afterReset, 512)

        for (i in first.indices) {
            assertEquals("Sample $i should match after reset", first[i], afterReset[i])
        }

        // Tiny / zero buffer calls should be safe no-ops
        val tiny = ShortArray(1)
        synth.renderStereoBlock(tiny, 1)
        synth.renderStereoBlock(afterReset, 0)
        synth.renderStereoBlock(afterReset, -4)
    }
}
