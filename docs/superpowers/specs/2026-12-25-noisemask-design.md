# QuietMask (Native Android) — Design Specification

**Date:** 2026-12-25
**Target Platform:** Native Android (Kotlin, Jetpack Compose, Min SDK 29 / Target SDK 35)
**Status:** Ready for User Approval

---

## 1. Intent & Why

Give listeners using ordinary non-ANC wired or Bluetooth TWS headphones practical day-to-day noise relief using their Android phone's microphone, without degrading Bluetooth audio quality or misrepresenting the physical limits of phone-based noise cancellation.

Because real-time broadband wave-inverted Active Noise Cancellation (ANC) is physically impossible over smartphone OS audio buffers (5–20+ ms wired; 30–200+ ms Bluetooth) and distant microphone geometry, this app solves the problem honestly in two distinct software modes:
1. **Adaptive Noise Masking (Primary):** Uses the phone mic strictly as a live ambient spectrum analyzer to generate dynamically shaped masking audio that covers sudden room noise spikes and rumble while keeping Bluetooth headphones in stereo A2DP.
2. **Periodic Hum Canceller (Experimental):** Targets steady, unchanging low-frequency drones (e.g., 50/60 Hz electrical hums, constant fans, or steady motor tones) using a one-shot frequency detector paired with manual `0.1 Hz` frequency and `0°–360°` phase tuning so users can test real destructive interference at their ears.

---

## 2. Goals, Non-Goals, and Anti-Goals

### Goals
- **Concurrent background masking:** Run via a foreground service (`microphone|mediaPlayback`) that mixes masking audio cleanly underneath music/video apps (Spotify, YouTube, podcasts) without pausing or ducking them.
- **Preserve Bluetooth stereo quality:** Keep Bluetooth TWS headphones on stereo **A2DP** by pinning `AudioRecord` to `AudioDeviceInfo.TYPE_BUILTIN_MIC` and keeping `AudioManager.mode` in `MODE_NORMAL`.
- **Pure Isolation behavior:** Smoothly boost masking energy across matching frequency bands whenever ambient noise rises above a user-adjustable trigger threshold (including nearby speech or clatter), capped by a strict output safety ceiling.
- **Experimental wave cancellation:** Detect steady low-frequency periodic hums (40–220 Hz) for one-shot capture into an open-loop sine oscillator with `0.1 Hz` fine frequency, gain, and `0°–360°` phase tuning controls.
- **On-device privacy:** Process microphone PCM frames strictly in memory; never write audio to disk or transmit over the network.

### Non-Goals
- Real-time broadband phase-inverted ANC for speech, traffic bursts, or non-periodic sounds.
- Using a Bluetooth TWS earbud's microphone for ambient sensing (triggers HFP/SCO mono mode and 150–200 ms latency).
- Applying global system EQ to *other* apps' audio streams via audio session `0` or AIDL modifications (blocked for third-party apps on Android 13–15).
- User accounts, cloud sync, analytics, or audio recording/playback history.

### Anti-Goals (Failure Conditions Even If App Compiles)
- Triggering Bluetooth HFP/SCO "call mode" when activating masking.
- Stealing `AudioFocus` and interrupting or ducking background media apps.
- Allowing sudden loud noises near the phone mic (e.g., claps, dropped objects) to blast painfully loud audio into headphones.
- Leaving the microphone active in the background while masking/hum cancellation is paused or stopped.
- Claiming in UI copy that Adaptive Masking creates phase-cancelled silence rather than adaptive acoustic masking.

---

## 3. Constraints & Technical Grounding

