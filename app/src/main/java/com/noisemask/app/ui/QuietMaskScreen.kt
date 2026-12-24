package com.noisemask.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.HeadsetOff
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.noisemask.app.audio.AudioStatusSnapshot
import com.noisemask.app.audio.InputRoute
import com.noisemask.app.audio.OutputRoute
import com.noisemask.app.dsp.HumParams
import com.noisemask.app.dsp.MaskerParams

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuietMaskScreen(
    uiState: QuietMaskUiState,
    micPermissionPermanentlyDenied: Boolean,
    onSelectTab: (AppTab) -> Unit,
    onRequestMicPermission: () -> Unit,
    onToggleMasking: () -> Unit,
    onToggleHumCanceller: () -> Unit,
    onLockDetectedDrone: () -> Unit,
    onNudgeFrequency: (Float) -> Unit,
    onNudgePhase: (Float) -> Unit,
    onUpdateMaskerParams: (Boolean, (MaskerParams) -> MaskerParams) -> Unit,
    onCommitMaskerParams: () -> Unit,
    onUpdateHumParams: (Boolean, (HumParams) -> HumParams) -> Unit,
    onCommitHumParams: () -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = QuietMaskColors.Background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = QuietMaskColors.Surface,
                    titleContentColor = QuietMaskColors.TextPrimary
                ),
                title = {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "QuietMask",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        RoutingStatusPill(
                            audio = uiState.audio,
                            hasMicPermission = uiState.hasMicPermission,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = QuietMaskColors.Surface,
                tonalElevation = 0.dp
            ) {
                NavigationBarItem(
                    selected = uiState.selectedTab == AppTab.MASKING,
                    onClick = { onSelectTab(AppTab.MASKING) },
                    icon = {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null
                        )
                    },
                    label = { Text("Masking") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = QuietMaskColors.OnTeal,
                        selectedTextColor = QuietMaskColors.TealPrimary,
                        indicatorColor = QuietMaskColors.TealPrimary,
                        unselectedIconColor = QuietMaskColors.TextSecondary,
                        unselectedTextColor = QuietMaskColors.TextSecondary
                    )
                )
                NavigationBarItem(
                    selected = uiState.selectedTab == AppTab.HUM_LAB,
                    onClick = { onSelectTab(AppTab.HUM_LAB) },
                    icon = {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = null
                        )
                    },
                    label = { Text("Hum Lab (Exp.)") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = QuietMaskColors.OnTeal,
                        selectedTextColor = QuietMaskColors.TealPrimary,
                        indicatorColor = QuietMaskColors.TealPrimary,
                        unselectedIconColor = QuietMaskColors.TextSecondary,
                        unselectedTextColor = QuietMaskColors.TextSecondary
                    )
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (!uiState.hasMicPermission) {
                PermissionBanner(
                    permanentlyDenied = micPermissionPermanentlyDenied,
                    onActionClick = onRequestMicPermission,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                when (uiState.selectedTab) {
                    AppTab.MASKING -> MaskingTab(
                        uiState = uiState,
                        onToggleMasking = onToggleMasking,
                        onUpdateMaskerParams = onUpdateMaskerParams,
                        onCommitMaskerParams = onCommitMaskerParams
                    )
                    AppTab.HUM_LAB -> HumLabTab(
                        uiState = uiState,
                        onToggleHumCanceller = onToggleHumCanceller,
                        onLockDetectedDrone = onLockDetectedDrone,
                        onNudgeFrequency = onNudgeFrequency,
                        onNudgePhase = onNudgePhase,
                        onUpdateHumParams = onUpdateHumParams,
                        onCommitHumParams = onCommitHumParams
                    )
                }
            }
        }
    }
}

@Composable
private fun RoutingStatusPill(
    audio: AudioStatusSnapshot,
    hasMicPermission: Boolean,
    modifier: Modifier = Modifier
) {
    val isAmber = audio.micStaticFallbackActive
    val isMissingOutput = !isAmber && audio.outputRoute == OutputRoute.NONE

    val containerColor = when {
        isAmber -> QuietMaskColors.AmberContainer
        isMissingOutput -> QuietMaskColors.CoralContainer
        else -> QuietMaskColors.TealContainer
    }
    val borderColor = when {
        isAmber -> QuietMaskColors.AmberBorder
        isMissingOutput -> QuietMaskColors.CoralStop.copy(alpha = 0.55f)
        else -> QuietMaskColors.TealPrimary.copy(alpha = 0.45f)
    }
    val contentColor = when {
        isAmber -> QuietMaskColors.OnAmberContainer
        isMissingOutput -> QuietMaskColors.OnCoralContainer
        else -> QuietMaskColors.TealPrimary
    }
    val icon = when {
        isAmber -> Icons.Rounded.WarningAmber
        isMissingOutput -> Icons.Rounded.HeadsetOff
        else -> Icons.Rounded.Headphones
    }
    val label = formatRoutingPillLabel(audio, hasMicPermission)

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun formatRoutingPillLabel(
    audio: AudioStatusSnapshot,
    hasMicPermission: Boolean
): String {
    if (audio.micStaticFallbackActive) {
        return "BT SCO Fallback: Static Floor"
    }
    val outputLabel = when (audio.outputRoute) {
        OutputRoute.NONE -> return "No Headphones"
        OutputRoute.WIRED -> "Wired Headset"
        OutputRoute.BLUETOOTH_A2DP -> "BT A2DP"
        OutputRoute.USB -> "USB Audio"
    }
    if (!hasMicPermission) {
        return outputLabel
    }
    return when (audio.inputRoute) {
        InputRoute.BUILTIN_MIC -> "Built-in Mic → $outputLabel"
        InputRoute.OTHER -> "Ext. Mic → $outputLabel"
        InputRoute.BLUETOOTH_SCO_FALLBACK -> "BT SCO Fallback: Static Floor"
        InputRoute.NONE -> outputLabel
    }
}

@Composable
private fun PermissionBanner(
    permanentlyDenied: Boolean,
    onActionClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = QuietMaskColors.CoralContainer,
        border = BorderStroke(1.dp, QuietMaskColors.CoralStop.copy(alpha = 0.5f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.MicOff,
                contentDescription = null,
                tint = QuietMaskColors.OnCoralContainer,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "Microphone access is required for live on-device room metering. Audio is never saved.",
                style = MaterialTheme.typography.bodySmall,
                color = QuietMaskColors.OnCoralContainer,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(
                onClick = onActionClick,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = QuietMaskColors.CoralStop
                )
            ) {
                Text(if (permanentlyDenied) "Settings" else "Allow Mic")
            }
        }
    }
}
