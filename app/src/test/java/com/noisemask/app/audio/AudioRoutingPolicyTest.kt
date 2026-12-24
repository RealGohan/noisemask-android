package com.noisemask.app.audio

import com.noisemask.app.dsp.BandLevelsDb
import com.noisemask.app.dsp.DroneDetection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioRoutingPolicyTest {

    @Test
    fun cannotStartOutputWithoutHeadphones() {
        assertFalse(AudioRoutingPolicy.canStartOutput(OutputRoute.NONE))
        assertTrue(AudioRoutingPolicy.canStartOutput(OutputRoute.WIRED))
        assertTrue(AudioRoutingPolicy.canStartOutput(OutputRoute.BLUETOOTH_A2DP))
        assertTrue(AudioRoutingPolicy.canStartOutput(OutputRoute.USB))
    }

    @Test
    fun bluetoothScoOverrideTriggersStaticFallbackAndPreservesMasking() {
        assertTrue(
            AudioRoutingPolicy.resolveScoFallback(
                actualInput = InputRoute.BLUETOOTH_SCO_FALLBACK,
                requestedMode = EngineMode.MASKING
            )
        )
        assertTrue(
            AudioRoutingPolicy.resolveScoFallback(
                actualInput = InputRoute.BLUETOOTH_SCO_FALLBACK,
                requestedMode = EngineMode.HUM_CANCELLER
            )
        )
        assertFalse(
            AudioRoutingPolicy.resolveScoFallback(
                actualInput = InputRoute.BLUETOOTH_SCO_FALLBACK,
                requestedMode = EngineMode.STOPPED
            )
        )
        assertFalse(
            AudioRoutingPolicy.resolveScoFallback(
                actualInput = InputRoute.BUILTIN_MIC,
                requestedMode = EngineMode.MASKING
            )
        )
        assertFalse(
            AudioRoutingPolicy.resolveScoFallback(
                actualInput = InputRoute.OTHER,
                requestedMode = EngineMode.MASKING
            )
        )
        assertFalse(
            AudioRoutingPolicy.resolveScoFallback(
                actualInput = InputRoute.NONE,
                requestedMode = EngineMode.MASKING
            )
        )
    }

    @Test
    fun bluetoothA2dpInHumCancellerSetsPhaseDriftWarning() {
        assertTrue(
            AudioRoutingPolicy.shouldWarnBtPhaseDrift(
                outputRoute = OutputRoute.BLUETOOTH_A2DP,
                activeMode = EngineMode.HUM_CANCELLER
            )
        )
        assertFalse(
            AudioRoutingPolicy.shouldWarnBtPhaseDrift(
                outputRoute = OutputRoute.WIRED,
                activeMode = EngineMode.HUM_CANCELLER
            )
        )
        assertFalse(
            AudioRoutingPolicy.shouldWarnBtPhaseDrift(
                outputRoute = OutputRoute.USB,
                activeMode = EngineMode.HUM_CANCELLER
            )
        )
        assertFalse(
            AudioRoutingPolicy.shouldWarnBtPhaseDrift(
                outputRoute = OutputRoute.BLUETOOTH_A2DP,
                activeMode = EngineMode.MASKING
            )
        )
        assertFalse(
            AudioRoutingPolicy.shouldWarnBtPhaseDrift(
                outputRoute = OutputRoute.BLUETOOTH_A2DP,
                activeMode = EngineMode.PREVIEW_ONLY
            )
        )
        assertFalse(
            AudioRoutingPolicy.shouldWarnBtPhaseDrift(
                outputRoute = OutputRoute.NONE,
                activeMode = EngineMode.HUM_CANCELLER
            )
        )
    }

    @Test
    fun tabSwitchPreservesActiveMasking() {
        assertEquals(
            EngineMode.MASKING,
            AudioRoutingPolicy.resolvePostTabSwitchMode(EngineMode.MASKING)
        )
        assertEquals(
            EngineMode.HUM_CANCELLER,
            AudioRoutingPolicy.resolvePostTabSwitchMode(EngineMode.HUM_CANCELLER)
        )
        assertEquals(
            EngineMode.PREVIEW_ONLY,
            AudioRoutingPolicy.resolvePostTabSwitchMode(EngineMode.PREVIEW_ONLY)
        )
        assertEquals(
            EngineMode.STOPPED,
            AudioRoutingPolicy.resolvePostTabSwitchMode(EngineMode.STOPPED)
        )
    }

    @Test
    fun snapshotUsesStructuralEqualityForMaskerOutputBands() {
        val bandsA = floatArrayOf(0.2f, 0.4f, 0.6f)
        val bandsB = floatArrayOf(0.2f, 0.4f, 0.6f)
        val bandsC = floatArrayOf(0.2f, 0.5f, 0.6f)
        val drone = DroneDetection(frequencyHz = 60.0f, magnitudeDb = -42.0f, isSteady = true)
        val room = BandLevelsDb(lowDb = -50f, midDb = -55f, highDb = -60f)

        val first = AudioStatusSnapshot(
            mode = EngineMode.MASKING,
            outputRoute = OutputRoute.BLUETOOTH_A2DP,
            inputRoute = InputRoute.BUILTIN_MIC,
            roomBandsDb = room,
            maskerOutputBands = bandsA,
            detectedDrone = drone
        )
        val second = AudioStatusSnapshot(
            mode = EngineMode.MASKING,
            outputRoute = OutputRoute.BLUETOOTH_A2DP,
            inputRoute = InputRoute.BUILTIN_MIC,
            roomBandsDb = room,
            maskerOutputBands = bandsB,
            detectedDrone = drone
        )
        val third = AudioStatusSnapshot(
            mode = EngineMode.MASKING,
            outputRoute = OutputRoute.BLUETOOTH_A2DP,
            inputRoute = InputRoute.BUILTIN_MIC,
            roomBandsDb = room,
            maskerOutputBands = bandsC,
            detectedDrone = drone
        )

        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
        assertNotEquals(first, third)
    }

    @Test
    fun resolveModeAfterStopReturnsPreviewOnlyForInAppStopWhenUiVisible() {
        assertEquals(
            EngineMode.PREVIEW_ONLY,
            AudioRoutingPolicy.resolveModeAfterStop(
                uiVisible = true,
                micStaticFallbackActive = false,
                isFullStop = false
            )
        )
        assertEquals(
            EngineMode.STOPPED,
            AudioRoutingPolicy.resolveModeAfterStop(
                uiVisible = false,
                micStaticFallbackActive = false,
                isFullStop = false
            )
        )
        assertEquals(
            EngineMode.STOPPED,
            AudioRoutingPolicy.resolveModeAfterStop(
                uiVisible = true,
                micStaticFallbackActive = true,
                isFullStop = false
            )
        )
        assertEquals(
            EngineMode.STOPPED,
            AudioRoutingPolicy.resolveModeAfterStop(
                uiVisible = true,
                micStaticFallbackActive = false,
                isFullStop = true
            )
        )
        assertEquals(
            EngineMode.STOPPED,
            AudioRoutingPolicy.resolveModeAfterStop(
                uiVisible = false,
                micStaticFallbackActive = true,
                isFullStop = true
            )
        )
    }

    @Test
    fun isMicScanningActiveRequiresPermissionNoFallbackRunningModeAndInputRoute() {
        assertTrue(
            AudioRoutingPolicy.isMicScanningActive(
                hasMicPermission = true,
                snapshot = AudioStatusSnapshot(
                    mode = EngineMode.PREVIEW_ONLY,
                    inputRoute = InputRoute.BUILTIN_MIC
                )
            )
        )
        assertTrue(
            AudioRoutingPolicy.isMicScanningActive(
                hasMicPermission = true,
                snapshot = AudioStatusSnapshot(
                    mode = EngineMode.MASKING,
                    inputRoute = InputRoute.OTHER
                )
            )
        )
        assertFalse(
            AudioRoutingPolicy.isMicScanningActive(
                hasMicPermission = true,
                snapshot = AudioStatusSnapshot(
                    mode = EngineMode.STOPPED,
                    inputRoute = InputRoute.BUILTIN_MIC
                )
            )
        )
        assertFalse(
            AudioRoutingPolicy.isMicScanningActive(
                hasMicPermission = true,
                snapshot = AudioStatusSnapshot(
                    mode = EngineMode.PREVIEW_ONLY,
                    inputRoute = InputRoute.NONE
                )
            )
        )
        assertFalse(
            AudioRoutingPolicy.isMicScanningActive(
                hasMicPermission = true,
                snapshot = AudioStatusSnapshot(
                    mode = EngineMode.PREVIEW_ONLY,
                    inputRoute = InputRoute.BUILTIN_MIC,
                    micStaticFallbackActive = true
                )
            )
        )
        assertFalse(
            AudioRoutingPolicy.isMicScanningActive(
                hasMicPermission = false,
                snapshot = AudioStatusSnapshot(
                    mode = EngineMode.PREVIEW_ONLY,
                    inputRoute = InputRoute.BUILTIN_MIC
                )
            )
        )
    }
}
