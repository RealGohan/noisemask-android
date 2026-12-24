package com.noisemask.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.noisemask.app.dsp.HumParams
import com.noisemask.app.dsp.MaskTexture
import com.noisemask.app.dsp.MaskerParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PreferencesRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun emptyStoreEmitsSpecDefaults() = runTest {
        val storeFile = tempFolder.newFile("empty_settings.preferences_pb")
        storeFile.delete()

        withDataStore(storeFile) { dataStore ->
            val repo = PreferencesRepository(dataStore)
            val settings = repo.settingsFlow.first()

            assertEquals(MaskTexture.BROWN, settings.masker.texture)
            assertEquals(0.30f, settings.masker.baseFloor, 1e-6f)
            assertEquals(0.45f, settings.masker.triggerThreshold, 1e-6f)
            assertEquals(0.65f, settings.masker.adaptiveBoost, 1e-6f)
            assertEquals(0.75f, settings.masker.safetyCeiling, 1e-6f)

            assertEquals(60.0f, settings.hum.targetFreqHz, 1e-6f)
            assertEquals(180f, settings.hum.phaseDegrees, 1e-6f)
            assertEquals(0.20f, settings.hum.cancelGain, 1e-6f)
            assertFalse(settings.hum.includeSecondHarmonic)
        }
    }

    @Test
    fun updatesPersistAcrossRepositoryInstances() = runTest {
        val storeFile = tempFolder.newFile("persisted_settings.preferences_pb")
        storeFile.delete()

        val expectedMasker = MaskerParams(
            texture = MaskTexture.RAIN,
            baseFloor = 0.42f,
            triggerThreshold = 0.58f,
            adaptiveBoost = 0.80f,
            safetyCeiling = 0.85f
        )
        val expectedHum = HumParams(
            targetFreqHz = 120.0f,
            phaseDegrees = 270.0f,
            cancelGain = 0.35f,
            includeSecondHarmonic = true
        )

        withDataStore(storeFile) { dataStore ->
            val repo = PreferencesRepository(dataStore)
            repo.updateMaskerParams { expectedMasker }
            repo.updateHumParams { expectedHum }
        }

        withDataStore(storeFile) { reopenedDataStore ->
            val reopenedRepo = PreferencesRepository(reopenedDataStore)
            val settings = reopenedRepo.settingsFlow.first()

            assertEquals(expectedMasker, settings.masker)
            assertEquals(expectedHum, settings.hum)
        }
    }

    @Test
    fun clampsOutOfRangeValues() = runTest {
        val storeFile = tempFolder.newFile("clamped_settings.preferences_pb")
        storeFile.delete()

        withDataStore(storeFile) { dataStore ->
            val repo = PreferencesRepository(dataStore)

            repo.updateMaskerParams {
                it.copy(
                    baseFloor = -0.25f,
                    triggerThreshold = 1.5f,
                    adaptiveBoost = -1.0f,
                    safetyCeiling = 2.0f
                )
            }
            repo.updateHumParams {
                it.copy(
                    targetFreqHz = 500f,
                    phaseDegrees = -45f,
                    cancelGain = 1.8f,
                    includeSecondHarmonic = true
                )
            }

            val settings = repo.settingsFlow.first()
            assertEquals(0.0f, settings.masker.baseFloor, 1e-6f)
            assertEquals(1.0f, settings.masker.triggerThreshold, 1e-6f)
            assertEquals(0.0f, settings.masker.adaptiveBoost, 1e-6f)
            assertEquals(1.0f, settings.masker.safetyCeiling, 1e-6f)

            assertEquals(220.0f, settings.hum.targetFreqHz, 1e-6f)
            assertEquals(315.0f, settings.hum.phaseDegrees, 1e-6f)
            assertEquals(1.0f, settings.hum.cancelGain, 1e-6f)
            assertTrue(settings.hum.includeSecondHarmonic)
        }
    }

    @Test
    fun sanitizesNonFiniteAndLowerBoundValues() = runTest {
        val storeFile = tempFolder.newFile("sanitized_settings.preferences_pb")
        storeFile.delete()

        withDataStore(storeFile) { dataStore ->
            val repo = PreferencesRepository(dataStore)

            repo.updateMaskerParams {
                MaskerParams(
                    texture = MaskTexture.PINK,
                    baseFloor = Float.NaN,
                    triggerThreshold = Float.POSITIVE_INFINITY,
                    adaptiveBoost = Float.NEGATIVE_INFINITY,
                    safetyCeiling = 0.01f
                )
            }
            repo.updateHumParams {
                HumParams(
                    targetFreqHz = 10.0f,
                    phaseDegrees = 360.0f,
                    cancelGain = Float.NaN,
                    includeSecondHarmonic = false
                )
            }

            val afterLowerAndNaN = repo.settingsFlow.first()
            assertEquals(MaskTexture.PINK, afterLowerAndNaN.masker.texture)
            assertEquals(0.30f, afterLowerAndNaN.masker.baseFloor, 1e-6f)
            assertEquals(0.45f, afterLowerAndNaN.masker.triggerThreshold, 1e-6f)
            assertEquals(0.65f, afterLowerAndNaN.masker.adaptiveBoost, 1e-6f)
            assertEquals(0.05f, afterLowerAndNaN.masker.safetyCeiling, 1e-6f)

            assertEquals(40.0f, afterLowerAndNaN.hum.targetFreqHz, 1e-6f)
            assertEquals(0.0f, afterLowerAndNaN.hum.phaseDegrees, 1e-6f)
            assertEquals(0.20f, afterLowerAndNaN.hum.cancelGain, 1e-6f)
            assertFalse(afterLowerAndNaN.hum.includeSecondHarmonic)

            repo.updateMaskerParams { it.copy(safetyCeiling = Float.NaN) }
            repo.updateHumParams {
                it.copy(
                    targetFreqHz = Float.POSITIVE_INFINITY,
                    phaseDegrees = Float.NEGATIVE_INFINITY
                )
            }

            val afterMoreNonFinite = repo.settingsFlow.first()
            assertEquals(0.75f, afterMoreNonFinite.masker.safetyCeiling, 1e-6f)
            assertEquals(60.0f, afterMoreNonFinite.hum.targetFreqHz, 1e-6f)
            assertEquals(180.0f, afterMoreNonFinite.hum.phaseDegrees, 1e-6f)
        }
    }

    @Test
    fun corruptStoredValuesFallbackAndSanitizeOnRead() = runTest {
        val storeFile = tempFolder.newFile("corrupt_settings.preferences_pb")
        storeFile.delete()

        withDataStore(storeFile) { dataStore ->
            dataStore.edit { prefs ->
                prefs[stringPreferencesKey("mask_texture")] = "INVALID_TEXTURE"
                prefs[floatPreferencesKey("mask_base_floor")] = Float.NaN
                prefs[floatPreferencesKey("mask_safety_ceiling")] = 0.0f
                prefs[floatPreferencesKey("hum_target_freq_hz")] = 999.0f
                prefs[floatPreferencesKey("hum_phase_degrees")] = -90.0f
            }

            val repo = PreferencesRepository(dataStore)
            val settings = repo.settingsFlow.first()

            assertEquals(MaskTexture.BROWN, settings.masker.texture)
            assertEquals(0.30f, settings.masker.baseFloor, 1e-6f)
            assertEquals(0.05f, settings.masker.safetyCeiling, 1e-6f)
            assertEquals(220.0f, settings.hum.targetFreqHz, 1e-6f)
            assertEquals(270.0f, settings.hum.phaseDegrees, 1e-6f)
        }
    }

    @Test
    fun corruptionHandlerRecoversCorruptProtoFileToDefaults() = runTest {
        val storeFile = tempFolder.newFile("corrupt_proto.preferences_pb")
        storeFile.writeBytes(byteArrayOf(0x00, 0x01, 0x7F, 0xFF.toByte(), 0x42, 0x13))

        withDataStore(storeFile) { dataStore ->
            val repo = PreferencesRepository(dataStore)
            val recovered = repo.settingsFlow.first()

            assertEquals(UserSettings(), recovered)

            repo.updateMaskerParams { it.copy(texture = MaskTexture.PINK) }
            val updated = repo.settingsFlow.first()
            assertEquals(MaskTexture.PINK, updated.masker.texture)
        }
    }

    private suspend fun <T> withDataStore(
        file: File,
        block: suspend (DataStore<Preferences>) -> T
    ): T {
        val job = SupervisorJob()
        val scope = CoroutineScope(Dispatchers.IO + job)
        return try {
            val dataStore = PreferenceDataStoreFactory.create(
                corruptionHandler = PreferencesRepository.createCorruptionHandler(),
                scope = scope,
                produceFile = { file }
            )
            block(dataStore)
        } finally {
            job.cancelAndJoin()
        }
    }
}
