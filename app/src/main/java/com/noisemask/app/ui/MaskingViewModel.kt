package com.noisemask.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noisemask.app.audio.AudioRoutingPolicy
import com.noisemask.app.audio.AudioStatusSnapshot
import com.noisemask.app.audio.EngineMode
import com.noisemask.app.audio.OutputRoute
import com.noisemask.app.data.PreferencesRepository
import com.noisemask.app.data.UserSettings
import com.noisemask.app.dsp.HumParams
import com.noisemask.app.dsp.MaskerParams
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

enum class AppTab {
    MASKING,
    HUM_LAB
}

data class QuietMaskUiState(
    val selectedTab: AppTab = AppTab.MASKING,
    val audio: AudioStatusSnapshot = AudioStatusSnapshot(),
    val settings: UserSettings = UserSettings(),
    val hasMicPermission: Boolean = false,
    val needsHeadphonePrompt: Boolean = false
)

interface MaskingController {
    val engineState: StateFlow<AudioStatusSnapshot>
    fun startMasking()
    fun startHumCanceller()
    fun stopActiveSession()
    fun updateMaskerParams(params: MaskerParams)
    fun updateHumParams(params: HumParams)
}

class MaskingViewModel(
    private val preferencesRepository: PreferencesRepository,
    private val controller: MaskingController
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        QuietMaskUiState(audio = controller.engineState.value)
    )
    val uiState: StateFlow<QuietMaskUiState> = _uiState.asStateFlow()

    private val maskerWriteMutex = Mutex()
    private val humWriteMutex = Mutex()
    private var pendingMaskerUpdates = 0
    private var pendingHumUpdates = 0

    init {
        viewModelScope.launch {
            controller.engineState.collect { snapshot ->
                _uiState.update { state ->
                    state.copy(
                        audio = snapshot,
                        needsHeadphonePrompt = if (snapshot.outputRoute != OutputRoute.NONE) {
                            false
                        } else {
                            state.needsHeadphonePrompt
                        }
                    )
                }
            }
        }

        viewModelScope.launch {
            preferencesRepository.settingsFlow.collect { persisted ->
                _uiState.update { state ->
                    val mergedMasker = if (pendingMaskerUpdates == 0) {
                        persisted.masker
                    } else {
                        state.settings.masker
                    }
                    val mergedHum = if (pendingHumUpdates == 0) {
                        persisted.hum
                    } else {
                        state.settings.hum
                    }
                    state.copy(
                        settings = UserSettings(masker = mergedMasker, hum = mergedHum)
                    )
                }
            }
        }
    }

    fun selectTab(tab: AppTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun toggleMasking() {
        val audio = _uiState.value.audio
        if (audio.mode == EngineMode.MASKING) {
            _uiState.update { it.copy(needsHeadphonePrompt = false) }
            controller.stopActiveSession()
            return
        }
        if (!AudioRoutingPolicy.canStartOutput(audio.outputRoute)) {
            _uiState.update { it.copy(needsHeadphonePrompt = true) }
            return
        }
        _uiState.update { it.copy(needsHeadphonePrompt = false) }
        controller.startMasking()
    }

    fun toggleHumCanceller() {
        val audio = _uiState.value.audio
        if (audio.mode == EngineMode.HUM_CANCELLER) {
            _uiState.update { it.copy(needsHeadphonePrompt = false) }
            controller.stopActiveSession()
            return
        }
        if (!AudioRoutingPolicy.canStartOutput(audio.outputRoute)) {
            _uiState.update { it.copy(needsHeadphonePrompt = true) }
            return
        }
        _uiState.update { it.copy(needsHeadphonePrompt = false) }
        controller.startHumCanceller()
    }

    fun lockDetectedDrone() {
        val drone = _uiState.value.audio.detectedDrone ?: return
        val roundedHz = roundToTenth(drone.frequencyHz)
            .coerceIn(MIN_HUM_FREQ_HZ, MAX_HUM_FREQ_HZ)
        updateHumParams { it.copy(targetFreqHz = roundedHz) }
    }

    fun nudgeFrequency(deltaHz: Float) {
        if (!deltaHz.isFinite()) return
        updateHumParams { current ->
            val next = roundToTenth(current.targetFreqHz + deltaHz)
                .coerceIn(MIN_HUM_FREQ_HZ, MAX_HUM_FREQ_HZ)
            current.copy(targetFreqHz = next)
        }
    }

    fun nudgePhase(deltaDegrees: Float) {
        if (!deltaDegrees.isFinite()) return
        updateHumParams { current ->
            current.copy(phaseDegrees = normalizePhaseDegrees(current.phaseDegrees + deltaDegrees))
        }
    }

    fun updateMaskerParams(transform: (MaskerParams) -> MaskerParams) {
        val updated = sanitizeMaskerParams(transform(_uiState.value.settings.masker))
        pendingMaskerUpdates++
        _uiState.update { state ->
            state.copy(settings = state.settings.copy(masker = updated))
        }
        controller.updateMaskerParams(updated)
        viewModelScope.launch {
            try {
                maskerWriteMutex.withLock {
                    preferencesRepository.updateMaskerParams { updated }
                }
            } finally {
                pendingMaskerUpdates = (pendingMaskerUpdates - 1).coerceAtLeast(0)
            }
        }
    }

    fun updateHumParams(transform: (HumParams) -> HumParams) {
        val updated = sanitizeHumParams(transform(_uiState.value.settings.hum))
        pendingHumUpdates++
        _uiState.update { state ->
            state.copy(settings = state.settings.copy(hum = updated))
        }
        controller.updateHumParams(updated)
        viewModelScope.launch {
            try {
                humWriteMutex.withLock {
                    preferencesRepository.updateHumParams { updated }
                }
            } finally {
                pendingHumUpdates = (pendingHumUpdates - 1).coerceAtLeast(0)
            }
        }
    }

    fun onMicPermissionResult(granted: Boolean) {
        _uiState.update { it.copy(hasMicPermission = granted) }
    }

    companion object {
        const val MIN_SAFETY_CEILING = 0.05f
        const val MIN_HUM_FREQ_HZ = 40.0f
        const val MAX_HUM_FREQ_HZ = 220.0f
        private const val FULL_CIRCLE_DEGREES = 360.0f

        private val DEFAULT_MASKER = MaskerParams()
        private val DEFAULT_HUM = HumParams()

        private fun roundToTenth(value: Float): Float {
            if (!value.isFinite()) return DEFAULT_HUM.targetFreqHz
            val rounded = (value * 10f).roundToInt() / 10f
            return if (rounded == 0f) 0f else rounded
        }

        private fun sanitizeMaskerParams(params: MaskerParams): MaskerParams {
            return MaskerParams(
                texture = params.texture,
                baseFloor = sanitizeRange(params.baseFloor, 0f, 1f, DEFAULT_MASKER.baseFloor),
                triggerThreshold = sanitizeRange(
                    params.triggerThreshold,
                    0f,
                    1f,
                    DEFAULT_MASKER.triggerThreshold
                ),
                adaptiveBoost = sanitizeRange(
                    params.adaptiveBoost,
                    0f,
                    1f,
                    DEFAULT_MASKER.adaptiveBoost
                ),
                safetyCeiling = sanitizeRange(
                    params.safetyCeiling,
                    MIN_SAFETY_CEILING,
                    1f,
                    DEFAULT_MASKER.safetyCeiling
                )
            )
        }

        private fun sanitizeHumParams(params: HumParams): HumParams {
            return HumParams(
                targetFreqHz = sanitizeRange(
                    params.targetFreqHz,
                    MIN_HUM_FREQ_HZ,
                    MAX_HUM_FREQ_HZ,
                    DEFAULT_HUM.targetFreqHz
                ),
                phaseDegrees = normalizePhaseDegrees(params.phaseDegrees),
                cancelGain = sanitizeRange(params.cancelGain, 0f, 1f, DEFAULT_HUM.cancelGain),
                includeSecondHarmonic = params.includeSecondHarmonic
            )
        }

        private fun sanitizeRange(
            value: Float,
            min: Float,
            max: Float,
            defaultValue: Float
        ): Float {
            if (!value.isFinite()) return defaultValue
            val clamped = value.coerceIn(min, max)
            return if (clamped == 0f) 0f else clamped
        }

        private fun normalizePhaseDegrees(value: Float): Float {
            if (!value.isFinite()) return DEFAULT_HUM.phaseDegrees
            val wrapped = ((value % FULL_CIRCLE_DEGREES) + FULL_CIRCLE_DEGREES) % FULL_CIRCLE_DEGREES
            return if (wrapped >= FULL_CIRCLE_DEGREES || wrapped == 0f) 0f else wrapped
        }
    }
}
