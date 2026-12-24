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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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

    private val maskerPersistSignal = Channel<Unit>(Channel.CONFLATED)
    private val humPersistSignal = Channel<Unit>(Channel.CONFLATED)
    private var latestCommittedMasker: MaskerParams? = null
    private var latestCommittedHum: HumParams? = null
    private var maskerPreviewDirty = false
    private var humPreviewDirty = false
    private var maskerPersistInFlight = false
    private var humPersistInFlight = false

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
                    val mergedMasker = if (!maskerPreviewDirty && !maskerPersistInFlight) {
                        persisted.masker
                    } else {
                        state.settings.masker
                    }
                    val mergedHum = if (!humPreviewDirty && !humPersistInFlight) {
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

        viewModelScope.launch {
            for (ignored in maskerPersistSignal) {
                while (true) {
                    val snapshot = latestCommittedMasker ?: break
                    latestCommittedMasker = null
                    maskerPersistInFlight = true
                    try {
                        preferencesRepository.updateMaskerParams { snapshot }
                    } finally {
                        if (latestCommittedMasker == null) {
                            maskerPersistInFlight = false
                        }
                    }
                }
            }
        }

        viewModelScope.launch {
            for (ignored in humPersistSignal) {
                while (true) {
                    val snapshot = latestCommittedHum ?: break
                    latestCommittedHum = null
                    humPersistInFlight = true
                    try {
                        preferencesRepository.updateHumParams { snapshot }
                    } finally {
                        if (latestCommittedHum == null) {
                            humPersistInFlight = false
                        }
                    }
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

    fun updateMaskerParams(
        persist: Boolean = true,
        transform: (MaskerParams) -> MaskerParams
    ) {
        val updated = sanitizeMaskerParams(transform(_uiState.value.settings.masker))
        _uiState.update { state ->
            state.copy(settings = state.settings.copy(masker = updated))
        }
        controller.updateMaskerParams(updated)
        if (persist) {
            enqueueMaskerPersist(updated)
        } else {
            maskerPreviewDirty = true
        }
    }

    fun commitMaskerParams() {
        val current = sanitizeMaskerParams(_uiState.value.settings.masker)
        _uiState.update { state ->
            state.copy(settings = state.settings.copy(masker = current))
        }
        enqueueMaskerPersist(current)
    }

    fun updateHumParams(
        persist: Boolean = true,
        transform: (HumParams) -> HumParams
    ) {
        val updated = sanitizeHumParams(transform(_uiState.value.settings.hum))
        _uiState.update { state ->
            state.copy(settings = state.settings.copy(hum = updated))
        }
        controller.updateHumParams(updated)
        if (persist) {
            enqueueHumPersist(updated)
        } else {
            humPreviewDirty = true
        }
    }

    fun commitHumParams() {
        val current = sanitizeHumParams(_uiState.value.settings.hum)
        _uiState.update { state ->
            state.copy(settings = state.settings.copy(hum = current))
        }
        enqueueHumPersist(current)
    }

    private fun enqueueMaskerPersist(params: MaskerParams) {
        maskerPreviewDirty = false
        maskerPersistInFlight = true
        latestCommittedMasker = params
        maskerPersistSignal.trySend(Unit)
    }

    private fun enqueueHumPersist(params: HumParams) {
        humPreviewDirty = false
        humPersistInFlight = true
        latestCommittedHum = params
        humPersistSignal.trySend(Unit)
    }

    fun onMicPermissionResult(granted: Boolean) {
        _uiState.update { it.copy(hasMicPermission = granted) }
    }

    companion object {
        const val MIN_SAFETY_CEILING = 0.05f
        const val MIN_HUM_FREQ_HZ = 40.0f
        const val MAX_HUM_FREQ_HZ = 220.0f
        const val MAX_PHASE_SLIDER_DEGREES = 359.0f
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
