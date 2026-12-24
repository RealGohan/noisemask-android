package com.noisemask.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HeadsetOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.noisemask.app.audio.AudioRoutingPolicy
import com.noisemask.app.audio.EngineMode
import com.noisemask.app.dsp.MaskTexture
import com.noisemask.app.dsp.MaskerParams
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun MaskingTab(
    uiState: QuietMaskUiState,
    onToggleMasking: () -> Unit,
    onUpdateMaskerParams: (Boolean, (MaskerParams) -> MaskerParams) -> Unit,
    onCommitMaskerParams: () -> Unit,
    modifier: Modifier = Modifier
) {
    val audio = uiState.audio
    val masker = uiState.settings.masker
    val isMaskingActive = audio.mode == EngineMode.MASKING
    val headphoneMessage = if (uiState.needsHeadphonePrompt || audio.startBlockedReason != null) {
        audio.startBlockedReason ?: AudioRoutingPolicy.NO_HEADPHONES_MESSAGE
    } else {
        null
    }
    val showLiveRoomLevels = uiState.hasMicPermission && !audio.micStaticFallbackActive

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (headphoneMessage != null) {
            InlineNoticeCard(
                message = headphoneMessage,
                icon = Icons.Rounded.HeadsetOff,
                containerColor = QuietMaskColors.CoralContainer,
                borderColor = QuietMaskColors.CoralStop.copy(alpha = 0.55f),
                contentColor = QuietMaskColors.OnCoralContainer
            )
        }

        if (audio.micStaticFallbackActive) {
            InlineNoticeCard(
                message = "Bluetooth forced the microphone into SCO call mode. Live mic sensing is paused to keep A2DP headphone audio clean; masking uses your static base floor.",
                icon = Icons.Rounded.WarningAmber,
                containerColor = QuietMaskColors.AmberContainer,
                borderColor = QuietMaskColors.AmberBorder,
                contentColor = QuietMaskColors.OnAmberContainer
            )
        }

        // Primary Start / Stop control
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = QuietMaskColors.Surface,
            border = BorderStroke(
                1.dp,
                if (isMaskingActive) QuietMaskColors.TealPrimary.copy(alpha = 0.45f) else QuietMaskColors.Outline
            )
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                isMaskingActive && audio.micStaticFallbackActive -> "Static Floor Active"
                                isMaskingActive -> "Adaptive Masking Active"
                                audio.mode == EngineMode.HUM_CANCELLER -> "Hum Canceller Running"
                                else -> "Ready to Mask"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = QuietMaskColors.TextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = when {
                                isMaskingActive -> "Pure isolation mode · No audio focus requested"
                                audio.mode == EngineMode.HUM_CANCELLER -> "Starting Masking stops Hum Canceller"
                                else -> "Mixes cleanly with music, videos, and podcasts"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = QuietMaskColors.TextSecondary
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(
                                if (isMaskingActive) QuietMaskColors.TealPrimary else QuietMaskColors.Outline
                            )
                    )
                }

                Button(
                    onClick = onToggleMasking,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isMaskingActive) QuietMaskColors.CoralStop else QuietMaskColors.TealPrimary,
                        contentColor = if (isMaskingActive) Color(0xFF2B0E0F) else QuietMaskColors.OnTeal
                    )
                ) {
                    Icon(
                        imageVector = if (isMaskingActive) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isMaskingActive) "Stop Masking" else "Start Masking",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }
        }

        // Live 3-band Room vs. Masker meters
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Room vs. Masker",
                        style = MaterialTheme.typography.titleMedium,
                        color = QuietMaskColors.TextPrimary
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MeterLegendDot(color = QuietMaskColors.BlueSecondary, label = "Room")
                        MeterLegendDot(color = QuietMaskColors.TealPrimary, label = "Masker")
                    }
                }

                val maskerBands = audio.maskerOutputBands
                BandComparisonRow(
                    label = "Low 40–250 Hz",
                    roomDb = audio.roomBandsDb.lowDb,
                    showRoom = showLiveRoomLevels,
                    maskerLevel = maskerBands.getOrElse(0) { 0f }
                )
                BandComparisonRow(
                    label = "Mid 250–2 kHz",
                    roomDb = audio.roomBandsDb.midDb,
                    showRoom = showLiveRoomLevels,
                    maskerLevel = maskerBands.getOrElse(1) { 0f }
                )
                BandComparisonRow(
                    label = "High 2 k–8 kHz",
                    roomDb = audio.roomBandsDb.highDb,
                    showRoom = showLiveRoomLevels,
                    maskerLevel = maskerBands.getOrElse(2) { 0f }
                )
            }
        }

        // Texture selector
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = QuietMaskColors.Surface,
            border = BorderStroke(1.dp, QuietMaskColors.Outline)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Texture",
                    style = MaterialTheme.typography.titleMedium,
                    color = QuietMaskColors.TextPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextureChip(
                        label = "Brown",
                        selected = masker.texture == MaskTexture.BROWN,
                        onClick = { onUpdateMaskerParams(true) { it.copy(texture = MaskTexture.BROWN) } },
                        modifier = Modifier.weight(1f)
                    )
                    TextureChip(
                        label = "Pink",
                        selected = masker.texture == MaskTexture.PINK,
                        onClick = { onUpdateMaskerParams(true) { it.copy(texture = MaskTexture.PINK) } },
                        modifier = Modifier.weight(1f)
                    )
                    TextureChip(
                        label = "Rain",
                        selected = masker.texture == MaskTexture.RAIN,
                        onClick = { onUpdateMaskerParams(true) { it.copy(texture = MaskTexture.RAIN) } },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 4 tuning sliders
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = QuietMaskColors.Surface,
            border = BorderStroke(1.dp, QuietMaskColors.Outline)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Adaptive Controls",
                    style = MaterialTheme.typography.titleMedium,
                    color = QuietMaskColors.TextPrimary
                )

                PercentSliderRow(
                    label = "Base Floor",
                    value = masker.baseFloor,
                    valueRange = 0f..1f,
                    onValueChange = { value -> onUpdateMaskerParams(false) { it.copy(baseFloor = value) } },
                    onValueChangeFinished = onCommitMaskerParams
                )
                PercentSliderRow(
                    label = "Trigger Threshold",
                    value = masker.triggerThreshold,
                    valueRange = 0f..1f,
                    onValueChange = { value -> onUpdateMaskerParams(false) { it.copy(triggerThreshold = value) } },
                    onValueChangeFinished = onCommitMaskerParams
                )
                PercentSliderRow(
                    label = "Adaptive Boost",
                    value = masker.adaptiveBoost,
                    valueRange = 0f..1f,
                    onValueChange = { value -> onUpdateMaskerParams(false) { it.copy(adaptiveBoost = value) } },
                    onValueChangeFinished = onCommitMaskerParams
                )
                PercentSliderRow(
                    label = "Safety Ceiling",
                    value = masker.safetyCeiling,
                    valueRange = MaskingViewModel.MIN_SAFETY_CEILING..1f,
                    onValueChange = { value -> onUpdateMaskerParams(false) { it.copy(safetyCeiling = value) } },
                    onValueChangeFinished = onCommitMaskerParams
                )
            }
        }

        Text(
            text = "Adaptive acoustic masking only — audio stays on-device and is never saved.",
            style = MaterialTheme.typography.bodySmall,
            color = QuietMaskColors.TextSecondary,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun TextureChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.labelLarge)
            }
        },
        modifier = modifier,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = QuietMaskColors.SurfaceVariant,
            labelColor = QuietMaskColors.TextSecondary,
            selectedContainerColor = QuietMaskColors.TealContainer,
            selectedLabelColor = QuietMaskColors.TealPrimary
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = QuietMaskColors.Outline,
            selectedBorderColor = QuietMaskColors.TealPrimary
        )
    )
}

