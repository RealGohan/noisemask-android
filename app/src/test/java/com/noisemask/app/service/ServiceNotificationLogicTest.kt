package com.noisemask.app.service

import com.noisemask.app.audio.EngineMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceNotificationLogicTest {

    @Test
    fun buildNotificationSummaryReportsAdaptiveMaskingWhenUsingMic() {
        assertEquals(
            "Adaptive masking active (pure isolation)",
            ServiceNotificationCopy.buildNotificationSummary(
                mode = EngineMode.MASKING,
                micStaticFallback = false
            )
        )
    }

    @Test
    fun buildNotificationSummaryReportsStaticFallbackWhenBluetoothMicAvoided() {
        assertEquals(
            "Static floor masking (BT mic override avoided)",
            ServiceNotificationCopy.buildNotificationSummary(
                mode = EngineMode.MASKING,
                micStaticFallback = true
            )
        )
    }

    @Test
    fun buildNotificationSummaryReportsExperimentalHumCancellerRegardlessOfFallback() {
        assertEquals(
            "Experimental hum canceller active",
            ServiceNotificationCopy.buildNotificationSummary(
                mode = EngineMode.HUM_CANCELLER,
                micStaticFallback = false
            )
        )
        assertEquals(
            "Experimental hum canceller active",
            ServiceNotificationCopy.buildNotificationSummary(
                mode = EngineMode.HUM_CANCELLER,
                micStaticFallback = true
            )
        )
    }

    @Test
    fun buildNotificationSummaryReportsStoppedForInactiveModes() {
        assertEquals(
            "Masking stopped",
            ServiceNotificationCopy.buildNotificationSummary(
                mode = EngineMode.PREVIEW_ONLY,
                micStaticFallback = false
            )
        )
        assertEquals(
            "Masking stopped",
            ServiceNotificationCopy.buildNotificationSummary(
                mode = EngineMode.STOPPED,
                micStaticFallback = false
            )
        )
        assertEquals(
            "Masking stopped",
            ServiceNotificationCopy.buildNotificationSummary(
                mode = EngineMode.STOPPED,
                micStaticFallback = true
            )
        )
    }

    @Test
    fun actionForModeMapsEachModeToServiceAction() {
        assertEquals(
            ServiceActions.ACTION_START_MASKING,
            ServiceNotificationCopy.actionForMode(EngineMode.MASKING)
        )
        assertEquals(
            ServiceActions.ACTION_START_HUM,
            ServiceNotificationCopy.actionForMode(EngineMode.HUM_CANCELLER)
        )
        assertEquals(
            ServiceActions.ACTION_STOP,
            ServiceNotificationCopy.actionForMode(EngineMode.PREVIEW_ONLY)
        )
        assertEquals(
            ServiceActions.ACTION_STOP,
            ServiceNotificationCopy.actionForMode(EngineMode.STOPPED)
        )
    }

    @Test
    fun isActiveOutputModeMatchesOnlyPlaybackModes() {
        assertTrue(ServiceNotificationCopy.isActiveOutputMode(EngineMode.MASKING))
        assertTrue(ServiceNotificationCopy.isActiveOutputMode(EngineMode.HUM_CANCELLER))
        assertFalse(ServiceNotificationCopy.isActiveOutputMode(EngineMode.PREVIEW_ONLY))
        assertFalse(ServiceNotificationCopy.isActiveOutputMode(EngineMode.STOPPED))
    }

    @Test
    fun serviceActionsExposeDistinctStopAndNotificationStopValues() {
        val actions = setOf(
            ServiceActions.ACTION_START_MASKING,
            ServiceActions.ACTION_START_HUM,
            ServiceActions.ACTION_STOP,
            ServiceActions.ACTION_NOTIFICATION_STOP
        )
        assertEquals(4, actions.size)
        assertTrue(actions.all { it.isNotBlank() })
    }
}
