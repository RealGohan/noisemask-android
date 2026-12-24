# QuietMask Android Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build the native Kotlin Android app **QuietMask** with concurrent adaptive 3-band noise masking (`Pure Isolation`), an experimental one-shot periodic hum canceller (`Hum Lab`), stereo Bluetooth A2DP protection, and an Android 14/15 compliant foreground service.

**Architecture:** Pure-Kotlin DSP core (`dsp/`) decoupled from Android APIs for exhaustive JVM unit testing, coordinated by a routing-aware audio state machine and `AudioRecord`/`AudioTrack` engine (`audio/`) inside a `microphone|mediaPlayback` foreground service (`service/`), driven by a Jetpack Compose Material 3 two-tab UI (`ui/`) backed by Jetpack DataStore (`data/`).

**Tech Stack:** Kotlin 2.0.21, AGP 8.7.3, Gradle 8.9, JDK 17, Jetpack Compose (BOM 2024.12.00, Material 3), Coroutines, Jetpack DataStore Preferences, JUnit 4 + Kotlin Test, Android SDK API 35 (Min SDK 29).

**Spec:** [2026-12-25-noisemask-design.md](file:///C:/Users/RealGohan/.gemini/antigravity/scratch/noisemask-android/docs/superpowers/specs/2026-12-25-noisemask-design.md)

## Global Constraints

- Min SDK `29`, Compile/Target SDK `35`, JDK `17`, Gradle `8.9`, AGP `8.7.3`, Kotlin `2.0.21`, package `com.noisemask.app`.
- `dsp/` package must contain **zero** `android.*` imports so DSP algorithms run fast, deterministic JVM unit tests.
- `MaskingForegroundService` must declare `android:foregroundServiceType="microphone|mediaPlayback"` plus `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `RECORD_AUDIO`, and `POST_NOTIFICATIONS`.
- `AudioTrack` (`USAGE_MEDIA`, `CONTENT_TYPE_MUSIC`, `MODE_STREAM`) must **never** call `AudioManager.requestAudioFocus()`, allowing Android's mixer to layer output alongside Spotify/YouTube.
- `AudioRecord` must keep `AudioManager.mode` in `MODE_NORMAL` and request `AudioDeviceInfo.TYPE_BUILTIN_MIC` via `setPreferredDevice()`.
- Mic audio stays strictly in memory; only user settings persist via DataStore.
- UI copy must accurately describe Adaptive Masking as acoustic masking (not wave-cancelled silence) and warn about Bluetooth phase drift in `Hum Lab`.

## Review Focus

1. **Sharp 95+ dB impulse near phone mic (claps/keys):** Output must remain soft-clipped and hard-clamped strictly below `min(safetyCeiling, 0.85f)` without `NaN`, `Infinity`, or `Short` overflow wraparound. (Pinned in Task 3)
2. **All-zero silence / denormal PCM buffer input:** FFT analyzer and biquad filters must handle zero amplitude safely without `log10(0)` `-Infinity` or `NaN` poisoning subsequent frames. (Pinned in Tasks 2 and 3)
3. **Rapid slider drags / mode changes during live playback:** Phase accumulators, envelope followers, and biquad filters must remain continuous and thread-safe without clicks or races. (Pinned in Tasks 3 and 4)
4. **OEM HAL forcing `TYPE_BLUETOOTH_SCO` despite `TYPE_BUILTIN_MIC` hint:** Engine must immediately stop `AudioRecord`, drop into static `Base Floor` masking to restore stereo A2DP, and surface a warning banner. (Pinned in Task 6)
5. **No external headphones connected, headphone unplug (`ACTION_AUDIO_BECOMING_NOISY`), or phone call:** Starting without headphones is blocked; unplug or call immediately stops both `AudioTrack` and `AudioRecord` so speakers never emit masking noise and mic never stays open while paused. (Pinned in Tasks 6 and 7)

---

### File Structure Map

```text
noisemask-android/
├── build.gradle.kts
├── settings.gradle.kts
├── gradle/wrapper/gradle-wrapper.properties
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── res/values/strings.xml
│       │   └── java/com/noisemask/app/
│       │       ├── MainActivity.kt
│       │       ├── dsp/
│       │       │   ├── FftAnalyzer.kt
│       │       │   ├── AdaptiveMaskerSynth.kt
│       │       │   └── PeriodicHumSynth.kt
│       │       ├── data/
│       │       │   └── PreferencesRepository.kt
│       │       ├── audio/
│       │       │   ├── AudioRoutingPolicy.kt
│       │       │   └── AudioEngine.kt
│       │       ├── service/
│       │       │   └── MaskingForegroundService.kt
│       │       └── ui/
│       │           ├── MaskingViewModel.kt
│       │           ├── QuietMaskTheme.kt
│       │           ├── QuietMaskScreen.kt
│       │           ├── MaskingTab.kt
│       │           └── HumLabTab.kt
│       └── test/java/com/noisemask/app/
│           ├── dsp/FftAnalyzerTest.kt
│           ├── dsp/AdaptiveMaskerSynthTest.kt
│           ├── dsp/PeriodicHumSynthTest.kt
│           ├── data/PreferencesRepositoryTest.kt
│           ├── audio/AudioRoutingPolicyTest.kt
│           └── ui/MaskingViewModelTest.kt
```

---

### Task 1: Android SDK Toolchain, Gradle Project Scaffolding & Manifest

**Files:**
- Create: `C:\Android\Sdk` (if missing: `platform-tools`, `platforms;android-35`, `build-tools;35.0.0`)
- Create: `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `local.properties`
- Create: `gradle/wrapper/gradle-wrapper.properties`, `gradlew.bat` (bootstrapped from cached Gradle `8.9`)
- Create: `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/values/strings.xml`, `app/src/main/java/com/noisemask/app/MainActivity.kt`

**Interfaces:**
- Produces: Compilable Gradle Android module `com.noisemask.app` targeting SDK 35 with Compose BOM `2024.12.00`, Coroutines, DataStore Preferences, and JUnit 4 test runner.

- [ ] **Step 1: Initialize git repo and commit the approved spec**

Run in `C:\Users\RealGohan\.gemini\antigravity\scratch\noisemask-android`:
```powershell
git init
git add docs/superpowers/specs/2026-12-25-noisemask-design.md docs/superpowers/plans/2026-12-25-noisemask-android.md
git commit -m "docs: add QuietMask design spec and implementation plan"
```

- [ ] **Step 2: Ensure Android SDK 35 is installed at `C:\Android\Sdk` and Gradle 8.9 wrapper exists**

If `C:\Android\Sdk\platforms\android-35` is missing, download official Google `commandlinetools-win` into `C:\Android\Sdk\cmdline-tools\latest`, accept licenses, and install `"platform-tools"`, `"platforms;android-35"`, `"build-tools;35.0.0"`. Bootstrap `gradlew.bat` + `gradle/wrapper/gradle-wrapper.jar` using the cached Gradle `8.9` distribution under `$env:USERPROFILE\.gradle\wrapper\dists\gradle-8.9-bin`.

- [ ] **Step 3: Create Gradle configuration, `AndroidManifest.xml`, and minimal `MainActivity.kt`**

Configure:
- `AGP 8.7.3`, `Kotlin 2.0.21`, `org.jetbrains.kotlin.plugin.compose` `2.0.21`, `compose-bom:2024.12.00`, `datastore-preferences:1.1.1`, `kotlinx-coroutines-android:1.9.0`, `lifecycle-viewmodel-compose:2.8.7`, `material-icons-extended`, `junit:4.13.2`, `kotlinx-coroutines-test:1.9.0`.
- `AndroidManifest.xml` permissions: `RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `POST_NOTIFICATIONS`. Declare `MainActivity` (`launchMode="singleTop"`) and `.service.MaskingForegroundService` (`android:foregroundServiceType="microphone|mediaPlayback"`, `android:exported="false"`).
- `local.properties` (`sdk.dir=C:\\Android\\Sdk`, excluded in `.gitignore`).

- [ ] **Step 4: Verify empty project builds and passes test harness**

Run: `.\gradlew.bat testDebugUnitTest assembleDebug`
Expected: `BUILD SUCCESSFUL` and `app\build\outputs\apk\debug\app-debug.apk` exists.

- [ ] **Step 5: Commit**

```powershell
git add .gitignore settings.gradle.kts build.gradle.kts gradle.properties gradle/ gradlew gradlew.bat app/
git commit -m "chore: scaffold QuietMask Android Gradle project"
```

---

### Task 2: Pure-Kotlin FFT Analyzer & Steady-Drone Detector

**Files:**
- Create: `app/src/main/java/com/noisemask/app/dsp/FftAnalyzer.kt`
- Test: `app/src/test/java/com/noisemask/app/dsp/FftAnalyzerTest.kt`

**Interfaces:**
- Produces:
  - `data class BandLevelsDb(val lowDb: Float, val midDb: Float, val highDb: Float)`
  - `data class DroneDetection(val frequencyHz: Float, val magnitudeDb: Float, val isSteady: Boolean)`
  - `data class AnalysisResult(val bands: BandLevelsDb, val drone: DroneDetection?)`
  - `class FftAnalyzer(val sampleRate: Int = 48000, val fftSize: Int = 2048)` with `fun analyzeFrame(samples: FloatArray): AnalysisResult` and `fun reset()`

- [ ] **Step 1: Write failing tests in `FftAnalyzerTest.kt`**

Test cases:
- `silenceInputReturnsSafeFloorWithoutNaN`: all-zero `FloatArray(2048)` yields finite `BandLevelsDb` `<= -100f` and `drone == null`.
- `bandSeparationRoutesLowMidHighTones`: 120 Hz sine spikes `lowDb` > `midDb + 20f` and `highDb + 20f`; 1,000 Hz spikes `midDb`; 4,500 Hz spikes `highDb`.
- `parabolicInterpolationResolvesSubBinDroneFrequency`: feeding 1.6 s of consecutive 50%-hop frames of a `60.3f` Hz tone returns `drone != null`, `abs(drone.frequencyHz - 60.3f) < 0.35f`, and `drone.isSteady == true`.
- `sweepingChirpToneIsNotMarkedSteady`: feeding a tone stepping `50 Hz -> 140 Hz` across frames sets `isSteady == false`.

- [ ] **Step 2: Run test to verify it fails**

Run: `.\gradlew.bat testDebugUnitTest --tests "com.noisemask.app.dsp.FftAnalyzerTest"`
Expected: FAIL with unresolved reference `FftAnalyzer`.

- [ ] **Step 3: Implement `FftAnalyzer.kt`**

Implement Hann-windowed radix-2 Cooley-Tukey FFT (`2048` bins), power-summed band RMS converted to dBFS with `-120f` floor clamp (`max(rms, 1e-6f)`), parabolic peak interpolation over `40..220 Hz` bins, and a rolling steadiness ring buffer (~1.5 s window at ~46.9 Hz hop rate -> ~70 frames, steady when peak stays within `±1.0 Hz` and ≥10 dB above low-band median for ≥75% of recent frames).

- [ ] **Step 4: Run tests to verify pass**

Run: `.\gradlew.bat testDebugUnitTest --tests "com.noisemask.app.dsp.FftAnalyzerTest"`
Expected: PASS (4 tests passing).

- [ ] **Step 5: Commit**

```powershell
git add app/src/main/java/com/noisemask/app/dsp/FftAnalyzer.kt app/src/test/java/com/noisemask/app/dsp/FftAnalyzerTest.kt
git commit -m "feat(dsp): add FFT 3-band analyzer and steady drone detector"
```

---

### Task 3: Adaptive 3-Band Noise Masker Synthesizer (Pure Isolation)

**Files:**
- Create: `app/src/main/java/com/noisemask/app/dsp/AdaptiveMaskerSynth.kt`
- Test: `app/src/test/java/com/noisemask/app/dsp/AdaptiveMaskerSynthTest.kt`

**Interfaces:**
- Consumes: `BandLevelsDb` from `FftAnalyzer.kt`
- Produces:
  - `enum class MaskTexture { BROWN, PINK, RAIN }`
  - `data class MaskerParams(val texture: MaskTexture = MaskTexture.BROWN, val baseFloor: Float = 0.30f, val triggerThreshold: Float = 0.45f, val adaptiveBoost: Float = 0.65f, val safetyCeiling: Float = 0.75f)`
  - `data class MaskerMeterState(val bandOutputLevels: BandLevelsDb)` (normalized `0f..1f` or dB-mapped `0f..1f` per band for UI meters)
  - `class AdaptiveMaskerSynth(val sampleRate: Int = 48000)` with:
    - `fun updateParams(params: MaskerParams)`
    - `fun updateAmbientBands(bands: BandLevelsDb)`
    - `fun renderStereoBlock(outInterleavedPcm: ShortArray, frameCount: Int): FloatArray` (returns 3 normalized band output levels `[low, mid, high]` in `0f..1f`, zero allocations inside audio loop)

- [ ] **Step 1: Write failing tests in `AdaptiveMaskerSynthTest.kt`**

Test cases:
- `quietAmbientStaysNearBaseFloor`: feeding `-90f` dBFS bands produces steady low output proportional to `baseFloor`, strictly `< safetyCeiling`.
- `midAndLowSpikesBoostCorrespondingMaskerBands`: feeding `-20f` dBFS mid/low spikes lifts output RMS significantly over quiet baseline (`Pure Isolation`, no speech dip).
- `sharpImpulseAboveFullScaleIsStrictlyClamped`: feeding `+10f` dBFS / `0f` dBFS extreme bands with `adaptiveBoost = 1f`, `safetyCeiling = 0.60f` keeps every single `Short` sample `abs(sample / 32767f) <= 0.601f` and capped globally below `0.85f`.
- `nanAmbientInputsProduceFiniteSamples`: feeding `Float.NaN` / `Float.NEGATIVE_INFINITY` bands produces valid finite output with no `NaN` propagation.
- `stereoChannelsAreDecorrelated`: L/R channels of rendered stereo block have Pearson correlation `< 0.6f` while maintaining balanced RMS (`abs(rmsL - rmsR) / rmsL < 0.25f`).
- `texturesProduceDistinctSpectralProfiles`: `BROWN` has higher low-to-high energy ratio than `PINK` and `RAIN`.

- [ ] **Step 2: Run test to verify it fails**

Run: `.\gradlew.bat testDebugUnitTest --tests "com.noisemask.app.dsp.AdaptiveMaskerSynthTest"`
Expected: FAIL with unresolved reference `AdaptiveMaskerSynth`.

- [ ] **Step 3: Implement `AdaptiveMaskerSynth.kt`**

Implement zero-allocation real-time stereo noise synthesis:
- Independent L/R xorshift PRNGs -> Paul Kellet pink filter + leaky-integrator brown filter + slow rain-droplet amplitude modulation (`RAIN`), blended with subtle cross-feed (`0.15f`) for natural width.
- Three parallel biquad bandpass/shelf stages per channel (`Low 40–250 Hz`, `Mid 250–2000 Hz`, `High 2000–8000 Hz`).
- Fixed dBFS baselines (`-55f`, `-58f`, `-62f`) shifted by `triggerThreshold` (`-70f` at `0f` to `-25f` at `1f`), smoothed via asymmetric attack (`~150 ms`) and release (`~1500 ms`) envelope followers, scaled by `adaptiveBoost`.
- Soft-knee `tanh` saturation + hard brickwall clamp at `min(safetyCeiling.coerceIn(0.05f, 1.0f), 0.85f)`. Thread-safe `@Volatile` snapshot handoff for params/bands.

- [ ] **Step 4: Run tests to verify pass**

Run: `.\gradlew.bat testDebugUnitTest --tests "com.noisemask.app.dsp.AdaptiveMaskerSynthTest"`
Expected: PASS (6 tests passing).

- [ ] **Step 5: Commit**

```powershell
git add app/src/main/java/com/noisemask/app/dsp/AdaptiveMaskerSynth.kt app/src/test/java/com/noisemask/app/dsp/AdaptiveMaskerSynthTest.kt
git commit -m "feat(dsp): add 3-band adaptive noise masker synthesizer"
```

---

### Task 4: Experimental Periodic Hum Canceller Oscillator

**Files:**
- Create: `app/src/main/java/com/noisemask/app/dsp/PeriodicHumSynth.kt`
- Test: `app/src/test/java/com/noisemask/app/dsp/PeriodicHumSynthTest.kt`

**Interfaces:**
- Produces:
  - `data class HumParams(val targetFreqHz: Float = 60.0f, val phaseDegrees: Float = 180.0f, val cancelGain: Float = 0.20f, val includeSecondHarmonic: Boolean = false)`
  - `class PeriodicHumSynth(val sampleRate: Int = 48000)` with:
    - `fun updateParams(params: HumParams)`
    - `fun renderStereoBlock(outInterleavedPcm: ShortArray, frameCount: Int)`
    - `fun reset()`

- [ ] **Step 1: Write failing tests in `PeriodicHumSynthTest.kt`**

Test cases:
- `generatesExactTargetFrequency`: `targetFreqHz = 60.3f`, `cancelGain = 0.5f` produces FFT peak within `0.35 Hz` of `60.3f`.
- `phase180CancelsPhase0Wave`: rendering a `0°` block and a `180°` block at identical `60.0 Hz` & gain and summing normalized samples yields residual RMS `< 0.002f`.
- `secondHarmonicAdds2fAt035RatioAndDoublePhase`: with `includeSecondHarmonic = true`, `120 Hz` bin energy matches `0.35f` ratio relative to `60 Hz` and `2 × phase` aligns against a `2 * 180°` reference.
- `outputNeverExceedsHard035AmplitudeCap`: setting `cancelGain = 1.0f` (even with `includeSecondHarmonic = true`) keeps every sample `abs(sample / 32767f) <= 0.351f`.
- `smoothParamChangesAvoidStepDiscontinuities`: changing `phaseDegrees` from `0f` to `180f` and `targetFreqHz` mid-stream keeps sample-to-sample delta smooth (`maxDelta < 0.05f` normalized).

- [ ] **Step 2: Run test to verify it fails**

Run: `.\gradlew.bat testDebugUnitTest --tests "com.noisemask.app.dsp.PeriodicHumSynthTest"`
Expected: FAIL with unresolved reference `PeriodicHumSynth`.

- [ ] **Step 3: Implement `PeriodicHumSynth.kt`**

Implement phase-accumulator sine oscillator (`Double` phase precision in `[0, 2π)`), smoothed per-sample gain & phase-offset ramping (~10 ms exponential smoothing) so slider drags never click, optional `2f` harmonic (`0.35f * sin(2 * basePhase + 2 * smoothedPhaseOffset)` normalized before applying `min(cancelGain, 1.0f) * 0.35f` hard safety cap).

- [ ] **Step 4: Run tests to verify pass**

Run: `.\gradlew.bat testDebugUnitTest --tests "com.noisemask.app.dsp.PeriodicHumSynthTest"`
Expected: PASS (5 tests passing).

- [ ] **Step 5: Commit**

```powershell
git add app/src/main/java/com/noisemask/app/dsp/PeriodicHumSynth.kt app/src/test/java/com/noisemask/app/dsp/PeriodicHumSynthTest.kt
git commit -m "feat(dsp): add phase-tunable periodic hum synthesizer"
```

---

### Task 5: Jetpack DataStore Preferences Repository

**Files:**
- Create: `app/src/main/java/com/noisemask/app/data/PreferencesRepository.kt`
- Test: `app/src/test/java/com/noisemask/app/data/PreferencesRepositoryTest.kt`

**Interfaces:**
- Consumes: `MaskerParams`, `MaskTexture`, `HumParams`
- Produces:
  - `data class UserSettings(val masker: MaskerParams = MaskerParams(), val hum: HumParams = HumParams())`
  - `class PreferencesRepository(private val dataStore: DataStore<Preferences>)` with:
    - `val settingsFlow: Flow<UserSettings>`
    - `suspend fun updateMaskerParams(transform: (MaskerParams) -> MaskerParams)`
    - `suspend fun updateHumParams(transform: (HumParams) -> HumParams)`
    - `companion object { fun create(context: Context): PreferencesRepository }`

- [ ] **Step 1: Write failing tests in `PreferencesRepositoryTest.kt`**

Test cases (using `PreferenceDataStoreFactory.create` with a `TemporaryFolder`):
- `emptyStoreEmitsSpecDefaults`: verifies `BROWN`, `0.30f`, `0.45f`, `0.65f`, `0.75f` and `60.0f`, `180f`, `0.20f`, `false`.
- `updatesPersistAcrossRepositoryInstances`: writes updated `MaskerParams` & `HumParams`, reads back from a new repository over the same file.
- `clampsOutOfRangeValues`: writing `targetFreqHz = 500f`, `safetyCeiling = 2.0f`, `phaseDegrees = -45f` yields sanitized bounded settings (`220f`, `1.0f`, `315f` or `0f..360f` wrapped).

- [ ] **Step 2: Run test to verify it fails**

Run: `.\gradlew.bat testDebugUnitTest --tests "com.noisemask.app.data.PreferencesRepositoryTest"`
Expected: FAIL with unresolved reference `PreferencesRepository`.

- [ ] **Step 3: Implement `PreferencesRepository.kt`**

Implement DataStore keys, safe `Enum.valueOf` fallback to `MaskTexture.BROWN`, clamping helpers (`targetFreqHz in 40f..220f`, `phaseDegrees` normalized `0f..360f`, gains in `0f..1f`), and singleton DataStore extension.

- [ ] **Step 4: Run tests to verify pass**

Run: `.\gradlew.bat testDebugUnitTest --tests "com.noisemask.app.data.PreferencesRepositoryTest"`
Expected: PASS (3 tests passing).

- [ ] **Step 5: Commit**

```powershell
git add app/src/main/java/com/noisemask/app/data/PreferencesRepository.kt app/src/test/java/com/noisemask/app/data/PreferencesRepositoryTest.kt
git commit -m "feat(data): add DataStore persistence for masker and hum settings"
```

---

### Task 6: Audio Routing Policy & Concurrent Audio Engine

**Files:**
- Create: `app/src/main/java/com/noisemask/app/audio/AudioRoutingPolicy.kt`
- Create: `app/src/main/java/com/noisemask/app/audio/AudioEngine.kt`
- Test: `app/src/test/java/com/noisemask/app/audio/AudioRoutingPolicyTest.kt`

**Interfaces:**
- Consumes: `FftAnalyzer`, `AdaptiveMaskerSynth`, `PeriodicHumSynth`
- Produces:
  - `enum class EngineMode { STOPPED, PREVIEW_ONLY, MASKING, HUM_CANCELLER }`
  - `enum class OutputRoute { NONE, WIRED, BLUETOOTH_A2DP, USB }`
  - `enum class InputRoute { NONE, BUILTIN_MIC, BLUETOOTH_SCO_FALLBACK, OTHER }`
  - `data class AudioStatusSnapshot(val mode: EngineMode = EngineMode.STOPPED, val outputRoute: OutputRoute = OutputRoute.NONE, val inputRoute: InputRoute = InputRoute.NONE, val micStaticFallbackActive: Boolean = false, val btPhaseWarning: Boolean = false, val startBlockedReason: String? = null, val roomBandsDb: BandLevelsDb = BandLevelsDb(-120f, -120f, -120f), val maskerOutputBands: FloatArray = floatArrayOf(0f, 0f, 0f), val detectedDrone: DroneDetection? = null)`
  - `object AudioRoutingPolicy` (pure Kotlin, zero Android imports):
    - `fun canStartOutput(outputRoute: OutputRoute): Boolean`
    - `fun resolveScoFallback(actualInput: InputRoute, requestedMode: EngineMode): Boolean` (returns `true` -> disable `AudioRecord`, stay in static `Base Floor` `MASKING` if `MASKING`)
    - `fun shouldWarnBtPhaseDrift(outputRoute: OutputRoute, activeMode: EngineMode): Boolean`
    - `fun resolvePostTabSwitchMode(currentMode: EngineMode): EngineMode` (`MASKING` stays `MASKING` when previewing `Hum Lab`)
  - `class AudioEngine(private val context: Context)` exposing `val state: StateFlow<AudioStatusSnapshot>`, `fun setUiVisible(visible: Boolean)`, `fun startMasking()`, `fun startHumCanceller()`, `fun stopAll()`, `fun updateMaskerParams(MaskerParams)`, `fun updateHumParams(HumParams)`, `fun onBecomingNoisyOrCall()`, `fun release()`.

- [ ] **Step 1: Write failing tests in `AudioRoutingPolicyTest.kt`**

Test cases:
- `cannotStartOutputWithoutHeadphones`: `OutputRoute.NONE` -> `canStartOutput == false`; `WIRED`, `BLUETOOTH_A2DP`, `USB` -> `true`.
- `bluetoothScoOverrideTriggersStaticFallbackAndPreservesMasking`: `actualInput == BLUETOOTH_SCO_FALLBACK` with `MASKING` triggers `micStaticFallbackActive == true` so `AudioRecord` stops and stereo A2DP restores.
- `bluetoothA2dpInHumCancellerSetsPhaseDriftWarning`: `BLUETOOTH_A2DP` + `HUM_CANCELLER` sets `btPhaseWarning == true`; `WIRED` sets `false`.
- `tabSwitchPreservesActiveMasking`: switching tab to `Hum Lab` leaves `MASKING` active until `startHumCanceller()` is invoked.

- [ ] **Step 2: Run test to verify it fails**

Run: `.\gradlew.bat testDebugUnitTest --tests "com.noisemask.app.audio.AudioRoutingPolicyTest"`
Expected: FAIL with unresolved reference `AudioRoutingPolicy`.

- [ ] **Step 3: Implement `AudioRoutingPolicy.kt` and `AudioEngine.kt`**

In `AudioEngine.kt`:
- Use `AudioManager.getDevices(GET_DEVICES_INPUTS)` to find `TYPE_BUILTIN_MIC` and pass to `audioRecord.setPreferredDevice(builtinMic)`. Keep `AudioManager.mode` untouched (`MODE_NORMAL`).
- Monitor `AudioDeviceCallback` + `audioRecord.routedDevice` on every start and device-change event; if `routedDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO`, immediately stop `AudioRecord`, set `micStaticFallbackActive = true`, and feed floor-only bands into `AdaptiveMaskerSynth` so A2DP stays stereo.
- Create `AudioTrack` (`USAGE_MEDIA`, `CONTENT_TYPE_MUSIC`, `MODE_STREAM`, stereo 48 kHz with 44.1 kHz fallback) **without** calling `audioManager.requestAudioFocus()`.
- Run decoupled capture/analysis loop (`AudioRecord` only active when `uiVisible || mode == MASKING || mode == HUM_CANCELLER`, and never when `micStaticFallbackActive` or `STOPPED`) and playback loop (`AudioTrack` only active when `mode == MASKING || mode == HUM_CANCELLER`). Handle `SecurityException` gracefully if `RECORD_AUDIO` was revoked.

- [ ] **Step 4: Run tests to verify pass**

Run: `.\gradlew.bat testDebugUnitTest --tests "com.noisemask.app.audio.AudioRoutingPolicyTest"`
Expected: PASS (4 tests passing).

- [ ] **Step 5: Commit**

```powershell
git add app/src/main/java/com/noisemask/app/audio/AudioRoutingPolicy.kt app/src/main/java/com/noisemask/app/audio/AudioEngine.kt app/src/test/java/com/noisemask/app/audio/AudioRoutingPolicyTest.kt
git commit -m "feat(audio): add routing guardrails and concurrent audio engine"
```

---

### Task 7: Foreground Service, Notification Actions & Hardware Interruption Lifecycle

**Files:**
- Create: `app/src/main/java/com/noisemask/app/service/MaskingForegroundService.kt`
- Test: `app/src/test/java/com/noisemask/app/service/ServiceNotificationLogicTest.kt` (or verify pure helper inside `MaskingForegroundService.kt`)

**Interfaces:**
- Consumes: `AudioEngine`, `PreferencesRepository`, `MainActivity`
- Produces:
  - `object ServiceActions` (`ACTION_START_MASKING`, `ACTION_START_HUM`, `ACTION_STOP`, `ACTION_NOTIFICATION_STOP`)
  - `class MaskingForegroundService : Service()` providing a `LocalBinder` exposing `val engineState: StateFlow<AudioStatusSnapshot>` plus control methods (`setUiVisible`, `startMasking`, `startHumCanceller`, `stopActiveSession`, `updateMaskerParams`, `updateHumParams`) and managing notification channel `quietmask_playback`.

- [ ] **Step 1: Write failing test for notification copy & mode-to-service-action mapping**

Test `buildNotificationSummary(mode: EngineMode, micStaticFallback: Boolean)` verifies honest copy (e.g. `"Adaptive masking active (pure isolation)"` vs `"Static floor masking (BT mic override avoided)"` vs `"Experimental hum canceller active"`).

- [ ] **Step 2: Run test to verify it fails**

Run: `.\gradlew.bat testDebugUnitTest --tests "com.noisemask.app.service.ServiceNotificationLogicTest"`
Expected: FAIL.

- [ ] **Step 3: Implement `MaskingForegroundService.kt`**

Implement:
- `ServiceCompat.startForeground(this, NOTIF_ID, notification, FOREGROUND_SERVICE_TYPE_MICROPHONE or FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)` only after checking `ContextCompat.checkSelfPermission(..., RECORD_AUDIO) == PERMISSION_GRANTED`; if missing, stop cleanly without crashing.
- Ongoing notification with **Stop** action (`PendingIntent.getService(..., ACTION_STOP)`) and content intent launching `MainActivity` (`FLAG_ACTIVITY_SINGLE_TOP`) so Android 14/15 resume always opens UI cleanly.
- Register `ACTION_AUDIO_BECOMING_NOISY` receiver and phone-call listener (`AudioManager.OnModeChangedListener` on API 31+ / `AudioPlaybackCallback` + mode check on API 29–30) so unplugging headphones or receiving a call calls `audioEngine.onBecomingNoisyOrCall()` and stops foreground service (`stopSelf()`).
- Collect `PreferencesRepository.settingsFlow` inside service `CoroutineScope` to push saved settings to `AudioEngine` on start and updates.

- [ ] **Step 4: Run tests and full debug build**

Run: `.\gradlew.bat testDebugUnitTest assembleDebug`
Expected: `BUILD SUCCESSFUL` and all tests PASS.

- [ ] **Step 5: Commit**

```powershell
git add app/src/main/java/com/noisemask/app/service/MaskingForegroundService.kt app/src/test/java/com/noisemask/app/service/ServiceNotificationLogicTest.kt
git commit -m "feat(service): add Android 14/15 compliant foreground audio service"
```

---

### Task 8: Jetpack Compose UI, ViewModel & End-to-End Verification

**Files:**
- Create: `app/src/main/java/com/noisemask/app/ui/MaskingViewModel.kt`
- Create: `app/src/main/java/com/noisemask/app/ui/QuietMaskTheme.kt`
- Create: `app/src/main/java/com/noisemask/app/ui/QuietMaskScreen.kt`
- Create: `app/src/main/java/com/noisemask/app/ui/MaskingTab.kt`
- Create: `app/src/main/java/com/noisemask/app/ui/HumLabTab.kt`
- Modify: `app/src/main/java/com/noisemask/app/MainActivity.kt`
- Test: `app/src/test/java/com/noisemask/app/ui/MaskingViewModelTest.kt`

**Interfaces:**
- Consumes: `PreferencesRepository`, `AudioStatusSnapshot`, `MaskingForegroundService.LocalBinder`
- Produces:
  - `enum class AppTab { MASKING, HUM_LAB }`
  - `data class QuietMaskUiState(val selectedTab: AppTab = AppTab.MASKING, val audio: AudioStatusSnapshot = AudioStatusSnapshot(), val settings: UserSettings = UserSettings(), val hasMicPermission: Boolean = false, val needsHeadphonePrompt: Boolean = false)`
  - `class MaskingViewModel(...)` with actions: `selectTab(AppTab)`, `toggleMasking()`, `toggleHumCanceller()`, `lockDetectedDrone()`, `nudgeFrequency(Float)`, `nudgePhase(Float)`, `updateMaskerParams(...)`, `updateHumParams(...)`, `onMicPermissionResult(Boolean)`.

- [ ] **Step 1: Write failing tests in `MaskingViewModelTest.kt`**

Test cases:
- `toggleMaskingWithoutHeadphonesShowsPromptInsteadOfStarting`: when `outputRoute == OutputRoute.NONE`, `needsHeadphonePrompt` becomes `true` and engine start is not called.
- `lockDetectedDroneCopiesRounded01HzToTargetFreq`: when `detectedDrone == DroneDetection(59.94f, -24f, true)`, calling `lockDetectedDrone()` updates `settings.hum.targetFreqHz` to `59.9f` and persists to DataStore.
- `nudgeFrequencyAndPhaseClampAndWrap`: `+0.1f` / `-0.1f` stay inside `40f..220f`; `nudgePhase(-5f)` from `2f` wraps cleanly to `357f`.
- `switchingTabsPreservesActiveMasking`: `selectTab(AppTab.HUM_LAB)` updates `selectedTab` without stopping active `MASKING`.

- [ ] **Step 2: Run test to verify it fails**

Run: `.\gradlew.bat testDebugUnitTest --tests "com.noisemask.app.ui.MaskingViewModelTest"`
Expected: FAIL with unresolved reference `MaskingViewModel`.

- [ ] **Step 3: Implement ViewModel, Material 3 dark/clean theme, and Compose screens**

Implement:
- `QuietMaskScreen.kt`: Persistent top bar with live routing pill (`Built-in Mic → BT A2DP`, `Wired Headset`, `No Headphones`, or amber `BT SCO Fallback: Static Floor`), permission prompt banner if `RECORD_AUDIO` isn't granted, and bottom navigation (`Masking` | `Hum Lab (Exp.)`).
- `MaskingTab.kt`: Large `Start / Stop Masking` toggle, live 3-band `Room vs. Masker` progress bars (`Low 40–250Hz`, `Mid 250–2kHz`, `High 2k–8kHz`), `Brown / Pink / Rain` texture chips, 4 sliders (`Base Floor`, `Trigger Threshold`, `Adaptive Boost`, `Safety Ceiling`), OEM SCO fallback warning card if active, and honest footer (*"Adaptive acoustic masking only — audio stays on-device and is never saved."*).
- `HumLabTab.kt`: Honest experimental banner + conditional amber Bluetooth phase-drift banner, live `Detected Drone` card (`60.0 Hz · Steady` + `Lock` button), `Target Freq` slider + `±0.1 Hz` nudge buttons, `Phase Offset (0°–360°)` slider + `±5°` nudge buttons, `Cancel Gain` slider, `Include 2nd Harmonic (2f)` checkbox, and `Start / Stop Hum Canceller` button.
- `MainActivity.kt`: Requests `RECORD_AUDIO` (and `POST_NOTIFICATIONS` on Android 13+), binds `MaskingForegroundService`, notifies `setUiVisible(true/false)` via lifecycle (`onStart`/`onStop`), and starts foreground service on Start button taps.

- [ ] **Step 4: Run all tests, lint, and full APK build**

Run: `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug`
Expected: All JVM unit tests PASS, `lintDebug` passes with no errors, and `app\build\outputs\apk\debug\app-debug.apk` builds cleanly.

- [ ] **Step 5: Commit**

```powershell
git add app/src/
git commit -m "feat(ui): add QuietMask Compose UI and ViewModel wiring"
```

---

## Self-Review Check (Completed Against Spec)

- **Spec coverage:** Every requirement in `2026-12-25-noisemask-design.md` maps cleanly to Tasks 1–8 (Primary Adaptive Masking w/ Pure Isolation + 3 textures + 4 sliders + safety limiter; Experimental Hum Lab w/ 1A one-shot capture + 0.1 Hz + 0°–360° + 2f checkbox; Android 14/15 `microphone|mediaPlayback` foreground service w/o `AudioFocus`; `TYPE_BUILTIN_MIC` + SCO fallback; headphone check + `ACTION_AUDIO_BECOMING_NOISY` + call pause; DataStore persistence).
- **Type consistency:** `MaskerParams`, `MaskTexture`, `HumParams`, `BandLevelsDb`, `DroneDetection`, `EngineMode`, `OutputRoute`, `InputRoute`, `AudioStatusSnapshot`, and `UserSettings` match verbatim across every `Interfaces` block.
- **Review Focus coverage:** All 5 high-risk failure modes are explicitly pinned by tests in Tasks 2, 3, 4, 6, and 7.
