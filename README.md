# QuietMask (Android)

**Adaptive noise masking and an experimental periodic hum canceller for ordinary non-ANC headphones—using your Android phone's built-in microphone without breaking Bluetooth stereo.**

> **Download APK:** Grab the debug-signed Android 10+ APK (`QuietMask-v1.0.0-debug.apk`) from [GitHub Releases](https://github.com/RealGohan/noisemask-android/releases/tag/v1.0.0).

---

## Why QuietMask Works This Way (The Physics of Phone-Mic ANC)

Active Noise Cancellation (ANC) headphones like AirPods Pro or Sony WH-1000XM work by sampling sound with microphones mounted millimeters from your ear canal and feeding an inverted anti-wave through dedicated microsecond-latency DSP chips inside the earbuds.

Doing that same **broadband** phase inversion inside a smartphone app using the phone's microphone (or a TWS earbud's mic over Bluetooth) hits two hard physical walls:
- **Latency vs. Speed of Sound:** Sound travels in air at ~343 m/s (~34 cm per millisecond). Even low-latency mobile audio pipelines add ~5–20+ ms wired (and ~30–200+ ms over Bluetooth), so incoming speech or traffic hits your eardrum meters before an inverted wave can play—producing phase artifacts or louder noise instead of cancellation.
- **Bluetooth Profile Collapse:** Reading a Bluetooth TWS earbud's mic simultaneously with playback forces Classic Bluetooth out of stereo music mode (**A2DP**) into low-bandwidth mono call mode (**HFP/SCO**).

**QuietMask** works *with* mobile audio physics instead of fighting it, offering two complementary software modes for regular wired or Bluetooth TWS headphones.

---

## What It Does

### 1. Adaptive Noise Masking (`Masking` Tab — Primary)
Uses the phone's built-in microphone purely as a real-time room spectrum analyzer to dynamically mask surrounding noise without triggering Bluetooth call mode:
- **3-Band Spectral Analysis (`FftAnalyzer`):** Runs a 2048-point Hann-windowed FFT (`50%` overlap) across **Low (`40–250 Hz`)**, **Mid (`250–2,000 Hz`)**, and **High (`2,000–8,000 Hz`)** bands.
- **Real-Time Decorrelated Noise Synthesis (`AdaptiveMaskerSynth`):** Synthesizes seamless stereo **Brown**, **Pink**, or **Rain**-modulated textures shaped by 3 parallel RBJ bandpass stages with asymmetric attack/release envelopes (`~150 ms` attack, `~1,500 ms` release).
- **Pure Isolation Behavior:** Whenever ambient noise rises above your **Trigger Threshold**, masking smoothly boosts in the matching frequency bands (including covering nearby speech and clatter) and fades gently back down to your **Base Floor** when the room quiets.
- **Safety Limiter:** Soft-knee `tanh` saturation plus a strict brickwall clamp (`min(safetyCeiling, 0.85f)`) prevents loud spikes near the phone mic (claps, dropped keys) from blasting your ears.
- **Mixes Alongside Music & Videos:** Plays via `AudioTrack` (`USAGE_MEDIA`, `CONTENT_TYPE_MUSIC`) **without requesting `AudioFocus`**, so Spotify, YouTube, and podcasts keep playing untouched underneath.

### 2. Periodic Hum Canceller (`Hum Lab (Exp.)` Tab — Experimental)
While sudden, random sounds cannot be predicted past OS latency, **steady, unchanging low-frequency drones** (`40–220 Hz`—like 50/60 Hz electrical hums, constant fans, or AC drones) repeat every cycle and have long wavelengths (~1.5–8.5 m):
- **Steady Drone Scanner:** Uses parabolic spectral interpolation across `40–220 Hz` and marks peaks steady when frequency variance stays within `±1.0 Hz` over ~1.5 s.
- **One-Shot `[Lock]` + Manual Tuning (`PeriodicHumSynth`):** Copies the detected frequency into a phase-continuous sine oscillator with:
  - **Target Freq (`40.0–220.0 Hz`):** Slider + `±0.1 Hz` fine nudges.
  - **Phase Offset (`0°–359°`):** Circularly smoothed phase slider + `±5°` nudges to align a destructive-interference null at your ears.
  - **Cancel Gain:** Output capped safely at `35%` digital full scale.
  - **Include 2nd Harmonic (`2f`):** Adds `2f` at `0.35×` amplitude and `2 × phase`.
