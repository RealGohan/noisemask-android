package com.noisemask.app.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.core.content.ContextCompat
import com.noisemask.app.dsp.AdaptiveMaskerSynth
import com.noisemask.app.dsp.BandLevelsDb
import com.noisemask.app.dsp.DroneDetection
import com.noisemask.app.dsp.FftAnalyzer
import com.noisemask.app.dsp.HumParams
import com.noisemask.app.dsp.MaskerParams
import com.noisemask.app.dsp.PeriodicHumSynth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

class AudioEngine(private val context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stateLock = Any()
    private val pendingMaskerReset = AtomicBoolean(false)

    private var activeSampleRate: Int = negotiateInitialSampleRate()

    @Volatile
    private var fftAnalyzer: FftAnalyzer = FftAnalyzer(sampleRate = activeSampleRate, fftSize = FFT_SIZE)

    @Volatile
    private var adaptiveMaskerSynth: AdaptiveMaskerSynth = AdaptiveMaskerSynth(sampleRate = activeSampleRate)

    @Volatile
    private var periodicHumSynth: PeriodicHumSynth = PeriodicHumSynth(sampleRate = activeSampleRate)

    private var latestMaskerParams: MaskerParams = MaskerParams()
    private var latestHumParams: HumParams = HumParams()

    private var uiVisible = false
    private var released = false
    private var mode = EngineMode.STOPPED
    private var outputRoute: OutputRoute = queryOutputRoute()
    private var inputRoute: InputRoute = InputRoute.NONE
    private var micStaticFallbackActive = false
    private var scoFallbackLatched = false
    private var startBlockedReason: String? = null
    private var roomBandsDb: BandLevelsDb = FLOOR_BANDS
    private var maskerOutputBands: FloatArray = ZERO_OUTPUT_BANDS
    private var detectedDrone: DroneDetection? = null

    private var captureSession: CaptureSession? = null
    private var playbackSession: PlaybackSession? = null

    private val _state = MutableStateFlow(buildSnapshotLocked())
    val state: StateFlow<AudioStatusSnapshot> = _state.asStateFlow()

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            handleDeviceChange()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            handleDeviceChange()
        }
    }

    init {
        audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler)
    }

    fun setUiVisible(visible: Boolean) {
        val captureToStop: CaptureSession?
        val captureToStart: CaptureSession?
        val playbackToStop: PlaybackSession?
        synchronized(stateLock) {
            if (released) return
            val wasVisible = uiVisible
            uiVisible = visible
            outputRoute = queryOutputRoute()

            if (visible) {
                if (!wasVisible && mode == EngineMode.STOPPED) {
                    mode = EngineMode.PREVIEW_ONLY
                    startBlockedReason = null
                    roomBandsDb = FLOOR_BANDS
                    detectedDrone = null
                    captureToStart = if (!micStaticFallbackActive && captureSession == null) {
                        CaptureSession(activeSampleRate, this).also { captureSession = it }
                    } else {
                        null
                    }
                    captureToStop = null
                    playbackToStop = null
                } else {
                    captureToStart = null
                    captureToStop = null
                    playbackToStop = null
                }
            } else {
                when (mode) {
                    EngineMode.PREVIEW_ONLY -> {
                        mode = EngineMode.STOPPED
                        inputRoute = InputRoute.NONE
                        micStaticFallbackActive = false
                        scoFallbackLatched = false
                        roomBandsDb = FLOOR_BANDS
                        maskerOutputBands = ZERO_OUTPUT_BANDS
                        detectedDrone = null
                        captureToStop = captureSession
                        captureSession = null
                        playbackToStop = playbackSession
                        playbackSession = null
                        captureToStart = null
                    }
                    EngineMode.STOPPED -> {
                        captureToStop = captureSession
                        captureSession = null
                        playbackToStop = playbackSession
                        playbackSession = null
                        captureToStart = null
                    }
                    EngineMode.MASKING, EngineMode.HUM_CANCELLER -> {
                        captureToStop = null
                        playbackToStop = null
                        captureToStart = null
                    }
                }
            }
            _state.value = buildSnapshotLocked()
        }
        playbackToStop?.stop(joinIfExternal = false)
        captureToStop?.stop(joinIfExternal = false)
        captureToStart?.start()
    }

    fun startMasking() {
        val playbackToStart: PlaybackSession?
        val playbackToStop: PlaybackSession?
        val captureToStart: CaptureSession?
        val captureToStop: CaptureSession?
        synchronized(stateLock) {
            if (released) return
            val currentOutput = queryOutputRoute()
            outputRoute = currentOutput
            if (!AudioRoutingPolicy.canStartOutput(currentOutput)) {
                startBlockedReason = AudioRoutingPolicy.NO_HEADPHONES_MESSAGE
                if (mode == EngineMode.MASKING || mode == EngineMode.HUM_CANCELLER) {
                    mode = EngineMode.STOPPED
                    inputRoute = InputRoute.NONE
                    micStaticFallbackActive = false
                    scoFallbackLatched = false
                    roomBandsDb = FLOOR_BANDS
                    maskerOutputBands = ZERO_OUTPUT_BANDS
                    detectedDrone = null
                    playbackToStop = playbackSession
                    playbackSession = null
                    captureToStop = captureSession
                    captureSession = null
                } else {
                    playbackToStop = null
                    captureToStop = null
                }
                playbackToStart = null
                captureToStart = null
                _state.value = buildSnapshotLocked()
            } else {
                val switchingMode = mode != EngineMode.MASKING
                startBlockedReason = null
                mode = EngineMode.MASKING
                if (switchingMode) {
                    pendingMaskerReset.set(true)
                    maskerOutputBands = ZERO_OUTPUT_BANDS
                }
                adaptiveMaskerSynth.updateParams(latestMaskerParams)
                if (micStaticFallbackActive) {
                    adaptiveMaskerSynth.updateAmbientBands(FLOOR_BANDS)
                    roomBandsDb = FLOOR_BANDS
                    detectedDrone = null
                }
                playbackToStop = null
                captureToStop = null
                playbackToStart = if (playbackSession == null) {
                    PlaybackSession(activeSampleRate, this).also { playbackSession = it }
                } else {
                    null
                }
                captureToStart = if (!micStaticFallbackActive && captureSession == null) {
                    CaptureSession(activeSampleRate, this).also { captureSession = it }
                } else {
                    null
                }
                _state.value = buildSnapshotLocked()
            }
        }
        playbackToStop?.stop(joinIfExternal = false)
        captureToStop?.stop(joinIfExternal = false)
        playbackToStart?.start()
        captureToStart?.start()
    }

    fun startHumCanceller() {
        val playbackToStart: PlaybackSession?
        val playbackToStop: PlaybackSession?
        val captureToStart: CaptureSession?
        val captureToStop: CaptureSession?
        synchronized(stateLock) {
            if (released) return
            val currentOutput = queryOutputRoute()
            outputRoute = currentOutput
            if (!AudioRoutingPolicy.canStartOutput(currentOutput)) {
                startBlockedReason = AudioRoutingPolicy.NO_HEADPHONES_MESSAGE
                if (mode == EngineMode.MASKING || mode == EngineMode.HUM_CANCELLER) {
                    mode = EngineMode.STOPPED
                    inputRoute = InputRoute.NONE
                    micStaticFallbackActive = false
                    scoFallbackLatched = false
                    roomBandsDb = FLOOR_BANDS
                    maskerOutputBands = ZERO_OUTPUT_BANDS
                    detectedDrone = null
                    playbackToStop = playbackSession
                    playbackSession = null
                    captureToStop = captureSession
                    captureSession = null
                } else {
                    playbackToStop = null
                    captureToStop = null
                }
                playbackToStart = null
                captureToStart = null
                _state.value = buildSnapshotLocked()
            } else {
                val switchingMode = mode != EngineMode.HUM_CANCELLER
                startBlockedReason = null
                mode = EngineMode.HUM_CANCELLER
                if (switchingMode) {
                    periodicHumSynth.reset()
                    maskerOutputBands = ZERO_OUTPUT_BANDS
                }
                periodicHumSynth.updateParams(latestHumParams)
                playbackToStop = null
                captureToStop = null
                playbackToStart = if (playbackSession == null) {
                    PlaybackSession(activeSampleRate, this).also { playbackSession = it }
                } else {
                    null
                }
                captureToStart = if (!micStaticFallbackActive && captureSession == null) {
                    CaptureSession(activeSampleRate, this).also { captureSession = it }
                } else {
                    null
                }
                _state.value = buildSnapshotLocked()
            }
        }
        playbackToStop?.stop(joinIfExternal = false)
        captureToStop?.stop(joinIfExternal = false)
        playbackToStart?.start()
        captureToStart?.start()
    }

    fun stopAll() {
        stopActiveSessions(clearBlockedReason = true)
    }

    fun updateMaskerParams(params: MaskerParams) {
        synchronized(stateLock) {
            latestMaskerParams = params
            adaptiveMaskerSynth.updateParams(params)
        }
    }

    fun updateHumParams(params: HumParams) {
        synchronized(stateLock) {
            latestHumParams = params
            periodicHumSynth.updateParams(params)
        }
    }

    fun onBecomingNoisyOrCall() {
        stopActiveSessions(clearBlockedReason = true)
    }

    fun release() {
        val playbackToStop: PlaybackSession?
        val captureToStop: CaptureSession?
        synchronized(stateLock) {
            if (released) return
            released = true
            uiVisible = false
            mode = EngineMode.STOPPED
            inputRoute = InputRoute.NONE
            micStaticFallbackActive = false
            scoFallbackLatched = false
            startBlockedReason = null
            roomBandsDb = FLOOR_BANDS
            maskerOutputBands = ZERO_OUTPUT_BANDS
            detectedDrone = null
            playbackToStop = playbackSession
            playbackSession = null
            captureToStop = captureSession
            captureSession = null
            _state.value = buildSnapshotLocked()
        }
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        playbackToStop?.stop(joinIfExternal = true)
        captureToStop?.stop(joinIfExternal = true)
    }

    private fun stopActiveSessions(clearBlockedReason: Boolean) {
        val playbackToStop: PlaybackSession?
        val captureToStop: CaptureSession?
        synchronized(stateLock) {
            if (released) return
            outputRoute = queryOutputRoute()
            mode = EngineMode.STOPPED
            inputRoute = InputRoute.NONE
            micStaticFallbackActive = false
            scoFallbackLatched = false
            if (clearBlockedReason) {
                startBlockedReason = null
            }
            roomBandsDb = FLOOR_BANDS
            maskerOutputBands = ZERO_OUTPUT_BANDS
            detectedDrone = null
            playbackToStop = playbackSession
            playbackSession = null
            captureToStop = captureSession
            captureSession = null
            _state.value = buildSnapshotLocked()
        }
        playbackToStop?.stop(joinIfExternal = true)
        captureToStop?.stop(joinIfExternal = true)
    }

    private fun handleDeviceChange() {
        val playbackToStop: PlaybackSession?
        val captureToStop: CaptureSession?
        val captureToStart: CaptureSession?
        val activeCaptureToInspect: CaptureSession?
        synchronized(stateLock) {
            if (released) return
            val newOutput = queryOutputRoute()
            outputRoute = newOutput

            if (newOutput == OutputRoute.NONE &&
                (mode == EngineMode.MASKING || mode == EngineMode.HUM_CANCELLER)
            ) {
                mode = EngineMode.STOPPED
                inputRoute = InputRoute.NONE
                micStaticFallbackActive = false
                scoFallbackLatched = false
                roomBandsDb = FLOOR_BANDS
                maskerOutputBands = ZERO_OUTPUT_BANDS
                detectedDrone = null
                playbackToStop = playbackSession
                playbackSession = null
                captureToStop = captureSession
                captureSession = null
                captureToStart = null
                activeCaptureToInspect = null
            } else {
                if (newOutput != OutputRoute.NONE && startBlockedReason != null) {
                    startBlockedReason = null
                }
                val canClearSco = scoFallbackLatched &&
                    (newOutput != OutputRoute.BLUETOOTH_A2DP || !hasBluetoothScoInput())
                if (canClearSco) {
                    scoFallbackLatched = false
                    micStaticFallbackActive = false
                    inputRoute = InputRoute.NONE
                }
                playbackToStop = null
                captureToStop = null
                captureToStart = if (
                    canClearSco &&
                    mode != EngineMode.STOPPED &&
                    captureSession == null
                ) {
                    CaptureSession(activeSampleRate, this).also { captureSession = it }
                } else {
                    null
                }
                activeCaptureToInspect = captureSession
            }
            _state.value = buildSnapshotLocked()
        }

        playbackToStop?.stop(joinIfExternal = false)
        captureToStop?.stop(joinIfExternal = false)
        captureToStart?.start()
        activeCaptureToInspect?.let { session ->
            onCaptureRoutingChanged(session, session.currentRoutedDevice())
        }
    }

    private fun onCaptureRoutingChanged(session: CaptureSession, routedDevice: AudioDeviceInfo?): Boolean {
        val mapped = mapRoutedInput(routedDevice) ?: return false
        val sessionToStop: CaptureSession?
        synchronized(stateLock) {
            if (released || captureSession !== session) return false
            if (AudioRoutingPolicy.resolveScoFallback(mapped, mode)) {
                micStaticFallbackActive = true
                scoFallbackLatched = true
                inputRoute = InputRoute.BLUETOOTH_SCO_FALLBACK
                roomBandsDb = FLOOR_BANDS
                detectedDrone = null
                adaptiveMaskerSynth.updateAmbientBands(FLOOR_BANDS)
                captureSession = null
                sessionToStop = session
            } else {
                if (inputRoute == mapped) return false
                inputRoute = mapped
                sessionToStop = null
            }
            _state.value = buildSnapshotLocked()
        }
        sessionToStop?.stop(joinIfExternal = false)
        return sessionToStop != null
    }

    private fun onAnalysisFrame(
        session: CaptureSession,
        bands: BandLevelsDb,
        drone: DroneDetection?
    ) {
        synchronized(stateLock) {
            if (released || captureSession !== session || micStaticFallbackActive || mode == EngineMode.STOPPED) {
                return
            }
            roomBandsDb = bands
            detectedDrone = drone
            if (mode == EngineMode.MASKING) {
                adaptiveMaskerSynth.updateAmbientBands(bands)
            }
            _state.value = buildSnapshotLocked()
        }
    }

    private fun onCaptureUnavailable(session: CaptureSession) {
        synchronized(stateLock) {
            if (released || captureSession !== session) return
            inputRoute = InputRoute.NONE
            roomBandsDb = FLOOR_BANDS
            detectedDrone = null
            if (mode == EngineMode.MASKING) {
                adaptiveMaskerSynth.updateAmbientBands(FLOOR_BANDS)
            }
            captureSession = null
            _state.value = buildSnapshotLocked()
        }
    }

    private fun onCaptureSessionExited(session: CaptureSession) {
        synchronized(stateLock) {
            if (captureSession === session) {
                captureSession = null
                if (!released && !micStaticFallbackActive) {
                    inputRoute = InputRoute.NONE
                }
                _state.value = buildSnapshotLocked()
            }
        }
    }

    private fun onPlaybackUnavailable(session: PlaybackSession) {
        val captureToStop: CaptureSession?
        synchronized(stateLock) {
            if (released || playbackSession !== session) return
            playbackSession = null
            mode = EngineMode.STOPPED
            inputRoute = InputRoute.NONE
            micStaticFallbackActive = false
            scoFallbackLatched = false
            roomBandsDb = FLOOR_BANDS
            maskerOutputBands = ZERO_OUTPUT_BANDS
            detectedDrone = null
            captureToStop = captureSession
            captureSession = null
            _state.value = buildSnapshotLocked()
        }
        captureToStop?.stop(joinIfExternal = false)
    }

    private fun onPlaybackSessionExited(session: PlaybackSession) {
        synchronized(stateLock) {
            if (playbackSession === session) {
                playbackSession = null
                if (mode == EngineMode.MASKING || mode == EngineMode.HUM_CANCELLER) {
                    mode = EngineMode.STOPPED
                    maskerOutputBands = ZERO_OUTPUT_BANDS
                }
                _state.value = buildSnapshotLocked()
            }
        }
    }

    private fun onMaskerMeterUpdate(session: PlaybackSession, meters: FloatArray) {
        synchronized(stateLock) {
            if (released || playbackSession !== session || mode != EngineMode.MASKING) return
            maskerOutputBands = meters
            _state.value = buildSnapshotLocked()
        }
    }

    private fun currentMode(): EngineMode = synchronized(stateLock) {
        if (released) EngineMode.STOPPED else mode
    }

    private fun currentMaskerSynth(): AdaptiveMaskerSynth = adaptiveMaskerSynth

    private fun currentHumSynth(): PeriodicHumSynth = periodicHumSynth

    private fun consumeMaskerReset(): Boolean = pendingMaskerReset.getAndSet(false)

    private fun getAnalyzerForSession(sampleRate: Int): FftAnalyzer = synchronized(stateLock) {
        if (fftAnalyzer.sampleRate != sampleRate) {
            fftAnalyzer = FftAnalyzer(sampleRate = sampleRate, fftSize = FFT_SIZE)
        }
        fftAnalyzer
    }

    private fun canChangeSampleRateFromCapture(): Boolean = synchronized(stateLock) {
        playbackSession == null
    }

    private fun onSampleRateNegotiated(newSampleRate: Int, fromCapture: Boolean) {
        val captureToRestart: CaptureSession?
        val oldCapture: CaptureSession?
        synchronized(stateLock) {
            if (released || newSampleRate == activeSampleRate) return
            activeSampleRate = newSampleRate
            rebuildDspLocked(newSampleRate)
            if (!fromCapture && captureSession != null && captureSession?.sampleRate != newSampleRate) {
                oldCapture = captureSession
                captureToRestart = CaptureSession(newSampleRate, this).also { captureSession = it }
            } else {
                oldCapture = null
                captureToRestart = null
            }
        }
        oldCapture?.stop(joinIfExternal = false)
        captureToRestart?.start()
    }

    private fun rebuildDspLocked(sampleRate: Int) {
        fftAnalyzer = FftAnalyzer(sampleRate = sampleRate, fftSize = FFT_SIZE)
        adaptiveMaskerSynth = AdaptiveMaskerSynth(sampleRate = sampleRate).apply {
            updateParams(latestMaskerParams)
            if (micStaticFallbackActive) {
                updateAmbientBands(FLOOR_BANDS)
            }
        }
        periodicHumSynth = PeriodicHumSynth(sampleRate = sampleRate).apply {
            updateParams(latestHumParams)
        }
    }

    private fun buildSnapshotLocked(): AudioStatusSnapshot {
        return AudioStatusSnapshot(
            mode = mode,
            outputRoute = outputRoute,
            inputRoute = inputRoute,
            micStaticFallbackActive = micStaticFallbackActive,
            btPhaseWarning = AudioRoutingPolicy.shouldWarnBtPhaseDrift(outputRoute, mode),
            startBlockedReason = startBlockedReason,
            roomBandsDb = roomBandsDb,
            maskerOutputBands = maskerOutputBands.copyOf(),
            detectedDrone = detectedDrone
        )
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun negotiateInitialSampleRate(): Int {
        for (rate in CANDIDATE_SAMPLE_RATES) {
            val outMin = AudioTrack.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val inMin = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (outMin > 0 && inMin > 0) {
                return rate
            }
        }
        for (rate in CANDIDATE_SAMPLE_RATES) {
            val outMin = AudioTrack.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (outMin > 0) {
                return rate
            }
        }
        return FALLBACK_SAMPLE_RATE
    }

    private fun queryOutputRoute(): OutputRoute {
        var hasUsb = false
        var hasBluetooth = false
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        for (device in outputs) {
            when (mapOutputDeviceType(device.type)) {
                OutputRoute.WIRED -> return OutputRoute.WIRED
                OutputRoute.USB -> hasUsb = true
                OutputRoute.BLUETOOTH_A2DP -> hasBluetooth = true
                OutputRoute.NONE -> Unit
            }
        }
        return when {
            hasUsb -> OutputRoute.USB
            hasBluetooth -> OutputRoute.BLUETOOTH_A2DP
            else -> OutputRoute.NONE
        }
    }

    private fun mapOutputDeviceType(type: Int): OutputRoute = when {
        type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> OutputRoute.WIRED
        type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            type == AudioDeviceInfo.TYPE_USB_DEVICE -> OutputRoute.USB
        type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> OutputRoute.BLUETOOTH_A2DP
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                type == AudioDeviceInfo.TYPE_BLE_SPEAKER) -> OutputRoute.BLUETOOTH_A2DP
        else -> OutputRoute.NONE
    }

    private fun mapRoutedInput(device: AudioDeviceInfo?): InputRoute? {
        if (device == null) return null
        return when (device.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> InputRoute.BUILTIN_MIC
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> InputRoute.BLUETOOTH_SCO_FALLBACK
            else -> InputRoute.OTHER
        }
    }

    private fun findBuiltinMic(): AudioDeviceInfo? {
        return audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
    }

    private fun hasBluetoothScoInput(): Boolean {
        return audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
    }

    private fun createInitializedAudioTrack(preferredRate: Int): InitializedAudioTrack? {
        val rates = buildCandidateRateOrder(preferredRate)
        for (rate in rates) {
            val minBufBytes = AudioTrack.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBufBytes <= 0) continue
            val bufferBytes = maxOf(
                minBufBytes * 2,
                PLAYBACK_BLOCK_FRAMES * STEREO_BYTES_PER_FRAME * 4
            )
            val track = try {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: UnsupportedOperationException) {
                null
            } ?: continue

            if (track.state == AudioTrack.STATE_INITIALIZED) {
                return InitializedAudioTrack(track = track, sampleRate = rate)
            }
            runCatching { track.release() }
        }
        return null
    }

    private fun createInitializedAudioRecord(
        preferredRate: Int,
        allowFallbackRate: Boolean
    ): InitializedAudioRecord? {
        val rates = if (allowFallbackRate) {
            buildCandidateRateOrder(preferredRate)
        } else {
            intArrayOf(preferredRate)
        }
        val builtinMic = findBuiltinMic()
        for (rate in rates) {
            val minBufBytes = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBufBytes <= 0) continue
            val bufferBytes = maxOf(
                minBufBytes * 2,
                HOP_SIZE * MONO_BYTES_PER_SAMPLE * 4
            )
            val record = try {
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .build()
            } catch (_: SecurityException) {
                return null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: UnsupportedOperationException) {
                null
            } ?: continue

            if (record.state == AudioRecord.STATE_INITIALIZED) {
                if (builtinMic != null) {
                    runCatching { record.setPreferredDevice(builtinMic) }
                }
                return InitializedAudioRecord(record = record, sampleRate = rate)
            }
            runCatching { record.release() }
        }
        return null
    }

    private fun buildCandidateRateOrder(preferredRate: Int): IntArray {
        val fallback = if (preferredRate == PREFERRED_SAMPLE_RATE) {
            FALLBACK_SAMPLE_RATE
        } else {
            PREFERRED_SAMPLE_RATE
        }
        return intArrayOf(preferredRate, fallback)
    }

    private data class InitializedAudioTrack(val track: AudioTrack, val sampleRate: Int)
    private data class InitializedAudioRecord(val record: AudioRecord, val sampleRate: Int)

    private class CaptureSession(
        val sampleRate: Int,
        private val owner: AudioEngine
    ) {
        private val stopRequested = AtomicBoolean(false)
        private val ioLock = Any()
        private var audioRecord: AudioRecord? = null
        private var routingListener: AudioRouting.OnRoutingChangedListener? = null
        private var thread: Thread? = null

        fun start() {
            synchronized(ioLock) {
                if (stopRequested.get() || thread != null) return
                thread = Thread({ runLoop() }, "NoiseMask-Capture").also {
                    it.isDaemon = true
                    it.start()
                }
            }
        }

        fun currentRoutedDevice(): AudioDeviceInfo? = synchronized(ioLock) {
            val record = audioRecord ?: return null
            runCatching { record.routedDevice }.getOrNull()
        }

        fun stop(joinIfExternal: Boolean) {
            val worker: Thread?
            synchronized(ioLock) {
                stopRequested.set(true)
                audioRecord?.let { runCatching { it.stop() } }
                worker = thread
            }
            if (joinIfExternal && worker != null && Thread.currentThread() != worker) {
                try {
                    worker.join(WORKER_JOIN_TIMEOUT_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }

        private fun runLoop() {
            var localRecord: AudioRecord? = null
            var localListener: AudioRouting.OnRoutingChangedListener? = null
            try {
                if (!owner.hasRecordAudioPermission()) {
                    owner.onCaptureUnavailable(this)
                    return
                }
                val negotiated = owner.createInitializedAudioRecord(
                    preferredRate = sampleRate,
                    allowFallbackRate = owner.canChangeSampleRateFromCapture()
                ) ?: run {
                    owner.onCaptureUnavailable(this)
                    return
                }
                localRecord = negotiated.record
                val actualRate = negotiated.sampleRate
                if (actualRate != sampleRate) {
                    owner.onSampleRateNegotiated(actualRate, fromCapture = true)
                }

                val listener = AudioRouting.OnRoutingChangedListener { routing ->
                    if (!stopRequested.get()) {
                        owner.onCaptureRoutingChanged(this, routing?.routedDevice)
                    }
                }
                localListener = listener
                localRecord.addOnRoutingChangedListener(listener, owner.mainHandler)

                synchronized(ioLock) {
                    if (stopRequested.get()) return
                    audioRecord = localRecord
                    routingListener = listener
                }

                try {
                    localRecord.startRecording()
                } catch (_: SecurityException) {
                    owner.onCaptureUnavailable(this)
                    return
                } catch (_: IllegalStateException) {
                    owner.onCaptureUnavailable(this)
                    return
                }

                if (stopRequested.get()) return
                if (localRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    owner.onCaptureUnavailable(this)
                    return
                }

                val initialRouted = runCatching { localRecord.routedDevice }.getOrNull()
                if (owner.onCaptureRoutingChanged(this, initialRouted)) {
                    return
                }

                val analyzer = owner.getAnalyzerForSession(actualRate)
                analyzer.reset()

                val readBuffer = ShortArray(HOP_SIZE)
                val hopFloat = FloatArray(HOP_SIZE)
                val slidingWindow = FloatArray(FFT_SIZE)
                var hopFilled = 0
                var hasFirstHop = false
                var resolvedInitialRoute = initialRouted != null

                while (!stopRequested.get()) {
                    val remaining = HOP_SIZE - hopFilled
                    val readCount = try {
                        localRecord.read(readBuffer, 0, remaining)
                    } catch (_: SecurityException) {
                        owner.onCaptureUnavailable(this)
                        break
                    }

                    if (stopRequested.get()) break
                    if (readCount < 0) {
                        owner.onCaptureUnavailable(this)
                        break
                    }
                    if (readCount == 0) continue

                    if (!resolvedInitialRoute) {
                        val routed = runCatching { localRecord.routedDevice }.getOrNull()
                        if (routed != null) {
                            resolvedInitialRoute = true
                            if (owner.onCaptureRoutingChanged(this, routed)) {
                                break
                            }
                        }
                    }

                    for (i in 0 until readCount) {
                        hopFloat[hopFilled + i] = readBuffer[i] / PCM_16_SCALE
                    }
                    hopFilled += readCount

                    if (hopFilled == HOP_SIZE) {
                        hopFilled = 0
                        if (!hasFirstHop) {
                            System.arraycopy(hopFloat, 0, slidingWindow, 0, HOP_SIZE)
                            hasFirstHop = true
                        } else {
                            System.arraycopy(slidingWindow, HOP_SIZE, slidingWindow, 0, HOP_SIZE)
                            System.arraycopy(hopFloat, 0, slidingWindow, HOP_SIZE, HOP_SIZE)
                            val result = analyzer.analyzeFrame(slidingWindow)
                            if (!stopRequested.get()) {
                                owner.onAnalysisFrame(this, result.bands, result.drone)
                            }
                        }
                    }
                }
            } catch (_: SecurityException) {
                owner.onCaptureUnavailable(this)
            } finally {
                synchronized(ioLock) {
                    val toRelease = audioRecord ?: localRecord
                    val listenerToRemove = routingListener ?: localListener
                    audioRecord = null
                    routingListener = null
                    if (toRelease != null) {
                        if (listenerToRemove != null) {
                            runCatching { toRelease.removeOnRoutingChangedListener(listenerToRemove) }
                        }
                        runCatching {
                            if (toRelease.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                                toRelease.stop()
                            }
                        }
                        runCatching { toRelease.release() }
                    }
                }
                owner.onCaptureSessionExited(this)
            }
        }
    }

    private class PlaybackSession(
        private val preferredRate: Int,
        private val owner: AudioEngine
    ) {
        private val stopRequested = AtomicBoolean(false)
        private val ioLock = Any()
        private var audioTrack: AudioTrack? = null
        private var thread: Thread? = null

        fun start() {
            synchronized(ioLock) {
                if (stopRequested.get() || thread != null) return
                thread = Thread({ runLoop() }, "NoiseMask-Playback").also {
                    it.isDaemon = true
                    it.start()
                }
            }
        }

        fun stop(joinIfExternal: Boolean) {
            val worker: Thread?
            synchronized(ioLock) {
                stopRequested.set(true)
                audioTrack?.let {
                    runCatching {
                        it.pause()
                        it.flush()
                        it.stop()
                    }
                }
                worker = thread
            }
            if (joinIfExternal && worker != null && Thread.currentThread() != worker) {
                try {
                    worker.join(WORKER_JOIN_TIMEOUT_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }

        private fun runLoop() {
            var localTrack: AudioTrack? = null
            try {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
                val negotiated = owner.createInitializedAudioTrack(preferredRate) ?: run {
                    owner.onPlaybackUnavailable(this)
                    return
                }
                localTrack = negotiated.track
                if (negotiated.sampleRate != preferredRate) {
                    owner.onSampleRateNegotiated(negotiated.sampleRate, fromCapture = false)
                }

                synchronized(ioLock) {
                    if (stopRequested.get()) return
                    audioTrack = localTrack
                }

                try {
                    localTrack.play()
                } catch (_: IllegalStateException) {
                    owner.onPlaybackUnavailable(this)
                    return
                }

                val pcmBuffer = ShortArray(PLAYBACK_BLOCK_FRAMES * STEREO_CHANNELS)
                var blocksSinceMeter = METER_THROTTLE_BLOCKS

                while (!stopRequested.get()) {
                    val activeMode = owner.currentMode()
                    when (activeMode) {
                        EngineMode.MASKING -> {
                            val masker = owner.currentMaskerSynth()
                            if (owner.consumeMaskerReset()) {
                                masker.reset()
                            }
                            val meters = masker.renderStereoBlock(pcmBuffer, PLAYBACK_BLOCK_FRAMES)
                            if (!writeAll(localTrack, pcmBuffer)) break
                            blocksSinceMeter++
                            if (blocksSinceMeter >= METER_THROTTLE_BLOCKS) {
                                blocksSinceMeter = 0
                                owner.onMaskerMeterUpdate(this, meters)
                            }
                        }
                        EngineMode.HUM_CANCELLER -> {
                            val hum = owner.currentHumSynth()
                            hum.renderStereoBlock(pcmBuffer, PLAYBACK_BLOCK_FRAMES)
                            if (!writeAll(localTrack, pcmBuffer)) break
                            blocksSinceMeter = METER_THROTTLE_BLOCKS
                        }
                        EngineMode.STOPPED, EngineMode.PREVIEW_ONLY -> break
                    }
                }
            } finally {
                synchronized(ioLock) {
                    val toRelease = audioTrack ?: localTrack
                    audioTrack = null
                    if (toRelease != null) {
                        runCatching {
                            if (toRelease.playState == AudioTrack.PLAYSTATE_PLAYING) {
                                toRelease.pause()
                                toRelease.flush()
                            }
                            toRelease.stop()
                        }
                        runCatching { toRelease.release() }
                    }
                }
                owner.onPlaybackSessionExited(this)
            }
        }

        private fun writeAll(track: AudioTrack, buffer: ShortArray): Boolean {
            var offset = 0
            while (offset < buffer.size && !stopRequested.get()) {
                val written = track.write(buffer, offset, buffer.size - offset)
                if (written < 0) {
                    owner.onPlaybackUnavailable(this)
                    return false
                }
                if (written == 0) {
                    continue
                }
                offset += written
            }
            return !stopRequested.get()
        }
    }

    private companion object {
        const val PREFERRED_SAMPLE_RATE = 48000
        const val FALLBACK_SAMPLE_RATE = 44100
        val CANDIDATE_SAMPLE_RATES = intArrayOf(PREFERRED_SAMPLE_RATE, FALLBACK_SAMPLE_RATE)

        const val FFT_SIZE = 2048
        const val HOP_SIZE = FFT_SIZE / 2
        const val PLAYBACK_BLOCK_FRAMES = 512
        const val STEREO_CHANNELS = 2
        const val STEREO_BYTES_PER_FRAME = STEREO_CHANNELS * 2
        const val MONO_BYTES_PER_SAMPLE = 2
        const val PCM_16_SCALE = 32768f

        const val METER_THROTTLE_BLOCKS = 4
        const val WORKER_JOIN_TIMEOUT_MS = 250L

        val FLOOR_BANDS = BandLevelsDb(-120f, -120f, -120f)
        val ZERO_OUTPUT_BANDS = floatArrayOf(0f, 0f, 0f)
    }
}
