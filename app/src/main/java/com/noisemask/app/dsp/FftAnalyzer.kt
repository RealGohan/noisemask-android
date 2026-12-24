package com.noisemask.app.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class BandLevelsDb(
    val lowDb: Float,
    val midDb: Float,
    val highDb: Float
)

data class DroneDetection(
    val frequencyHz: Float,
    val magnitudeDb: Float,
    val isSteady: Boolean
)

data class AnalysisResult(
    val bands: BandLevelsDb,
    val drone: DroneDetection?
)

class FftAnalyzer(
    val sampleRate: Int = 48000,
    val fftSize: Int = 2048
) {
    private val halfSize = fftSize / 2
    private val binHz = sampleRate.toDouble() / fftSize.toDouble()

    private val hannWindow = FloatArray(fftSize)
    private val windowEnergy: Double
    private val bitReversed = IntArray(fftSize)
    private val cosTable = DoubleArray(halfSize)
    private val sinTable = DoubleArray(halfSize)

    private val real = DoubleArray(fftSize)
    private val imag = DoubleArray(fftSize)
    private val binPower = DoubleArray(halfSize)
    private val binDb = FloatArray(halfSize)

    private val lowMinBin: Int
    private val lowMaxBin: Int
    private val midMinBin: Int
    private val midMaxBin: Int
    private val highMinBin: Int
    private val highMaxBin: Int
    private val droneMinBin: Int
    private val droneMaxBin: Int

    private val lowBandScratch: FloatArray

    private val historyCapacity: Int
    private val minSteadyFrames: Int
    private val historyFreqHz: FloatArray
    private val historyProminent: BooleanArray
    private var historyIndex = 0
    private var historyCount = 0

    init {
        require(sampleRate > 0) { "sampleRate must be positive, got $sampleRate" }
        require(fftSize >= 64 && (fftSize and (fftSize - 1)) == 0) {
            "fftSize must be a power of 2 >= 64, got $fftSize"
        }

        var energySum = 0.0
        for (i in 0 until fftSize) {
            val w = 0.5 * (1.0 - cos(2.0 * PI * i / fftSize))
            hannWindow[i] = w.toFloat()
            energySum += w * w
        }
        windowEnergy = energySum

        val bits = Integer.numberOfTrailingZeros(fftSize)
        for (i in 0 until fftSize) {
            var x = i
            var rev = 0
            for (b in 0 until bits) {
                rev = (rev shl 1) or (x and 1)
                x = x ushr 1
            }
            bitReversed[i] = rev
        }

        for (i in 0 until halfSize) {
            val angle = -2.0 * PI * i / fftSize
            cosTable[i] = cos(angle)
            sinTable[i] = sin(angle)
        }

        lowMinBin = ceil(LOW_BAND_MIN_HZ / binHz).toInt().coerceIn(1, halfSize - 1)
        lowMaxBin = floor(LOW_BAND_MAX_HZ / binHz).toInt().coerceIn(lowMinBin, halfSize - 1)
        midMinBin = (lowMaxBin + 1).coerceIn(1, halfSize - 1)
        midMaxBin = floor(MID_BAND_MAX_HZ / binHz).toInt().coerceIn(midMinBin, halfSize - 1)
        highMinBin = (midMaxBin + 1).coerceIn(1, halfSize - 1)
        highMaxBin = floor(HIGH_BAND_MAX_HZ / binHz).toInt().coerceIn(highMinBin, halfSize - 1)

        droneMinBin = floor(DRONE_MIN_HZ / binHz).toInt().coerceIn(1, halfSize - 2)
        droneMaxBin = ceil(DRONE_MAX_HZ / binHz).toInt().coerceIn(droneMinBin, halfSize - 2)

        lowBandScratch = FloatArray(lowMaxBin - lowMinBin + 1)

        val hopRateHz = sampleRate.toDouble() / (fftSize * 0.5)
        historyCapacity = (STEADY_WINDOW_SECONDS * hopRateHz).roundToInt().coerceAtLeast(16)
        minSteadyFrames = (historyCapacity * STEADY_RATIO_THRESHOLD).roundToInt().coerceAtLeast(8)
        historyFreqHz = FloatArray(historyCapacity)
        historyProminent = BooleanArray(historyCapacity)
    }

    fun analyzeFrame(samples: FloatArray): AnalysisResult {
        val copyLen = minOf(samples.size, fftSize)
        for (i in 0 until copyLen) {
            val raw = samples[i]
            val clean = if (raw.isFinite()) raw else 0f
            real[i] = clean.toDouble() * hannWindow[i]
            imag[i] = 0.0
        }
        for (i in copyLen until fftSize) {
            real[i] = 0.0
            imag[i] = 0.0
        }

        performRadix2Fft()
        computeSpectrum()

        val bands = BandLevelsDb(
            lowDb = computeBandDb(lowMinBin, lowMaxBin),
            midDb = computeBandDb(midMinBin, midMaxBin),
            highDb = computeBandDb(highMinBin, highMaxBin)
        )

        val drone = detectDrone()
        return AnalysisResult(bands = bands, drone = drone)
    }

    fun reset() {
        historyIndex = 0
        historyCount = 0
        historyFreqHz.fill(0f)
        historyProminent.fill(false)
    }

    private fun performRadix2Fft() {
        for (i in 0 until fftSize) {
            val j = bitReversed[i]
            if (i < j) {
                val tmpR = real[i]
                real[i] = real[j]
                real[j] = tmpR
            }
        }

        var size = 2
        while (size <= fftSize) {
            val half = size ushr 1
            val tableStep = fftSize / size
            var start = 0
            while (start < fftSize) {
                var k = 0
                for (i in start until start + half) {
                    val cosVal = cosTable[k]
                    val sinVal = sinTable[k]
                    val match = i + half
                    val tReal = real[match] * cosVal - imag[match] * sinVal
                    val tImag = real[match] * sinVal + imag[match] * cosVal

                    real[match] = real[i] - tReal
                    imag[match] = imag[i] - tImag
                    real[i] = real[i] + tReal
                    imag[i] = imag[i] + tImag
                    k += tableStep
                }
                start += size
            }
            size = size shl 1
        }
    }

    private fun computeSpectrum() {
        val dcScale = 1.0 / (fftSize.toDouble() * windowEnergy)
        val oneSidedScale = 2.0 * dcScale

        val dcMagSq = real[0] * real[0] + imag[0] * imag[0]
        binPower[0] = dcMagSq * dcScale
        binDb[0] = toDbFs(sqrt(binPower[0]).toFloat())

        for (k in 1 until halfSize) {
            val magSq = real[k] * real[k] + imag[k] * imag[k]
            val power = magSq * oneSidedScale
            binPower[k] = power
            binDb[k] = toDbFs(sqrt(power).toFloat())
        }
    }

    private fun computeBandDb(minBin: Int, maxBin: Int): Float {
        var powerSum = 0.0
        for (k in minBin..maxBin) {
            powerSum += binPower[k]
        }
        val rms = sqrt(powerSum).toFloat()
        return toDbFs(rms)
    }

    private fun detectDrone(): DroneDetection? {
        val medianLowDb = computeLowBandMedianDb()

        var peakBin = -1
        var peakDb = FLOOR_DB
        var peakFreqHz = 0f
        for (k in droneMinBin..droneMaxBin) {
            val db = binDb[k]
            if (db > peakDb && db >= binDb[k - 1] && db >= binDb[k + 1]) {
                val yLeft = binDb[k - 1]
                val yRight = binDb[k + 1]
                val denom = yLeft - 2f * db + yRight
                val delta = if (denom < -1e-6f) {
                    (0.5f * (yLeft - yRight) / denom).coerceIn(-0.5f, 0.5f)
                } else {
                    0f
                }
                val candidateFreqHz = ((k + delta) * binHz).toFloat()
                if (candidateFreqHz.isFinite() &&
                    candidateFreqHz >= DRONE_MIN_HZ &&
                    candidateFreqHz <= DRONE_MAX_HZ
                ) {
                    peakDb = db
                    peakBin = k
                    peakFreqHz = candidateFreqHz
                }
            }
        }

        if (peakBin < 0 || peakDb <= SILENCE_THRESHOLD_DB || (peakDb - medianLowDb) < DRONE_PROMINENCE_DB) {
            recordHistory(freqHz = 0f, isProminent = false)
            return null
        }

        recordHistory(freqHz = peakFreqHz, isProminent = true)
        val isSteady = evaluateSteadiness(peakFreqHz)
        return DroneDetection(
            frequencyHz = peakFreqHz,
            magnitudeDb = peakDb,
            isSteady = isSteady
        )
    }

    private fun computeLowBandMedianDb(): Float {
        val count = lowMaxBin - lowMinBin + 1
        for (i in 0 until count) {
            lowBandScratch[i] = binDb[lowMinBin + i]
        }
        // In-place insertion sort on small preallocated array (~9 bins) avoids GC allocations.
        for (i in 1 until count) {
            val key = lowBandScratch[i]
            var j = i - 1
            while (j >= 0 && lowBandScratch[j] > key) {
                lowBandScratch[j + 1] = lowBandScratch[j]
                j--
            }
            lowBandScratch[j + 1] = key
        }
        return if (count % 2 == 1) {
            lowBandScratch[count / 2]
        } else {
            0.5f * (lowBandScratch[count / 2 - 1] + lowBandScratch[count / 2])
        }
    }

    private fun recordHistory(freqHz: Float, isProminent: Boolean) {
        historyFreqHz[historyIndex] = freqHz
        historyProminent[historyIndex] = isProminent
        historyIndex = (historyIndex + 1) % historyCapacity
        if (historyCount < historyCapacity) {
            historyCount++
        }
    }

    private fun evaluateSteadiness(referenceFreqHz: Float): Boolean {
        if (historyCount < minSteadyFrames) return false
        var matching = 0
        for (i in 0 until historyCount) {
            if (historyProminent[i] && abs(historyFreqHz[i] - referenceFreqHz) <= STEADY_FREQ_TOLERANCE_HZ) {
                matching++
            }
        }
        return matching.toFloat() / historyCount.toFloat() >= STEADY_RATIO_THRESHOLD
    }

    private fun toDbFs(rms: Float): Float {
        val clampedRms = if (rms.isFinite()) max(rms, RMS_FLOOR) else RMS_FLOOR
        val db = 20f * log10(clampedRms)
        return if (db.isFinite()) db.coerceAtLeast(FLOOR_DB) else FLOOR_DB
    }

    private companion object {
        const val RMS_FLOOR = 1e-6f
        const val FLOOR_DB = -120f
        const val SILENCE_THRESHOLD_DB = -105f

        const val LOW_BAND_MIN_HZ = 40.0
        const val LOW_BAND_MAX_HZ = 250.0
        const val MID_BAND_MAX_HZ = 2000.0
        const val HIGH_BAND_MAX_HZ = 8000.0

        const val DRONE_MIN_HZ = 40.0
        const val DRONE_MAX_HZ = 220.0
        const val DRONE_PROMINENCE_DB = 10f

        const val STEADY_WINDOW_SECONDS = 1.5
        const val STEADY_FREQ_TOLERANCE_HZ = 1.0f
        const val STEADY_RATIO_THRESHOLD = 0.75f
    }
}