- **Wired Recommended:** Displays a live phase-drift warning on Bluetooth A2DP, since wireless codec jitter can slowly drift phase relative to room tones.

---

## Routing Guardrails, Foreground Service & Privacy

- **Preserves Bluetooth Stereo (A2DP):** Pins `AudioRecord` to `AudioDeviceInfo.TYPE_BUILTIN_MIC` via `setPreferredDevice()` and leaves `AudioManager.mode` untouched (`MODE_NORMAL`). If an OEM Android audio HAL ignores the hint and forces `TYPE_BLUETOOTH_SCO`, `AudioEngine` immediately stops mic capture and falls back to static `Base Floor` masking with a warning banner so stereo A2DP is restored.
- **Headphone & Call Safety:** Blocks starting playback without wired, Bluetooth A2DP, or USB headphones connected (preventing speaker-to-mic acoustic feedback), and auto-stops active output on headphone unplug (`ACTION_AUDIO_BECOMING_NOISY`) or active calls (`MODE_IN_CALL`, `MODE_IN_COMMUNICATION`, `MODE_RINGTONE`) without requesting `READ_PHONE_STATE`.
- **Android 14/15 Foreground Service (`MaskingForegroundService`):** Declares `foregroundServiceType="microphone|mediaPlayback"` with a persistent `Stop` notification action. Pausing/stopping in the background or via notification immediately tears down both `AudioTrack` and `AudioRecord` so the mic is never open while idle. Returning to the app after an in-app Stop restores live room metering (`PREVIEW_ONLY`).
- **100% On-Device & Private:** Microphone PCM stays strictly in memory for live DSP analysis—nothing is recorded, saved to disk, or sent over the network (`android:allowBackup="false"`). Only UI slider preferences persist locally via Jetpack DataStore.

---

## Project Architecture

```text
app/src/main/java/com/noisemask/app/
├── dsp/       # Pure Kotlin (zero android.* imports, JVM-tested)
│   ├── FftAnalyzer.kt
│   ├── AdaptiveMaskerSynth.kt
│   └── PeriodicHumSynth.kt
├── data/      # Jetpack DataStore persistence + corruption recovery
│   └── PreferencesRepository.kt
├── audio/     # Routing state machine & concurrent AudioRecord/AudioTrack engine
│   ├── AudioRoutingPolicy.kt
│   └── AudioEngine.kt
├── service/   # Android 14/15 microphone|mediaPlayback foreground service
│   └── MaskingForegroundService.kt
├── ui/        # Jetpack Compose Material 3 UI & ViewModel
│   ├── MaskingViewModel.kt
│   ├── QuietMaskScreen.kt
│   ├── MaskingTab.kt
│   ├── HumLabTab.kt
│   └── QuietMaskTheme.kt
└── MainActivity.kt
```

For full technical design rationale and decisions, see [2026-12-25-noisemask-design.md](docs/superpowers/specs/2026-12-25-noisemask-design.md) and [2026-12-25-noisemask-android.md](docs/superpowers/plans/2026-12-25-noisemask-android.md).

---

## Requirements & Build

- **Android Target:** Min SDK `29` (Android 10) · Compile/Target SDK `35` (Android 15)
- **Toolchain:** JDK `17`, Gradle `8.9`, AGP `8.7.3`, Kotlin `2.0.21`, Jetpack Compose BOM `2024.12.01`

Configure `local.properties` with your local Android SDK path (already gitignored):

```properties
sdk.dir=C:\\Android\\Sdk
```

Run the pure-JVM unit test suite (`54` tests), Android Lint, and debug APK build:

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug
```

The debug-signed APK is output to:

```text
app/build/outputs/apk/debug/app-debug.apk
```