@Composable
private fun PercentSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    val safeValue = if (value.isFinite()) {
        value.coerceIn(valueRange.start, valueRange.endInclusive)
    } else {
        valueRange.start
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = QuietMaskColors.TextPrimary
            )
            Text(
                text = "${(safeValue * 100f).roundToInt()}%",
                style = MaterialTheme.typography.labelMedium,
                color = QuietMaskColors.TealPrimary
            )
        }
        Slider(
            value = safeValue,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = QuietMaskColors.TealPrimary,
                activeTrackColor = QuietMaskColors.TealPrimary,
                inactiveTrackColor = QuietMaskColors.SurfaceElevated
            )
        )
    }
}

@Composable
private fun BandComparisonRow(
    label: String,
    roomDb: Float,
    showRoom: Boolean,
    maskerLevel: Float
) {
    val safeRoomDb = if (roomDb.isFinite()) roomDb else -120f
    val roomProgress = if (showRoom) {
        ((safeRoomDb - ROOM_MIN_DB) / (ROOM_MAX_DB - ROOM_MIN_DB)).coerceIn(0f, 1f)
    } else {
        0f
    }
    val maskerProgress = if (maskerLevel.isFinite()) maskerLevel.coerceIn(0f, 1f) else 0f
    val roomText = if (showRoom && safeRoomDb > SILENT_DB_DISPLAY_THRESHOLD) {
        String.format(Locale.US, "%.0f dB", safeRoomDb)
    } else {
        "-- dB"
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = QuietMaskColors.TextPrimary
            )
            Text(
                text = "$roomText / ${(maskerProgress * 100f).roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = QuietMaskColors.TextSecondary
            )
        }
        LinearProgressIndicator(
            progress = { roomProgress },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = QuietMaskColors.BlueSecondary,
            trackColor = QuietMaskColors.SurfaceElevated
        )
        LinearProgressIndicator(
            progress = { maskerProgress },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = QuietMaskColors.TealPrimary,
            trackColor = QuietMaskColors.SurfaceElevated
        )
    }
}

@Composable
private fun MeterLegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = QuietMaskColors.TextSecondary
        )
    }
}

@Composable
internal fun InlineNoticeCard(
    message: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    containerColor: Color,
    borderColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor
            )
        }
    }
}

private const val ROOM_MIN_DB = -90f
private const val ROOM_MAX_DB = -10f
private const val SILENT_DB_DISPLAY_THRESHOLD = -115f
