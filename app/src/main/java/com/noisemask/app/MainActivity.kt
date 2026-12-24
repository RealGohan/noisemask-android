package com.noisemask.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.noisemask.app.audio.AudioStatusSnapshot
import com.noisemask.app.audio.EngineMode
import com.noisemask.app.audio.OutputRoute
import com.noisemask.app.data.PreferencesRepository
import com.noisemask.app.dsp.HumParams
import com.noisemask.app.dsp.MaskerParams
import com.noisemask.app.service.MaskingForegroundService
import com.noisemask.app.service.ServiceActions
import com.noisemask.app.ui.MaskingController
import com.noisemask.app.ui.MaskingViewModel
import com.noisemask.app.ui.QuietMaskScreen
import com.noisemask.app.ui.QuietMaskTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val bridgeViewModel: ServiceBridgeViewModel by viewModels()

    private val maskingViewModel: MaskingViewModel by viewModels {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return MaskingViewModel(
                    preferencesRepository = PreferencesRepository.create(applicationContext),
                    controller = bridgeViewModel.controller
                ) as T
            }
        }
    }

    private var localBinder: MaskingForegroundService.LocalBinder? = null
    private var serviceBindRequested = false
    private var isActivityStarted = false
    private var lastKnownMicPermission = false
    private var hasRequestedInitialPermissions = false
    private var hasRequestedMicOnce = false
    private val micPermanentlyDenied = mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val granted = hasRecordAudioPermission()
        applyMicPermissionState(granted)
        updatePermanentDenialFlag()
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? MaskingForegroundService.LocalBinder ?: return
            localBinder = binder
            bridgeViewModel.controller.attach(binder)
            if (isActivityStarted) {
                binder.setUiVisible(true)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            localBinder?.let { bridgeViewModel.controller.detach(it) }
            localBinder = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        hasRequestedInitialPermissions = savedInstanceState?.getBoolean(KEY_INITIAL_PERMS_REQUESTED) ?: false
        hasRequestedMicOnce = savedInstanceState?.getBoolean(KEY_MIC_REQUESTED_ONCE) ?: false

        val initialMicGranted = hasRecordAudioPermission()
        lastKnownMicPermission = initialMicGranted
        maskingViewModel.onMicPermissionResult(initialMicGranted)
        updatePermanentDenialFlag()

        if (!hasRequestedInitialPermissions) {
            hasRequestedInitialPermissions = true
            val missing = missingStartupPermissions()
            if (missing.isNotEmpty()) {
                if (missing.contains(Manifest.permission.RECORD_AUDIO)) {
                    hasRequestedMicOnce = true
                }
                permissionLauncher.launch(missing)
            }
        }

        setContent {
            val uiState by maskingViewModel.uiState.collectAsState()
            QuietMaskTheme {
                QuietMaskScreen(
                    uiState = uiState,
                    micPermissionPermanentlyDenied = micPermanentlyDenied.value,
                    onSelectTab = maskingViewModel::selectTab,
                    onRequestMicPermission = ::requestMicPermissionOrOpenSettings,
                    onToggleMasking = { handleToggleSession(EngineMode.MASKING) },
                    onToggleHumCanceller = { handleToggleSession(EngineMode.HUM_CANCELLER) },
                    onLockDetectedDrone = maskingViewModel::lockDetectedDrone,
                    onNudgeFrequency = maskingViewModel::nudgeFrequency,
                    onNudgePhase = maskingViewModel::nudgePhase,
                    onUpdateMaskerParams = { persist, transform ->
                        maskingViewModel.updateMaskerParams(persist = persist, transform = transform)
                    },
                    onCommitMaskerParams = maskingViewModel::commitMaskerParams,
                    onUpdateHumParams = { persist, transform ->
                        maskingViewModel.updateHumParams(persist = persist, transform = transform)
                    },
                    onCommitHumParams = maskingViewModel::commitHumParams
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_INITIAL_PERMS_REQUESTED, hasRequestedInitialPermissions)
        outState.putBoolean(KEY_MIC_REQUESTED_ONCE, hasRequestedMicOnce)
    }

    override fun onStart() {
        super.onStart()
        isActivityStarted = true
        applyMicPermissionState(hasRecordAudioPermission())
        updatePermanentDenialFlag()

        val intent = Intent(this, MaskingForegroundService::class.java)
        serviceBindRequested = bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        localBinder?.setUiVisible(true)
    }

    override fun onResume() {
        super.onResume()
        applyMicPermissionState(hasRecordAudioPermission())
        updatePermanentDenialFlag()
    }

    override fun onStop() {
        isActivityStarted = false
        localBinder?.let { binder ->
            binder.setUiVisible(false)
            bridgeViewModel.controller.detach(binder)
        }
        localBinder = null
        if (serviceBindRequested) {
            runCatching { unbindService(serviceConnection) }
            serviceBindRequested = false
        }
        super.onStop()
    }

    private fun handleToggleSession(targetMode: EngineMode) {
        val state = maskingViewModel.uiState.value
        val alreadyInTargetMode = state.audio.mode == targetMode
        if (!alreadyInTargetMode &&
            state.audio.outputRoute != OutputRoute.NONE &&
            !state.hasMicPermission
        ) {
            requestMicPermissionOrOpenSettings()
            return
        }

        if (!alreadyInTargetMode &&
            localBinder == null &&
            state.audio.outputRoute != OutputRoute.NONE &&
            state.hasMicPermission
        ) {
            val action = if (targetMode == EngineMode.MASKING) {
                ServiceActions.ACTION_START_MASKING
            } else {
                ServiceActions.ACTION_START_HUM
            }
            val startIntent = Intent(this, MaskingForegroundService::class.java).apply {
                this.action = action
            }
            ContextCompat.startForegroundService(this, startIntent)
            return
        }

        when (targetMode) {
            EngineMode.MASKING -> maskingViewModel.toggleMasking()
            EngineMode.HUM_CANCELLER -> maskingViewModel.toggleHumCanceller()
            EngineMode.STOPPED, EngineMode.PREVIEW_ONLY -> Unit
        }
    }

    private fun requestMicPermissionOrOpenSettings() {
        if (hasRecordAudioPermission()) {
            applyMicPermissionState(true)
            updatePermanentDenialFlag()
            return
        }
        if (micPermanentlyDenied.value) {
            val settingsIntent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
            startActivity(settingsIntent)
            return
        }
        hasRequestedMicOnce = true
        val permissions = missingStartupPermissions().ifEmpty {
            arrayOf(Manifest.permission.RECORD_AUDIO)
        }
        permissionLauncher.launch(permissions)
    }

    private fun applyMicPermissionState(granted: Boolean) {
        val previouslyGranted = lastKnownMicPermission
        lastKnownMicPermission = granted
        maskingViewModel.onMicPermissionResult(granted)

        // AudioEngine only opens preview capture on !wasVisible && mode == STOPPED,
        // so bounce visibility when RECORD_AUDIO is granted in-place while started.
        if (!previouslyGranted && granted && isActivityStarted) {
            localBinder?.let { binder ->
                binder.setUiVisible(false)
                binder.setUiVisible(true)
            }
        }
    }

    private fun updatePermanentDenialFlag() {
        micPermanentlyDenied.value = !hasRecordAudioPermission() &&
            hasRequestedMicOnce &&
            !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun missingStartupPermissions(): Array<String> {
        val missing = mutableListOf<String>()
        if (!hasRecordAudioPermission()) {
            missing += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            missing += Manifest.permission.POST_NOTIFICATIONS
        }
        return missing.toTypedArray()
    }

    private class ServiceBridgeViewModel : ViewModel() {
        val controller = AttachableMaskingController()

        override fun onCleared() {
            controller.release()
            super.onCleared()
        }
    }

    private class AttachableMaskingController : MaskingController {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val _engineState = MutableStateFlow(AudioStatusSnapshot())
        override val engineState: StateFlow<AudioStatusSnapshot> = _engineState.asStateFlow()

        private var binder: MaskingForegroundService.LocalBinder? = null
        private var observeJob: Job? = null

        fun attach(newBinder: MaskingForegroundService.LocalBinder) {
            binder = newBinder
            observeJob?.cancel()
            _engineState.value = newBinder.engineState.value
            observeJob = scope.launch {
                newBinder.engineState.collect { snapshot ->
                    _engineState.value = snapshot
                }
            }
        }

        fun detach(oldBinder: MaskingForegroundService.LocalBinder) {
            if (binder !== oldBinder) return
            observeJob?.cancel()
            observeJob = null
            binder = null
        }

        fun release() {
            observeJob?.cancel()
            observeJob = null
            binder = null
            scope.cancel()
        }

        override fun startMasking() {
            binder?.startMasking()
        }

        override fun startHumCanceller() {
            binder?.startHumCanceller()
        }

        override fun stopActiveSession() {
            binder?.stopActiveSession()
        }

        override fun updateMaskerParams(params: MaskerParams) {
            binder?.updateMaskerParams(params)
        }

        override fun updateHumParams(params: HumParams) {
            binder?.updateHumParams(params)
        }
    }

    private companion object {
        const val KEY_INITIAL_PERMS_REQUESTED = "initial_perms_requested"
        const val KEY_MIC_REQUESTED_ONCE = "mic_requested_once"
    }
}
