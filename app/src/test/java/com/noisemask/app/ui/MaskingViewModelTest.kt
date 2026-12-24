package com.noisemask.app.ui

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.noisemask.app.audio.AudioStatusSnapshot
import com.noisemask.app.audio.EngineMode
import com.noisemask.app.audio.OutputRoute
import com.noisemask.app.data.PreferencesRepository
import com.noisemask.app.data.UserSettings
import com.noisemask.app.dsp.DroneDetection
import com.noisemask.app.dsp.HumParams
import com.noisemask.app.dsp.MaskTexture
import com.noisemask.app.dsp.MaskerParams
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MaskingViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun toggleMaskingWithoutHeadphonesShowsPromptInsteadOfStarting() = runTest(testDispatcher) {
        withRepository("no_headphones.preferences_pb") { repo ->
            val controller = FakeMaskingController(
                AudioStatusSnapshot(
                    mode = EngineMode.STOPPED,
                    outputRoute = OutputRoute.NONE
                )
            )
            withViewModel(repo, controller) { viewModel ->
                advanceUntilIdle()

                viewModel.toggleMasking()
                advanceUntilIdle()

                assertTrue(viewModel.uiState.value.needsHeadphonePrompt)
                assertEquals(0, controller.startMaskingCalls)
                assertEquals(0, controller.stopCalls)

                // Connecting headphones clears the prompt automatically.
                controller.emit(AudioStatusSnapshot(mode = EngineMode.STOPPED, outputRoute = OutputRoute.WIRED))
                advanceUntilIdle()
                assertFalse(viewModel.uiState.value.needsHeadphonePrompt)
            }
        }
    }

    @Test
    fun lockDetectedDroneCopiesRounded01HzToTargetFreq() = runTest(testDispatcher) {
        withRepository("lock_drone.preferences_pb") { repo ->
            val controller = FakeMaskingController(
                AudioStatusSnapshot(
                    mode = EngineMode.PREVIEW_ONLY,
                    outputRoute = OutputRoute.WIRED,
                    detectedDrone = DroneDetection(
                        frequencyHz = 59.94f,
                        magnitudeDb = -24f,
                        isSteady = true
                    )
                )
            )
            withViewModel(repo, controller) { viewModel ->
                advanceUntilIdle()

                viewModel.lockDetectedDrone()
                advanceUntilIdle()

                assertEquals(59.9f, viewModel.uiState.value.settings.hum.targetFreqHz, 1e-5f)
                val persisted = awaitSettings(repo) { it.hum.targetFreqHz == 59.9f }
                assertEquals(59.9f, persisted.hum.targetFreqHz, 1e-5f)
                assertEquals(59.9f, controller.lastHumParams?.targetFreqHz)
            }
        }
    }

    @Test
    fun nudgeFrequencyAndPhaseClampAndWrap() = runTest(testDispatcher) {
        withRepository("nudge_clamp_wrap.preferences_pb") { repo ->
            repo.updateHumParams {
                HumParams(
                    targetFreqHz = 220.0f,
                    phaseDegrees = 2.0f,
                    cancelGain = 0.25f,
                    includeSecondHarmonic = false
                )
            }
            val controller = FakeMaskingController(
                AudioStatusSnapshot(mode = EngineMode.PREVIEW_ONLY, outputRoute = OutputRoute.WIRED)
            )
            withViewModel(repo, controller) { viewModel ->
                advanceUntilIdle()
                awaitUiState(viewModel) {
                    it.settings.hum.targetFreqHz == 220.0f && it.settings.hum.phaseDegrees == 2.0f
                }

                viewModel.nudgeFrequency(0.1f)
                advanceUntilIdle()
                assertEquals(220.0f, viewModel.uiState.value.settings.hum.targetFreqHz, 1e-5f)

                viewModel.nudgeFrequency(-0.1f)
                advanceUntilIdle()
                assertEquals(219.9f, viewModel.uiState.value.settings.hum.targetFreqHz, 1e-5f)

                viewModel.updateHumParams { it.copy(targetFreqHz = 40.0f) }
                advanceUntilIdle()
                viewModel.nudgeFrequency(-0.1f)
                advanceUntilIdle()
                assertEquals(40.0f, viewModel.uiState.value.settings.hum.targetFreqHz, 1e-5f)

                viewModel.nudgePhase(-5f)
                advanceUntilIdle()
                assertEquals(357.0f, viewModel.uiState.value.settings.hum.phaseDegrees, 1e-5f)
                val persistedAfterMinus = awaitSettings(repo) { it.hum.phaseDegrees == 357.0f }
                assertEquals(357.0f, persistedAfterMinus.hum.phaseDegrees, 1e-5f)

                viewModel.nudgePhase(5f)
                advanceUntilIdle()
                assertEquals(2.0f, viewModel.uiState.value.settings.hum.phaseDegrees, 1e-5f)
                val persistedAfterPlus = awaitSettings(repo) { it.hum.phaseDegrees == 2.0f }
                assertEquals(2.0f, persistedAfterPlus.hum.phaseDegrees, 1e-5f)
            }
        }
    }

    @Test
    fun switchingTabsPreservesActiveMasking() = runTest(testDispatcher) {
        withRepository("switch_tabs.preferences_pb") { repo ->
            val controller = FakeMaskingController(
                AudioStatusSnapshot(
                    mode = EngineMode.MASKING,
                    outputRoute = OutputRoute.BLUETOOTH_A2DP
                )
            )
            withViewModel(repo, controller) { viewModel ->
                advanceUntilIdle()

                viewModel.selectTab(AppTab.HUM_LAB)
                advanceUntilIdle()

                assertEquals(AppTab.HUM_LAB, viewModel.uiState.value.selectedTab)
                assertEquals(EngineMode.MASKING, viewModel.uiState.value.audio.mode)
                assertEquals(0, controller.stopCalls)
            }
        }
    }

    @Test
    fun updateMaskerParamsPersistsAndForwardsToController() = runTest(testDispatcher) {
        withRepository("masker_params.preferences_pb") { repo ->
            val controller = FakeMaskingController(
                AudioStatusSnapshot(mode = EngineMode.MASKING, outputRoute = OutputRoute.WIRED)
            )
            withViewModel(repo, controller) { viewModel ->
                advanceUntilIdle()

                viewModel.updateMaskerParams {
                    MaskerParams(
                        texture = MaskTexture.RAIN,
                        baseFloor = 0.45f,
                        triggerThreshold = 0.60f,
                        adaptiveBoost = 0.80f,
                        safetyCeiling = 0.01f // clamped to 0.05f
                    )
                }
                advanceUntilIdle()

                val expected = MaskerParams(
                    texture = MaskTexture.RAIN,
                    baseFloor = 0.45f,
                    triggerThreshold = 0.60f,
                    adaptiveBoost = 0.80f,
                    safetyCeiling = 0.05f
                )
                assertEquals(expected, viewModel.uiState.value.settings.masker)
                val persisted = awaitSettings(repo) { it.masker == expected }
                assertEquals(expected, persisted.masker)
                assertEquals(expected, controller.lastMaskerParams)
            }
        }
    }

    @Test
    fun toggleHumCancellerWithoutHeadphonesShowsPromptInsteadOfStarting() = runTest(testDispatcher) {
        withRepository("hum_no_headphones.preferences_pb") { repo ->
            val controller = FakeMaskingController(
                AudioStatusSnapshot(
                    mode = EngineMode.STOPPED,
                    outputRoute = OutputRoute.NONE
                )
            )
            withViewModel(repo, controller) { viewModel ->
                advanceUntilIdle()

                viewModel.toggleHumCanceller()
                advanceUntilIdle()

                assertTrue(viewModel.uiState.value.needsHeadphonePrompt)
                assertEquals(0, controller.startHumCalls)
                assertEquals(0, controller.stopCalls)
            }
        }
    }

    @Test
    fun sliderPreviewUpdatesLiveWithoutPersistingUntilCommit() = runTest(testDispatcher) {
        withCountingRepository("slider_preview.preferences_pb") { repo, store ->
            val controller = FakeMaskingController(
                AudioStatusSnapshot(mode = EngineMode.MASKING, outputRoute = OutputRoute.WIRED)
            )
            withViewModel(repo, controller) { viewModel ->
                advanceUntilIdle()
                awaitUiState(viewModel) { it.settings.masker.baseFloor == 0.30f }

                // Simulate 20 rapid slider drag frames on MaskingTab.
                for (step in 1..20) {
                    val value = (step / 25f).coerceIn(0f, 1f)
                    viewModel.updateMaskerParams(persist = false) { it.copy(baseFloor = value) }
                    advanceUntilIdle()
                }
                assertEquals(0.80f, viewModel.uiState.value.settings.masker.baseFloor, 1e-5f)
                assertEquals(0.80f, controller.lastMaskerParams?.baseFloor)
                assertEquals(0, store.updateDataCalls.get())
                assertEquals(0.30f, repo.settingsFlow.first().masker.baseFloor, 1e-5f)

                // A discrete Hum write emitting settingsFlow must not revert the in-progress masker preview.
                viewModel.updateHumParams(persist = true) { it.copy(phaseDegrees = 123f) }
                advanceUntilIdle()
                awaitSettings(repo) { it.hum.phaseDegrees == 123f }
                advanceUntilIdle()
                assertEquals(1, store.updateDataCalls.get())
                assertEquals(0.80f, viewModel.uiState.value.settings.masker.baseFloor, 1e-5f)
                assertEquals(0.30f, repo.settingsFlow.first().masker.baseFloor, 1e-5f)

                // Releasing the slider commits the latest masker value in a single write.
                viewModel.commitMaskerParams()
                advanceUntilIdle()
                val persisted = awaitSettings(repo) { it.masker.baseFloor == 0.80f }
                assertEquals(0.80f, persisted.masker.baseFloor, 1e-5f)
                assertEquals(2, store.updateDataCalls.get())

                // Verify Hum slider previews also defer disk writes until commitHumParams().
                for (freq in listOf(61.0f, 62.5f, 64.0f, 65.5f)) {
                    viewModel.updateHumParams(persist = false) { it.copy(targetFreqHz = freq) }
                    advanceUntilIdle()
                }
                assertEquals(65.5f, viewModel.uiState.value.settings.hum.targetFreqHz, 1e-5f)
                assertEquals(65.5f, controller.lastHumParams?.targetFreqHz)
                assertEquals(2, store.updateDataCalls.get())

                viewModel.commitHumParams()
                advanceUntilIdle()
                val persistedHum = awaitSettings(repo) { it.hum.targetFreqHz == 65.5f }
                assertEquals(65.5f, persistedHum.hum.targetFreqHz, 1e-5f)
                assertEquals(3, store.updateDataCalls.get())
            }
        }
    }

    @Test
    fun rapidHumCommitsCoalesceToLatestValue() = runTest(testDispatcher) {
        val firstWriteEntered = CompletableDeferred<Unit>()
        val releaseFirstWrite = CompletableDeferred<Unit>()
        withCountingRepository(
            fileName = "coalesce_hum.preferences_pb",
            firstWriteStarted = firstWriteEntered,
            firstWriteGate = releaseFirstWrite
        ) { repo, store ->
            val controller = FakeMaskingController(
                AudioStatusSnapshot(mode = EngineMode.HUM_CANCELLER, outputRoute = OutputRoute.WIRED)
            )
            withViewModel(repo, controller) { viewModel ->
                advanceUntilIdle()

                viewModel.updateHumParams(persist = true) { it.copy(targetFreqHz = 50.0f) }
                advanceUntilIdle()
                withContext(Dispatchers.IO) {
                    withTimeout(5_000L) { firstWriteEntered.await() }
                }

                // Queue multiple commits while the first disk write is in flight.
                viewModel.updateHumParams(persist = true) { it.copy(targetFreqHz = 60.0f) }
                viewModel.updateHumParams(persist = true) { it.copy(targetFreqHz = 70.0f) }
                viewModel.updateHumParams(persist = true) { it.copy(targetFreqHz = 80.0f) }
                viewModel.updateHumParams(persist = true) { it.copy(targetFreqHz = 95.0f) }
                assertEquals(95.0f, viewModel.uiState.value.settings.hum.targetFreqHz, 1e-5f)
                assertEquals(95.0f, controller.lastHumParams?.targetFreqHz)

                releaseFirstWrite.complete(Unit)
                advanceUntilIdle()

                val persisted = awaitSettings(repo) { it.hum.targetFreqHz == 95.0f }
                assertEquals(95.0f, persisted.hum.targetFreqHz, 1e-5f)
                assertEquals(2, store.updateDataCalls.get())
            }
        }
    }

    @Test
    fun phaseSliderMaxDoesNotWrapToZeroAndNudgesWrapAcrossBoundary() = runTest(testDispatcher) {
        withRepository("phase_slider_max.preferences_pb") { repo ->
            val controller = FakeMaskingController(
                AudioStatusSnapshot(mode = EngineMode.HUM_CANCELLER, outputRoute = OutputRoute.WIRED)
            )
            withViewModel(repo, controller) { viewModel ->
                advanceUntilIdle()
                assertEquals(359.0f, MaskingViewModel.MAX_PHASE_SLIDER_DEGREES, 1e-5f)

                viewModel.updateHumParams(persist = false) {
                    it.copy(phaseDegrees = MaskingViewModel.MAX_PHASE_SLIDER_DEGREES)
                }
                advanceUntilIdle()
                assertEquals(359.0f, viewModel.uiState.value.settings.hum.phaseDegrees, 1e-5f)
                assertEquals(359.0f, controller.lastHumParams?.phaseDegrees)

                viewModel.commitHumParams()
                advanceUntilIdle()
                val persistedMax = awaitSettings(repo) { it.hum.phaseDegrees == 359.0f }
                assertEquals(359.0f, persistedMax.hum.phaseDegrees, 1e-5f)

                viewModel.nudgePhase(5f)
                advanceUntilIdle()
                assertEquals(4.0f, viewModel.uiState.value.settings.hum.phaseDegrees, 1e-5f)

                viewModel.nudgePhase(-5f)
                advanceUntilIdle()
                assertEquals(359.0f, viewModel.uiState.value.settings.hum.phaseDegrees, 1e-5f)
            }
        }
    }

    private suspend fun withViewModel(
        repo: PreferencesRepository,
        controller: MaskingController,
        block: suspend (MaskingViewModel) -> Unit
    ) {
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return MaskingViewModel(repo, controller) as T
            }
        }
        val viewModel = ViewModelProvider(store, factory)[MaskingViewModel::class.java]
        try {
            block(viewModel)
        } finally {
            store.clear()
        }
    }

    private suspend fun awaitSettings(
        repo: PreferencesRepository,
        predicate: (UserSettings) -> Boolean
    ): UserSettings = withContext(Dispatchers.IO) {
        withTimeout(5_000L) {
            repo.settingsFlow.first(predicate)
        }
    }

    private suspend fun TestScope.awaitUiState(
        viewModel: MaskingViewModel,
        predicate: (QuietMaskUiState) -> Boolean
    ): QuietMaskUiState {
        val deadlineNanos = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadlineNanos) {
            advanceUntilIdle()
            val current = viewModel.uiState.value
            if (predicate(current)) return current
            withContext(Dispatchers.IO) { Thread.sleep(5L) }
        }
        error("Timed out waiting for uiState condition; last=${viewModel.uiState.value}")
    }

    private suspend fun TestScope.withRepository(
        fileName: String,
        block: suspend (PreferencesRepository) -> Unit
    ) {
        withCountingRepository(fileName) { repo, _ -> block(repo) }
    }

    private suspend fun TestScope.withCountingRepository(
        fileName: String,
        firstWriteStarted: CompletableDeferred<Unit>? = null,
        firstWriteGate: CompletableDeferred<Unit>? = null,
        block: suspend (PreferencesRepository, CountingDataStore) -> Unit
    ) {
        val storeFile: File = tempFolder.newFile(fileName)
        storeFile.delete()
        val job = SupervisorJob()
        val scope = CoroutineScope(Dispatchers.IO + job)
        try {
            val delegate: DataStore<Preferences> = PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { storeFile }
            )
            val countingStore = CountingDataStore(delegate, firstWriteStarted, firstWriteGate)
            block(PreferencesRepository(countingStore), countingStore)
        } finally {
            job.cancelAndJoin()
        }
    }

    private class CountingDataStore(
        private val delegate: DataStore<Preferences>,
        private val firstWriteStarted: CompletableDeferred<Unit>? = null,
        private val firstWriteGate: CompletableDeferred<Unit>? = null
    ) : DataStore<Preferences> {
        val updateDataCalls = AtomicInteger(0)

        override val data: Flow<Preferences>
            get() = delegate.data

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val callIndex = updateDataCalls.incrementAndGet()
            if (callIndex == 1 && firstWriteStarted != null && firstWriteGate != null) {
                firstWriteStarted.complete(Unit)
                firstWriteGate.await()
            }
            return delegate.updateData(transform)
        }
    }

    private class FakeMaskingController(
        initialSnapshot: AudioStatusSnapshot
    ) : MaskingController {
        private val _engineState = MutableStateFlow(initialSnapshot)
        override val engineState: StateFlow<AudioStatusSnapshot> = _engineState.asStateFlow()

        var startMaskingCalls = 0
            private set
        var startHumCalls = 0
            private set
        var stopCalls = 0
            private set
        var lastMaskerParams: MaskerParams? = null
            private set
        var lastHumParams: HumParams? = null
            private set

        fun emit(snapshot: AudioStatusSnapshot) {
            _engineState.value = snapshot
        }

        override fun startMasking() {
            startMaskingCalls++
            _engineState.value = _engineState.value.copy(mode = EngineMode.MASKING)
        }

        override fun startHumCanceller() {
            startHumCalls++
            _engineState.value = _engineState.value.copy(mode = EngineMode.HUM_CANCELLER)
        }

        override fun stopActiveSession() {
            stopCalls++
            _engineState.value = _engineState.value.copy(mode = EngineMode.STOPPED)
        }

        override fun updateMaskerParams(params: MaskerParams) {
            lastMaskerParams = params
        }

        override fun updateHumParams(params: HumParams) {
            lastHumParams = params
        }
    }
}
