package com.noisemask.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.HeadsetOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.noisemask.app.audio.AudioRoutingPolicy
import com.noisemask.app.audio.EngineMode
import com.noisemask.app.audio.OutputRoute
import com.noisemask.app.dsp.HumParams
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun HumLabTab(
    uiState: QuietMaskUiState,
    onToggleHumCanceller: () -> Unit,
    onLockDetectedDrone: () -> Unit,
    onNudgeFrequency: (Float) -> Unit,
    onNudgePhase: (Float) -> Unit,
    onUpdateHumParams: (Boolean, (HumParams) -> HumParams) -> Unit,
    onCommitHumParams: () -> Unit,
    modifier: Modifier = Modifier
) {
    val audio = uiState.audio
    val hum = uiState.settings.hum
    val isHumActive = audio.mode == EngineMode.HUM_CANCELLER
    val showBtPhaseWarning = audio.btPhaseWarning || audio.outputRoute == OutputRoute.BLUETOOTH_A2DP
    val headphoneMessage = if (uiState.needsHeadphonePrompt || audio.startBlockedReason != null) {
        audio.startBlockedReason ?: AudioRoutingPolicy.NO_HEADPHONES_MESSAGE
    } else {
        null
    }
    val drone = audio.detectedDrone
    val validDrone = drone?.takeIf { it.frequencyHz.isFinite() && it.magnitudeDb.isFinite() }
    val micScanning = AudioRoutingPolicy.isMicScanningActive(uiState.hasMicPermission, audio)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        InlineNoticeCard(
            message = "Experimental: targets steady constant hums only (40–220 Hz, e.g. 50/60 Hz AC, fan). Cannot cancel speech or sudden noise.",
            icon = Icons.Rounded.Science,
            containerColor = QuietMaskColors.BlueContainer,
            borderColor = QuietMaskColors.BlueSecondary.copy(alpha = 0.45f),
            contentColor = QuietMaskColors.TextPrimary
        )

        if (showBtPhaseWarning) {
            InlineNoticeCard(
                message = "Bluetooth A2DP latency drifts over time, so manual phase cancellation will gradually slip out of alignment. Wired or USB headphones give far steadier results.",
                icon = Icons.Rounded.Bluetooth,
                containerColor = QuietMaskColors.AmberContainer,
                borderColor = QuietMaskColors.AmberBorder,
                contentColor = QuietMaskColors.OnAmberContainer
            )
        }

        if (headphoneMessage != null) {
            InlineNoticeCard(
                message = headphoneMessage,
                icon = Icons.Rounded.HeadsetOff,
                containerColor = QuietMaskColors.CoralContainer,
                borderColor = QuietMaskColors.CoralStop.copy(alpha = 0.55f),
                contentColor = QuietMaskColors.OnCoralContainer
            )
        }

        // Detected drone card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = QuietMaskColors.Surface,
            border = BorderStroke(1.dp, QuietMaskColors.Outline)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Detected Drone",
                        style = MaterialTheme.typography.titleMedium,
                        color = QuietMaskColors.TextPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    if (validDrone != null) {
                        val steadiness = if (validDrone.isSteady) "Steady" else "Drifting"
                        Text(
                            text = String.format(Locale.US, "%.1f Hz · %s", validDrone.frequencyHz, steadiness),
                            style = MaterialTheme.typography.titleSmall,
                            color = if (validDrone.isSteady) QuietMaskColors.TealPrimary else QuietMaskColors.AmberWarning
                        )
                        Text(
                            text = String.format(Locale.US, "Peak %.0f dBFS", validDrone.magnitudeDb),
                            style = MaterialTheme.typography.bodySmall,
                            color = QuietMaskColors.TextSecondary
                        )
                    } else {
                        Text(
                            text = when {
                                micScanning -> "Listening for steady 40–220 Hz hum..."
                                uiState.hasMicPermission &&
                                    !audio.micStaticFallbackActive &&
                                    audio.mode == EngineMode.STOPPED ->
                                    "Microphone paused — enter target frequency manually"
                                else -> "Microphone unavailable — enter target frequency manually"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = QuietMaskColors.TextSecondary
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                FilledTonalButton(
                    onClick = onLockDetectedDrone,
                    enabled = validDrone != null,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = QuietMaskColors.TealContainer,
                        contentColor = QuietMaskColors.TealPrimary,
                        disabledContainerColor = QuietMaskColors.SurfaceVariant,
                        disabledContentColor = QuietMaskColors.TextSecondary
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Lock")
                }
            }
        }

        // Manual hum tuning card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = QuietMaskColors.Surface,
            border = BorderStroke(1.dp, QuietMaskColors.Outline)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Manual Phase & Frequency",
                    style = MaterialTheme.typography.titleMedium,
                    color = QuietMaskColors.TextPrimary
                )

                // Target Freq slider + ±0.1 Hz
                Column(modifier = Modifier.fillMaxWidth()) {
                    val safeFreq = if (hum.targetFreqHz.isFinite()) {
                        hum.targetFreqHz.coerceIn(MaskingViewModel.MIN_HUM_FREQ_HZ, MaskingViewModel.MAX_HUM_FREQ_HZ)
                    } else {
                        60.0f
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Target Freq",
                            style = MaterialTheme.typography.bodyMedium,
                            color = QuietMaskColors.TextPrimary
                        )
                        Text(
                            text = String.format(Locale.US, "%.1f Hz", safeFreq),
                            style = MaterialTheme.typography.labelLarge,
                            color = QuietMaskColors.TealPrimary
                        )
                    }
                    Slider(
                        value = safeFreq,
                        onValueChange = { value ->
                            val rounded = (value * 10f).roundToInt() / 10f
                            onUpdateHumParams(false) { it.copy(targetFreqHz = rounded) }
                        },
                        onValueChangeFinished = onCommitHumParams,
                        valueRange = MaskingViewModel.MIN_HUM_FREQ_HZ..MaskingViewModel.MAX_HUM_FREQ_HZ,
                        colors = SliderDefaults.colors(
                            thumbColor = QuietMaskColors.TealPrimary,
                            activeTrackColor = QuietMaskColors.TealPrimary,
                            inactiveTrackColor = QuietMaskColors.SurfaceElevated
                        )
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        NudgeButton(
                            label = "-0.1 Hz",
                            onClick = { onNudgeFrequency(-0.1f) },
                            modifier = Modifier.weight(1f)
                        )
                        NudgeButton(
                            label = "+0.1 Hz",
                            onClick = { onNudgeFrequency(0.1f) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // Phase Offset slider + ±5°
                Column(modifier = Modifier.fillMaxWidth()) {
                    val safePhase = if (hum.phaseDegrees.isFinite()) {
                        hum.phaseDegrees.coerceIn(0f, MaskingViewModel.MAX_PHASE_SLIDER_DEGREES)
                    } else {
                        180f
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Phase Offset (0°–359°)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = QuietMaskColors.TextPrimary
                        )
                        Text(
                            text = "${safePhase.roundToInt()}°",
                            style = MaterialTheme.typography.labelLarge,
                            color = QuietMaskColors.TealPrimary
                        )
                    }
                    Slider(
                        value = safePhase,
                        onValueChange = { value ->
                            onUpdateHumParams(false) { it.copy(phaseDegrees = value.roundToInt().toFloat()) }
                        },
                        onValueChangeFinished = onCommitHumParams,
                        valueRange = 0f..MaskingViewModel.MAX_PHASE_SLIDER_DEGREES,
                        colors = SliderDefaults.colors(
                            thumbColor = QuietMaskColors.TealPrimary,
                            activeTrackColor = QuietMaskColors.TealPrimary,
                            inactiveTrackColor = QuietMaskColors.SurfaceElevated
                        )
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        NudgeButton(
                            label = "-5°",
                            onClick = { onNudgePhase(-5f) },
                            modifier = Modifier.weight(1f)
                        )
                        NudgeButton(
                            label = "+5°",
                            onClick = { onNudgePhase(5f) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // Cancel Gain slider
                Column(modifier = Modifier.fillMaxWidth()) {
                    val safeGain = if (hum.cancelGain.isFinite()) {
                        hum.cancelGain.coerceIn(0f, 1f)
                    } else {
                        0.20f
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Cancel Gain",
                            style = MaterialTheme.typography.bodyMedium,
                            color = QuietMaskColors.TextPrimary
                        )
                        Text(
                            text = "${(safeGain * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.labelLarge,
                            color = QuietMaskColors.TealPrimary
                        )
                    }
                    Slider(
                        value = safeGain,
                        onValueChange = { value ->
                            onUpdateHumParams(false) { it.copy(cancelGain = value) }
                        },
                        onValueChangeFinished = onCommitHumParams,
                        valueRange = 0f..1f,
                        colors = SliderDefaults.colors(
                            thumbColor = QuietMaskColors.TealPrimary,
                            activeTrackColor = QuietMaskColors.TealPrimary,
                            inactiveTrackColor = QuietMaskColors.SurfaceElevated
                        )
                    )
                    Text(
                        text = "Hardware-safe output capped at 35% peak amplitude.",
                        style = MaterialTheme.typography.bodySmall,
                        color = QuietMaskColors.TextSecondary
                    )
                }

                // 2nd Harmonic checkbox
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = hum.includeSecondHarmonic,
                            role = Role.Checkbox,
                            onValueChange = { checked ->
                                onUpdateHumParams(true) { it.copy(includeSecondHarmonic = checked) }
                            }
                        )
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = hum.includeSecondHarmonic,
                        onCheckedChange = null,
                        colors = CheckboxDefaults.colors(
                            checkedColor = QuietMaskColors.TealPrimary,
                            checkmarkColor = QuietMaskColors.OnTeal,
                            uncheckedColor = QuietMaskColors.TextSecondary
                        )
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Include 2nd Harmonic (2f)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = QuietMaskColors.TextPrimary
                    )
                }
            }
        }

        Button(
            onClick = onToggleHumCanceller,
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isHumActive) QuietMaskColors.CoralStop else QuietMaskColors.BlueSecondary,
                contentColor = if (isHumActive) Color(0xFF2B0E0F) else Color(0xFF0A1B36)
            )
        ) {
            Icon(
                imageVector = if (isHumActive) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (isHumActive) "Stop Hum Canceller" else "Start Hum Canceller",
                style = MaterialTheme.typography.titleMedium
            )
        }

        if (audio.mode == EngineMode.MASKING) {
            Text(
                text = "Starting Hum Canceller stops the active Masking session.",
                style = MaterialTheme.typography.bodySmall,
                color = QuietMaskColors.TextSecondary,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }
}

@Composable
private fun NudgeButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, QuietMaskColors.Outline),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = QuietMaskColors.TextPrimary
        )
    ) {
        Text(text = label, style = MaterialTheme.typography.labelLarge)
    }
}