1. **Android 14 / 15 Foreground Service Compliance:**
   - Declare `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `RECORD_AUDIO`, and `POST_NOTIFICATIONS` (API 33+).
   - Service declares `android:foregroundServiceType="microphone|mediaPlayback"` and calls `ServiceCompat.startForeground(...)` with both flags after verifying `RECORD_AUDIO` permission is granted.
   - To comply with Android 14/15 restrictions preventing background services from starting `microphone` foreground services without an active UI/user-activity trampoline, the ongoing notification exposes **`Stop`** (plus tapping the notification body opens `MainActivity` to resume).
2. **Bluetooth Stereo Protection & OEM HAL Fallback Policy:**
   - Pin `AudioRecord` input preference to `AudioDeviceInfo.TYPE_BUILTIN_MIC` and leave `AudioManager` in `MODE_NORMAL`.
   - *(Builder Call)* Monitor `audioRecord.routedDevice` (and `AudioDeviceCallback`). If an OEM HAL overrides `TYPE_BUILTIN_MIC` and routes capture to `TYPE_BLUETOOTH_SCO`, automatically stop `AudioRecord`, fall back to static `Base Floor` masking so stereo A2DP is immediately restored, and display an explicit warning banner explaining why adaptive room sensing was paused.
3. **Headphone-Only Safety & Concurrent Audio Mixing:**
   - `AudioTrack` uses `USAGE_MEDIA`, `CONTENT_TYPE_MUSIC`, `MODE_STREAM` and **must not call `AudioManager.requestAudioFocus()`**, allowing Android's `AudioFlinger` to mix it alongside other media apps.
   - *(Builder Call)* Block starting audio output when no external headphones (wired headset/headphones, Bluetooth A2DP, or USB audio) are connected, showing a clear prompt (`"Connect wired or Bluetooth headphones to start"`) to prevent phone speaker-to-mic feedback loops.
   - Register `ACTION_AUDIO_BECOMING_NOISY` (auto-pauses/stops output if headphones disconnect) and auto-pause during active phone calls.
4. **Windows Build Environment:**
   - Host PC has JDK 17 (`Eclipse Adoptium 17.0.20.101`) installed and currently lacks the Android SDK. Build verification requires installing Android command-line SDK tools (`cmdline-tools`, platform API 35, build-tools 35.0.0) so `./gradlew assembleDebug` and JVM unit tests run cleanly.

---

## 4. Approaches Considered

1. **Phone-Mic / TWS-Mic Real-Time Broadband ANC (Rejected):** Physically impossible due to 5–20+ ms wired and 30–200+ ms Bluetooth latency relative to the speed of sound (~34 cm/ms), plus Bluetooth HFP/SCO mono profile collapse.
2. **External Hardware Inline DSP / Analog Module (Rejected):** Delivers real broadband ANC on wired headphones, but requires external hardware/soldering and excludes wireless TWS earbuds.
3. **Adaptive Noise Masking + Experimental Periodic Hum Canceller on Native Android Kotlin (Selected):** Uses phone mic FFT analysis for latency-tolerant adaptive masking in stereo A2DP, plus an experimental one-shot pitch lock and manual phase/frequency tuner for stationary low-frequency hums.

---

## 5. Architecture & Detailed Design

### 5.1 Package Architecture
Single-module Gradle Android project (`com.noisemask.app`):
- `dsp/` — **Pure Kotlin (no `android.*` imports), JVM unit-testable:**
  - `FftAnalyzer.kt`: Real-valued 2048-point Hann-windowed FFT (50% overlap, ~23.4 Hz bin width at 48 kHz; ~21.3 ms hop) + 3-band perceptual energy extractor (`Low: 40–250 Hz`, `Mid: 250–2,000 Hz`, `High: 2,000–8,000 Hz`) + parabolic-interpolation drone detector (`40–220 Hz`).
  - `AdaptiveMaskerSynth.kt`: Decorrelated stereo noise synthesizer (`Brown`, `Pink`, `Rain`-modulated textures), 3-band biquad filter bank whose band gains follow asymmetric attack/release envelope followers (~150 ms attack, ~1500 ms release) whenever band dBFS exceeds a fixed acoustic reference scaled by the user's `Trigger Threshold` setting, and a soft-knee + hard-ceiling safety limiter.
  - `PeriodicHumSynth.kt`: Open-loop phase-continuous sine oscillator supporting `0.1 Hz` fine frequency (`40.0–220.0 Hz`), manual phase offset (`0°–360°`), amplitude gain (`0–100%` capped safely), and an optional `2nd Harmonic` (`2f`) toggle. *(Builder Call)* When `2nd Harmonic` is enabled, it synthesizes `2f` at a fixed `0.35×` relative amplitude and `2 × phase` without extra UI sliders.
- `audio/` — **Android Audio Pipeline:**
  - `AudioRoutingMonitor.kt`: Discovers `TYPE_BUILTIN_MIC`, checks connected headphone outputs (wired / BT A2DP / USB), and monitors `audioRecord.routedDevice` for OEM `TYPE_BLUETOOTH_SCO` overrides.
  - `AudioEngine.kt`: Owns dedicated audio I/O threads with decoupled preview vs. active output lifecycles:
    - **Live Preview (UI visible, output stopped):** Runs `AudioRecord` for the live 3-band ambient meter and `Hum Lab` drone scanner without opening `AudioTrack`.
    - **Active Session (`MASKING` or `HUM_CANCELLER`):** Runs inside `MaskingForegroundService` with `AudioRecord` + `AudioTrack` (48 kHz PCM 16-bit, 44.1 kHz fallback). Generators are mutually exclusive.
    - **Paused / Stopped / Background Idle:** Immediately stops both `AudioTrack` and `AudioRecord` so the mic is never open while paused.
- `service/` — **Foreground Lifecycle:**
  - `MaskingForegroundService.kt`: `microphone|mediaPlayback` foreground service holding `AudioEngine`, `StateFlow` state bridge, persistent notification (`Stop` button + tap-to-open app), `ACTION_AUDIO_BECOMING_NOISY` receiver, and phone-call pause handling.
  - *(Builder Call — Tab Switching)* Switching from `Masking` to `Hum Lab` while `Masking` is active leaves `Masking` playing undisturbed while scanning mic frames for steady drones, switching generators only when the user taps `Start Hum Canceller`.
- `ui/` — **Jetpack Compose Material 3 UI:**
  - Single-activity Compose shell with bottom navigation across 2 tabs (`Masking`, `Hum Lab`) and a persistent top routing status bar.

### 5.2 Primary Tab — Adaptive Noise Masking (Pure Isolation)

```text
+------------------------------------------+
| QuietMask     [Built-in Mic -> BT A2DP]  |
+------------------------------------------+
|   ( (  MASKING ACTIVE  ) )   [ Stop ]    |
|                                          |
|  Room vs. Masker Bands                   |
|  Low (40-250Hz)    [████░░] -> [█████░]  |
|  Mid (250-2kHz)    [███░░░] -> [████░░]  |
|  High (2k-8kHz)    [██░░░░] -> [███░░░]  |
|                                          |
|  Texture:  [ Brown ]  (Pink)   (Rain)    |
|                                          |
|  Base Floor        [====o---------] 30%  |
|  Trigger Threshold [======o-------] 45%  |
|  Adaptive Boost    [========o-----] 65%  |
|  Safety Ceiling    [=========o----] 75%  |
|                                          |
|  On-device only. Mic audio is never saved|
+------------------------------------------+
|    [ Masking ]     |   [ Hum Lab (Exp) ] |
+------------------------------------------+
```

- **Sensible Fixed Baseline + Trigger Threshold (User Choice 2A):** Uses calibrated fixed dBFS per-band reference floors (`-55 dBFS` Low, `-58 dBFS` Mid, `-62 dBFS` High, adjusted smoothly by the user's `Trigger Threshold` slider from `-70 dBFS` sensitive to `-25 dBFS` noisy-environment only) so the masker works out-of-the-box anywhere without requiring a quiet room first.
- **Pure Isolation behavior:** All three frequency bands respond proportionally to ambient increases without dipping for nearby speech.
- **Safety Ceiling:** Hard output clamp ensures that even a 95+ dB spike next to the phone mic never exceeds the user-configured ceiling (default 75% max normalized amplitude, clamped strictly below `0.85` digital full scale internally).
- **Zero-seam stereo noise:** Left and right channels run independent PRNG/filter states with mild cross-feed so masking sounds spacious rather than an uncomfortable in-head mono buzz.

### 5.3 Experimental Tab — Periodic Hum Canceller

```text
+------------------------------------------+
| QuietMask     [Wired / BT Warning Pill]  |
+------------------------------------------+
|  ! Experimental: Works only on steady    |
|    constant hums (AC, fan, 50/60 Hz).    |
|    [BT A2DP detected: phase may drift]   |
|                                          |
|  Detected Drone: 60.0 Hz (Steady) [Lock] |
|                                          |
|  Target Freq: 60.0 Hz [-0.1] [===] [+0.1]|
|  Phase Offset: 185°   [-5° ] [===] [+5° ]|
|  Cancel Gain:  22%    [===o---------]    |
|  [ ] Include 2nd Harmonic (120.0 Hz)     |
|                                          |
|        [ Start Hum Canceller ]           |
+------------------------------------------+
|    [ Masking ]     |   [ Hum Lab (Exp) ] |
+------------------------------------------+
```

- **One-Shot Capture + Manual Tuning (User Choice 1A):** Pressing `[Lock]` performs a one-shot snapshot of the detected drone's parabolic-interpolated frequency (rounded to `0.1 Hz`) into `Target Freq`, leaving the open-loop `PeriodicHumSynth` free from speech or movement glitches while offering `±0.1 Hz` fine nudges and `0°–360°` phase (`±5°` nudges).
- **Drone steadiness metric:** Marks a peak in `40–220 Hz` as `Steady` when peak frequency variance stays within `±1.0 Hz` and magnitude exceeds the low-band median over ~1.5 seconds.
- **Bluetooth phase warning:** Whenever output routes to Bluetooth (`TYPE_BLUETOOTH_A2DP`), displays an amber banner noting that wireless codec buffering can shift phase over time and recommending wired headphones for stable nulls.
- **Hard volume cap:** Experimental sine output is capped strictly (max `0.35` normalized amplitude) so sweeping frequency/phase never causes uncomfortable tonal blasts.

### 5.4 Data & Persistence
Persist user preferences locally via Jetpack DataStore (no mic audio ever persisted):
- `Masking`: `texture` (`BROWN`/`PINK`/`RAIN`), `baseFloor`, `triggerThreshold`, `adaptiveBoost`, `safetyCeiling`.
- `Hum Lab`: `targetFreqHz`, `phaseDegrees`, `cancelGain`, `includeSecondHarmonic`.

---

## 6. Left to the Builder

- Exact Material 3 dark/light color tokens, typography scale, and custom dial/meter drawing details.
- Exact Gradle Kotlin DSL versions (AGP, Kotlin, Compose BOM, Coroutines, DataStore, JUnit).
- Exact call-interruption detection strategy across API 29–35 without requesting intrusive `READ_PHONE_STATE` permission (e.g., `AudioManager.OnModeChangedListener` on API 31+ combined with `AudioPlaybackCallback` / audio mode check on API 29–30).
- Exact Android SDK command-line setup (`sdkmanager`) steps if building/signing the debug APK directly on this Windows host.
