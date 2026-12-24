package com.noisemask.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.noisemask.app.dsp.HumParams
import com.noisemask.app.dsp.MaskTexture
import com.noisemask.app.dsp.MaskerParams
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.quietMaskDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "quietmask_settings",
    corruptionHandler = PreferencesRepository.createCorruptionHandler()
)

data class UserSettings(
    val masker: MaskerParams = MaskerParams(),
    val hum: HumParams = HumParams()
)

class PreferencesRepository(private val dataStore: DataStore<Preferences>) {

    val settingsFlow: Flow<UserSettings> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs -> prefs.toUserSettings() }

    suspend fun updateMaskerParams(transform: (MaskerParams) -> MaskerParams) {
        dataStore.edit { prefs ->
            val updated = sanitizeMaskerParams(transform(prefs.toMaskerParams()))
            prefs[Keys.MASK_TEXTURE] = updated.texture.name
            prefs[Keys.MASK_BASE_FLOOR] = updated.baseFloor
            prefs[Keys.MASK_TRIGGER_THRESHOLD] = updated.triggerThreshold
            prefs[Keys.MASK_ADAPTIVE_BOOST] = updated.adaptiveBoost
            prefs[Keys.MASK_SAFETY_CEILING] = updated.safetyCeiling
        }
    }

    suspend fun updateHumParams(transform: (HumParams) -> HumParams) {
        dataStore.edit { prefs ->
            val updated = sanitizeHumParams(transform(prefs.toHumParams()))
            prefs[Keys.HUM_TARGET_FREQ_HZ] = updated.targetFreqHz
            prefs[Keys.HUM_PHASE_DEGREES] = updated.phaseDegrees
            prefs[Keys.HUM_CANCEL_GAIN] = updated.cancelGain
            prefs[Keys.HUM_INCLUDE_SECOND_HARMONIC] = updated.includeSecondHarmonic
        }
    }

    private fun Preferences.toUserSettings(): UserSettings {
        return UserSettings(
            masker = toMaskerParams(),
            hum = toHumParams()
        )
    }

    private fun Preferences.toMaskerParams(): MaskerParams {
        return sanitizeMaskerParams(
            MaskerParams(
                texture = parseTexture(this[Keys.MASK_TEXTURE]),
                baseFloor = this[Keys.MASK_BASE_FLOOR] ?: DEFAULT_MASKER.baseFloor,
                triggerThreshold = this[Keys.MASK_TRIGGER_THRESHOLD] ?: DEFAULT_MASKER.triggerThreshold,
                adaptiveBoost = this[Keys.MASK_ADAPTIVE_BOOST] ?: DEFAULT_MASKER.adaptiveBoost,
                safetyCeiling = this[Keys.MASK_SAFETY_CEILING] ?: DEFAULT_MASKER.safetyCeiling
            )
        )
    }

    private fun Preferences.toHumParams(): HumParams {
        return sanitizeHumParams(
            HumParams(
                targetFreqHz = this[Keys.HUM_TARGET_FREQ_HZ] ?: DEFAULT_HUM.targetFreqHz,
                phaseDegrees = this[Keys.HUM_PHASE_DEGREES] ?: DEFAULT_HUM.phaseDegrees,
                cancelGain = this[Keys.HUM_CANCEL_GAIN] ?: DEFAULT_HUM.cancelGain,
                includeSecondHarmonic = this[Keys.HUM_INCLUDE_SECOND_HARMONIC]
                    ?: DEFAULT_HUM.includeSecondHarmonic
            )
        )
    }

    private object Keys {
        val MASK_TEXTURE = stringPreferencesKey("mask_texture")
        val MASK_BASE_FLOOR = floatPreferencesKey("mask_base_floor")
        val MASK_TRIGGER_THRESHOLD = floatPreferencesKey("mask_trigger_threshold")
        val MASK_ADAPTIVE_BOOST = floatPreferencesKey("mask_adaptive_boost")
        val MASK_SAFETY_CEILING = floatPreferencesKey("mask_safety_ceiling")

        val HUM_TARGET_FREQ_HZ = floatPreferencesKey("hum_target_freq_hz")
        val HUM_PHASE_DEGREES = floatPreferencesKey("hum_phase_degrees")
        val HUM_CANCEL_GAIN = floatPreferencesKey("hum_cancel_gain")
        val HUM_INCLUDE_SECOND_HARMONIC = booleanPreferencesKey("hum_include_second_harmonic")
    }

    companion object {
        private val DEFAULT_MASKER = MaskerParams()
        private val DEFAULT_HUM = HumParams()

        private const val MIN_SAFETY_CEILING = 0.05f
        private const val MIN_HUM_FREQ_HZ = 40.0f
        private const val MAX_HUM_FREQ_HZ = 220.0f
        private const val FULL_CIRCLE_DEGREES = 360.0f

        fun create(context: Context): PreferencesRepository {
            return PreferencesRepository(context.applicationContext.quietMaskDataStore)
        }

        internal fun createCorruptionHandler(): ReplaceFileCorruptionHandler<Preferences> {
            return ReplaceFileCorruptionHandler { emptyPreferences() }
        }

        private fun parseTexture(raw: String?): MaskTexture {
            if (raw == null) return DEFAULT_MASKER.texture
            return runCatching { MaskTexture.valueOf(raw) }.getOrDefault(DEFAULT_MASKER.texture)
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
