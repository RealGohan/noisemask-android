package com.noisemask.app.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class FftAnalyzerTest {

    private fun generateSineFrame(
        freqHz: Float,
        sampleRate: Int = 48000,
        frameSize: Int = 2048,
        amplitude: Float = 0.5f,
        startSampleIndex: Long = 0L
    ): FloatArray {
        val out = FloatArray(frameSize)
        val twoPiF = 2.0 * PI * freqHz / sampleRate.toDouble()
        for (i in 0 until frameSize) {
            out[i] = (amplitude * sin(twoPiF * (startSampleIndex + i))).toFloat()
        }
        return out
    }

    @Test
    fun silenceInputReturnsSafeFloorWithoutNaN() {
        val analyzer = FftAnalyzer()
        val result = analyzer.analyzeFrame(FloatArray(2048))

        assertTrue(result.bands.lowDb.isFinite())
        assertTrue(result.bands.midDb.isFinite())
        assertTrue(result.bands.highDb.isFinite())
        assertTrue("Expected lowDb <= -100f, got ${result.bands.lowDb}", result.bands.lowDb <= -100f)
        assertTrue("Expected midDb <= -100f, got ${result.bands.midDb}", result.bands.midDb <= -100f)
        assertTrue("Expected highDb <= -100f, got ${result.bands.highDb}", result.bands.highDb <= -100f)
        assertNull(result.drone)
    }

    @Test
    fun bandSeparationRoutesLowMidHighTones() {
        val analyzer = FftAnalyzer()

        val lowResult = analyzer.analyzeFrame(generateSineFrame(freqHz = 120f))
        assertTrue(
            "Expected lowDb (${lowResult.bands.lowDb}) > midDb + 20f (${lowResult.bands.midDb + 20f})",
            lowResult.bands.lowDb > lowResult.bands.midDb + 20f
        )
        assertTrue(
            "Expected lowDb (${lowResult.bands.lowDb}) > highDb + 20f (${lowResult.bands.highDb + 20f})",
            lowResult.bands.lowDb > lowResult.bands.highDb + 20f
        )

        analyzer.reset()
        val midResult = analyzer.analyzeFrame(generateSineFrame(freqHz = 1000f))
        assertTrue(
            "Expected midDb (${midResult.bands.midDb}) > lowDb + 20f (${midResult.bands.lowDb + 20f})",
            midResult.bands.midDb > midResult.bands.lowDb + 20f
        )
        assertTrue(
            "Expected midDb (${midResult.bands.midDb}) > highDb + 20f (${midResult.bands.highDb + 20f})",
            midResult.bands.midDb > midResult.bands.highDb + 20f
        )

        analyzer.reset()
        val highResult = analyzer.analyzeFrame(generateSineFrame(freqHz = 4500f))
        assertTrue(
            "Expected highDb (${highResult.bands.highDb}) > lowDb + 20f (${highResult.bands.lowDb + 20f})",
            highResult.bands.highDb > highResult.bands.lowDb + 20f
        )
        assertTrue(
            "Expected highDb (${highResult.bands.highDb}) > midDb + 20f (${highResult.bands.midDb + 20f})",
            highResult.bands.highDb > highResult.bands.midDb + 20f
        )
    }

    @Test
    fun parabolicInterpolationResolvesSubBinDroneFrequency() {
        val sampleRate = 48000
        val fftSize = 2048
        val hopSize = fftSize / 2
        val totalSamples = (1.6f * sampleRate).toInt()
        val analyzer = FftAnalyzer(sampleRate = sampleRate, fftSize = fftSize)

        var lastResult: AnalysisResult? = null
        var sampleIndex = 0L
        while (sampleIndex + fftSize <= totalSamples) {
            val frame = generateSineFrame(
                freqHz = 60.3f,
                sampleRate = sampleRate,
                frameSize = fftSize,
                amplitude = 0.25f,
                startSampleIndex = sampleIndex
            )
            lastResult = analyzer.analyzeFrame(frame)
            sampleIndex += hopSize
        }

        val drone = lastResult?.drone
        assertNotNull("Expected drone detection for steady 60.3 Hz tone", drone)
        assertTrue(
            "Expected frequencyHz within 0.35 Hz of 60.3f, got ${drone!!.frequencyHz}",
            abs(drone.frequencyHz - 60.3f) < 0.35f
        )
        assertTrue("Expected drone.isSteady == true", drone.isSteady)
    }

    @Test
    fun sweepingChirpToneIsNotMarkedSteady() {
        val sampleRate = 48000
        val fftSize = 2048
        val hopSize = fftSize / 2
        val frameCount = 75
        val analyzer = FftAnalyzer(sampleRate = sampleRate, fftSize = fftSize)

        var lastResult: AnalysisResult? = null
        for (i in 0 until frameCount) {
            val t = i.toFloat() / (frameCount - 1)
            val freqHz = 50f + t * (140f - 50f)
            val frame = generateSineFrame(
                freqHz = freqHz,
                sampleRate = sampleRate,
                frameSize = fftSize,
                amplitude = 0.25f,
                startSampleIndex = i.toLong() * hopSize
            )
            lastResult = analyzer.analyzeFrame(frame)
        }

        val drone = lastResult?.drone
        assertNotNull("Expected peak detection on final chirp frame", drone)
        assertFalse("Expected sweeping chirp tone to have isSteady == false", drone!!.isSteady)
    }

    @Test
    fun worksAccuratelyAt44100HzSampleRate() {
        val sampleRate = 44100
        val fftSize = 2048
        val hopSize = fftSize / 2
        val totalSamples = (1.6f * sampleRate).toInt()
        val analyzer = FftAnalyzer(sampleRate = sampleRate, fftSize = fftSize)

        var lastResult: AnalysisResult? = null
        var sampleIndex = 0L
        while (sampleIndex + fftSize <= totalSamples) {
            val frame = generateSineFrame(
                freqHz = 60.3f,
                sampleRate = sampleRate,
                frameSize = fftSize,
                amplitude = 0.25f,
                startSampleIndex = sampleIndex
            )
            lastResult = analyzer.analyzeFrame(frame)
            sampleIndex += hopSize
        }

        val drone = lastResult?.drone
        assertNotNull(drone)
        assertTrue(
            "Expected frequencyHz within 0.35 Hz of 60.3f at 44100 Hz, got ${drone!!.frequencyHz}",
            abs(drone.frequencyHz - 60.3f) < 0.35f
        )
        assertTrue(drone.isSteady)

        analyzer.reset()
        val highResult = analyzer.analyzeFrame(generateSineFrame(freqHz = 4500f, sampleRate = sampleRate))
        assertTrue(highResult.bands.highDb > highResult.bands.midDb + 20f)
    }

    @Test
    fun handlesNonFiniteAndMismatchedFrameSizesSafely() {
        val analyzer = FftAnalyzer()

        val dirty = FloatArray(512) { Float.NaN }
        dirty[0] = Float.POSITIVE_INFINITY
        dirty[1] = Float.NEGATIVE_INFINITY
        val dirtyResult = analyzer.analyzeFrame(dirty)

        assertTrue(dirtyResult.bands.lowDb.isFinite())
        assertTrue(dirtyResult.bands.midDb.isFinite())
        assertTrue(dirtyResult.bands.highDb.isFinite())
        assertEquals(-120f, dirtyResult.bands.lowDb, 0.01f)
        assertNull(dirtyResult.drone)

        val oversized = FloatArray(4096) { i ->
            (0.4f * sin(2.0 * PI * 1000.0 * i / 48000.0)).toFloat()
        }
        val oversizedResult = analyzer.analyzeFrame(oversized)
        assertTrue(oversizedResult.bands.midDb > oversizedResult.bands.lowDb + 20f)
    }

    @Test
    fun resetClearsSteadinessHistory() {
        val sampleRate = 48000
        val fftSize = 2048
        val hopSize = fftSize / 2
        val analyzer = FftAnalyzer(sampleRate = sampleRate, fftSize = fftSize)

        for (i in 0 until 75) {
            analyzer.analyzeFrame(
                generateSineFrame(
                    freqHz = 60.3f,
                    sampleRate = sampleRate,
                    frameSize = fftSize,
                    amplitude = 0.25f,
                    startSampleIndex = i.toLong() * hopSize
                )
            )
        }

        analyzer.reset()
        val firstAfterReset = analyzer.analyzeFrame(
            generateSineFrame(freqHz = 60.3f, sampleRate = sampleRate, frameSize = fftSize, amplitude = 0.25f)
        )
        assertNotNull(firstAfterReset.drone)
        assertFalse("Expected isSteady == false immediately after reset()", firstAfterReset.drone!!.isSteady)
    }

    @Test
    fun louderOutOfBandSubBassInterfererDoesNotMaskSteadyDrone() {
        val sampleRate = 48000
        val fftSize = 2048
        val hopSize = fftSize / 2
        val totalSamples = (1.6f * sampleRate).toInt()
        val analyzer = FftAnalyzer(sampleRate = sampleRate, fftSize = fftSize)

        var lastResult: AnalysisResult? = null
        var sampleIndex = 0L
        while (sampleIndex + fftSize <= totalSamples) {
            val droneFrame = generateSineFrame(
                freqHz = 100.3f,
                sampleRate = sampleRate,
                frameSize = fftSize,
                amplitude = 0.25f,
                startSampleIndex = sampleIndex
            )
            val interfererFrame = generateSineFrame(
                freqHz = 25.0f,
                sampleRate = sampleRate,
                frameSize = fftSize,
                amplitude = 0.45f,
                startSampleIndex = sampleIndex
            )
            for (i in 0 until fftSize) {
                droneFrame[i] += interfererFrame[i]
            }
            lastResult = analyzer.analyzeFrame(droneFrame)
            sampleIndex += hopSize
        }

        val drone = lastResult?.drone
        assertNotNull("Expected 100.3 Hz drone not to be masked by 25 Hz interferer", drone)
        assertTrue(
            "Expected frequencyHz within 0.35 Hz of 100.3f, got ${drone!!.frequencyHz}",
            abs(drone.frequencyHz - 100.3f) < 0.35f
        )
        assertTrue("Expected drone.isSteady == true", drone.isSteady)
    }

    @Test
    fun louderOutOfBandUpperInterfererDoesNotMaskSteadyDrone() {
        val sampleRate = 48000
        val fftSize = 2048
        val hopSize = fftSize / 2
        val totalSamples = (1.6f * sampleRate).toInt()
        val analyzer = FftAnalyzer(sampleRate = sampleRate, fftSize = fftSize)

        var lastResult: AnalysisResult? = null
        var sampleIndex = 0L
        while (sampleIndex + fftSize <= totalSamples) {
            val droneFrame = generateSineFrame(
                freqHz = 60.3f,
                sampleRate = sampleRate,
                frameSize = fftSize,
                amplitude = 0.25f,
                startSampleIndex = sampleIndex
            )
            val interfererFrame = generateSineFrame(
                freqHz = 235.0f,
                sampleRate = sampleRate,
                frameSize = fftSize,
                amplitude = 0.50f,
                startSampleIndex = sampleIndex
            )
            for (i in 0 until fftSize) {
                droneFrame[i] += interfererFrame[i]
            }
            lastResult = analyzer.analyzeFrame(droneFrame)
            sampleIndex += hopSize
        }

        val drone = lastResult?.drone
        assertNotNull("Expected 60.3 Hz drone not to be masked by 235 Hz interferer", drone)
        assertTrue(
            "Expected frequencyHz within 0.35 Hz of 60.3f, got ${drone!!.frequencyHz}",
            abs(drone.frequencyHz - 60.3f) < 0.35f
        )
        assertTrue("Expected drone.isSteady == true", drone.isSteady)
    }
}
