package com.noisemask.app.audio

import com.noisemask.app.dsp.BandLevelsDb
import com.noisemask.app.dsp.DroneDetection

enum class EngineMode {
    STOPPED,
    PREVIEW_ONLY,
    MASKING,
    HUM_CANCELLER
}

enum class OutputRoute {
    NONE,
    WIRED,
    BLUETOOTH_A2DP,
    USB
}

enum class InputRoute {
    NONE,
    BUILTIN_MIC,
    BLUETOOTH_SCO_FALLBACK,
    OTHER
}

data class AudioStatusSnapshot(
    val mode: EngineMode = EngineMode.STOPPED,
    val outputRoute: OutputRoute = OutputRoute.NONE,
    val inputRoute: InputRoute = InputRoute.NONE,
    val micStaticFallbackActive: Boolean = false,
    val btPhaseWarning: Boolean = false,
    val startBlockedReason: String? = null,
    val roomBandsDb: BandLevelsDb = BandLevelsDb(-120f, -120f, -120f),
    val maskerOutputBands: FloatArray = floatArrayOf(0f, 0f, 0f),
    val detectedDrone: DroneDetection? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioStatusSnapshot) return false

        if (mode != other.mode) return false
        if (outputRoute != other.outputRoute) return false
        if (inputRoute != other.inputRoute) return false
        if (micStaticFallbackActive != other.micStaticFallbackActive) return false
        if (btPhaseWarning != other.btPhaseWarning) return false
        if (startBlockedReason != other.startBlockedReason) return false
        if (roomBandsDb != other.roomBandsDb) return false
        if (!maskerOutputBands.contentEquals(other.maskerOutputBands)) return false
        if (detectedDrone != other.detectedDrone) return false
        return true
    }

    override fun hashCode(): Int {
        var result = mode.hashCode()
        result = 31 * result + outputRoute.hashCode()
        result = 31 * result + inputRoute.hashCode()
        result = 31 * result + micStaticFallbackActive.hashCode()
        result = 31 * result + btPhaseWarning.hashCode()
        result = 31 * result + (startBlockedReason?.hashCode() ?: 0)
        result = 31 * result + roomBandsDb.hashCode()
        result = 31 * result + maskerOutputBands.contentHashCode()
        result = 31 * result + (detectedDrone?.hashCode() ?: 0)
        return result
    }
}

object AudioRoutingPolicy {
    const val NO_HEADPHONES_MESSAGE = "Connect wired or Bluetooth headphones to start"

    fun canStartOutput(outputRoute: OutputRoute): Boolean = outputRoute != OutputRoute.NONE

    fun resolveScoFallback(actualInput: InputRoute, requestedMode: EngineMode): Boolean {
        return actualInput == InputRoute.BLUETOOTH_SCO_FALLBACK && requestedMode != EngineMode.STOPPED
    }

    fun shouldWarnBtPhaseDrift(outputRoute: OutputRoute, activeMode: EngineMode): Boolean {
        return outputRoute == OutputRoute.BLUETOOTH_A2DP && activeMode == EngineMode.HUM_CANCELLER
    }

    fun resolvePostTabSwitchMode(currentMode: EngineMode): EngineMode = currentMode

    fun resolveModeAfterStop(
        uiVisible: Boolean,
        micStaticFallbackActive: Boolean,
        isFullStop: Boolean
    ): EngineMode {
        return if (!isFullStop && uiVisible && !micStaticFallbackActive) {
            EngineMode.PREVIEW_ONLY
        } else {
            EngineMode.STOPPED
        }
    }

    fun isMicScanningActive(
        hasMicPermission: Boolean,
        snapshot: AudioStatusSnapshot
    ): Boolean {
        return hasMicPermission &&
            !snapshot.micStaticFallbackActive &&
            snapshot.mode != EngineMode.STOPPED &&
            snapshot.inputRoute != InputRoute.NONE
    }
}
