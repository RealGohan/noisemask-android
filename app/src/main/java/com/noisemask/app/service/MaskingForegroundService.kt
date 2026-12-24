package com.noisemask.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.noisemask.app.MainActivity
import com.noisemask.app.R
import com.noisemask.app.audio.AudioEngine
import com.noisemask.app.audio.AudioStatusSnapshot
import com.noisemask.app.audio.EngineMode
import com.noisemask.app.data.PreferencesRepository
import com.noisemask.app.dsp.HumParams
import com.noisemask.app.dsp.MaskerParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executor

object ServiceActions {
    const val ACTION_START_MASKING = "com.noisemask.app.action.START_MASKING"
    const val ACTION_START_HUM = "com.noisemask.app.action.START_HUM"
    const val ACTION_STOP = "com.noisemask.app.action.STOP"
    const val ACTION_NOTIFICATION_STOP = "com.noisemask.app.action.NOTIFICATION_STOP"
}

/**
 * Pure JVM notification copy and mode/action mapping helpers (zero android.* references).
 */
object ServiceNotificationCopy {
    fun buildNotificationSummary(mode: EngineMode, micStaticFallback: Boolean): String = when (mode) {
        EngineMode.MASKING -> if (micStaticFallback) {
            "Static floor masking (BT mic override avoided)"
        } else {
            "Adaptive masking active (pure isolation)"
        }
        EngineMode.HUM_CANCELLER -> "Experimental hum canceller active"
        EngineMode.PREVIEW_ONLY, EngineMode.STOPPED -> "Masking stopped"
    }

    fun actionForMode(mode: EngineMode): String = when (mode) {
        EngineMode.MASKING -> ServiceActions.ACTION_START_MASKING
        EngineMode.HUM_CANCELLER -> ServiceActions.ACTION_START_HUM
        EngineMode.PREVIEW_ONLY, EngineMode.STOPPED -> ServiceActions.ACTION_STOP
    }

    fun isActiveOutputMode(mode: EngineMode): Boolean {
        return mode == EngineMode.MASKING || mode == EngineMode.HUM_CANCELLER
    }
}

class MaskingForegroundService : Service() {

    inner class LocalBinder : Binder() {
        val engineState: StateFlow<AudioStatusSnapshot>
            get() = audioEngine.state

        fun setUiVisible(visible: Boolean) {
            audioEngine.setUiVisible(visible)
        }

        fun startMasking() {
            startOutputSession(targetMode = EngineMode.MASKING, startId = null)
        }

        fun startHumCanceller() {
            startOutputSession(targetMode = EngineMode.HUM_CANCELLER, startId = null)
        }

        fun stopActiveSession() {
            stopSession(viaInterruption = false, startId = null)
        }

        fun updateMaskerParams(params: MaskerParams) {
            audioEngine.updateMaskerParams(params)
        }

        fun updateHumParams(params: HumParams) {
            audioEngine.updateHumParams(params)
        }
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var audioEngine: AudioEngine
    private lateinit var preferencesRepository: PreferencesRepository
    private lateinit var audioManager: AudioManager
    private lateinit var notificationManager: NotificationManager

    private var boundClientCount = 0
    private var isForeground = false
    private var lastNotifiedMode: EngineMode? = null
    private var lastNotifiedFallback: Boolean? = null
    private var noisyReceiverRegistered = false
    private var api31ModeListenerHandle: Any? = null
    private var legacyCallPollJob: Job? = null

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                handleAudioInterruption()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureNotificationChannel()

        audioEngine = AudioEngine(this)
        preferencesRepository = PreferencesRepository.create(this)
        registerNoisyReceiver()

        serviceScope.launch {
            var lastAppliedMasker: MaskerParams? = null
            var lastAppliedHum: HumParams? = null
            preferencesRepository.settingsFlow
                .distinctUntilChanged()
                .collect { settings ->
                    if (settings.masker != lastAppliedMasker) {
                        lastAppliedMasker = settings.masker
                        audioEngine.updateMaskerParams(settings.masker)
                    }
                    if (settings.hum != lastAppliedHum) {
                        lastAppliedHum = settings.hum
                        audioEngine.updateHumParams(settings.hum)
                    }
                }
        }

        serviceScope.launch {
            audioEngine.state.collect { snapshot ->
                handleEngineStateChanged(snapshot)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        boundClientCount++
        return binder
    }

    override fun onRebind(intent: Intent?) {
        boundClientCount++
    }

    override fun onUnbind(intent: Intent?): Boolean {
        boundClientCount = (boundClientCount - 1).coerceAtLeast(0)
        if (boundClientCount == 0 &&
            !isForeground &&
            !ServiceNotificationCopy.isActiveOutputMode(audioEngine.state.value.mode)
        ) {
            stopSelf()
        }
        return true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val promoteOnly = intent?.getBooleanExtra(EXTRA_PROMOTE_ONLY, false) == true

        when (action) {
            ServiceActions.ACTION_START_MASKING -> {
                if (promoteOnly) {
                    handlePromoteOnlyStart(startId)
                } else {
                    startOutputSession(targetMode = EngineMode.MASKING, startId = startId)
                }
            }
            ServiceActions.ACTION_START_HUM -> {
                if (promoteOnly) {
                    handlePromoteOnlyStart(startId)
                } else {
                    startOutputSession(targetMode = EngineMode.HUM_CANCELLER, startId = startId)
                }
            }
            ServiceActions.ACTION_STOP,
            ServiceActions.ACTION_NOTIFICATION_STOP -> {
                stopSession(viaInterruption = false, startId = startId)
            }
            else -> {
                if (!isForeground &&
                    !ServiceNotificationCopy.isActiveOutputMode(audioEngine.state.value.mode)
                ) {
                    stopSelfForCommandOrUnbound(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopCallMonitoring()
        unregisterNoisyReceiver()
        // Cancel collectors before release() so the final STOPPED snapshot does not re-enter stop logic.
        serviceScope.cancel()
        if (::audioEngine.isInitialized) {
            audioEngine.release()
        }
        super.onDestroy()
    }

    private fun handlePromoteOnlyStart(startId: Int) {
        val snapshot = audioEngine.state.value
        if (!hasRecordAudioPermission()) {
            audioEngine.stopAll()
            satisfyForegroundWindowAndStop(startId)
            return
        }
        if (isCallAudioMode(audioManager.mode)) {
            audioEngine.onBecomingNoisyOrCall()
            satisfyForegroundWindowAndStop(startId)
            return
        }
        if (!ServiceNotificationCopy.isActiveOutputMode(snapshot.mode)) {
            satisfyForegroundWindowAndStop(startId)
            return
        }
        if (!enterForeground(snapshot)) {
            audioEngine.stopAll()
            satisfyForegroundWindowAndStop(startId)
            return
        }
        startCallMonitoring()
    }

    private fun startOutputSession(targetMode: EngineMode, startId: Int?) {
        if (!hasRecordAudioPermission()) {
            audioEngine.stopAll()
            if (startId != null) {
                satisfyForegroundWindowAndStop(startId)
            } else {
                stopCallMonitoring()
                stopForegroundCompat()
                stopSelfIfUnbound()
            }
            return
        }
        if (isCallAudioMode(audioManager.mode)) {
            audioEngine.onBecomingNoisyOrCall()
            if (startId != null) {
                satisfyForegroundWindowAndStop(startId)
            } else {
                stopCallMonitoring()
                stopForegroundCompat()
                stopSelfIfUnbound()
            }
            return
        }

        when (targetMode) {
            EngineMode.MASKING -> audioEngine.startMasking()
            EngineMode.HUM_CANCELLER -> audioEngine.startHumCanceller()
            EngineMode.PREVIEW_ONLY, EngineMode.STOPPED -> {
                stopSession(viaInterruption = false, startId = startId)
                return
            }
        }

        val snapshot = audioEngine.state.value
        if (!ServiceNotificationCopy.isActiveOutputMode(snapshot.mode)) {
            // Preserve startBlockedReason set by AudioEngine (e.g., OutputRoute.NONE).
            if (startId != null) {
                satisfyForegroundWindowAndStop(startId)
            } else {
                stopCallMonitoring()
                stopForegroundCompat()
                stopSelfIfUnbound()
            }
            return
        }

        if (!enterForeground(snapshot)) {
            audioEngine.stopAll()
            if (startId != null) {
                satisfyForegroundWindowAndStop(startId)
            } else {
                stopCallMonitoring()
                stopForegroundCompat()
                stopSelfIfUnbound()
            }
            return
        }

        startCallMonitoring()

        if (startId == null) {
            val promoteIntent = Intent(this, MaskingForegroundService::class.java).apply {
                action = ServiceNotificationCopy.actionForMode(snapshot.mode)
                putExtra(EXTRA_PROMOTE_ONLY, true)
            }
            try {
                ContextCompat.startForegroundService(this, promoteIntent)
            } catch (_: SecurityException) {
                audioEngine.stopAll()
                stopCallMonitoring()
                stopForegroundCompat()
                stopSelfIfUnbound()
            } catch (_: IllegalStateException) {
                audioEngine.stopAll()
                stopCallMonitoring()
                stopForegroundCompat()
                stopSelfIfUnbound()
            }
        }
    }

    private fun handleEngineStateChanged(snapshot: AudioStatusSnapshot) {
        if (!isForeground) return
        if (!ServiceNotificationCopy.isActiveOutputMode(snapshot.mode)) {
            stopCallMonitoring()
            stopForegroundCompat()
            stopSelfIfUnbound()
            return
        }
        updateNotificationIfNeeded(snapshot)
    }

    private fun handleAudioInterruption() {
        if (!isForeground && !ServiceNotificationCopy.isActiveOutputMode(audioEngine.state.value.mode)) {
            return
        }
        stopSession(viaInterruption = true, startId = null)
    }

    private fun stopSession(viaInterruption: Boolean, startId: Int?) {
        if (viaInterruption) {
            audioEngine.onBecomingNoisyOrCall()
        } else {
            audioEngine.stopAll()
        }
        stopCallMonitoring()
        stopForegroundCompat()
        stopSelfForCommandOrUnbound(startId)
    }

    private fun enterForeground(snapshot: AudioStatusSnapshot): Boolean {
        if (!hasRecordAudioPermission()) return false
        ensureNotificationChannel()
        val notification = buildNotification(snapshot.mode, snapshot.micStaticFallbackActive)
        val foregroundType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        }
        return try {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, foregroundType)
            isForeground = true
            lastNotifiedMode = snapshot.mode
            lastNotifiedFallback = snapshot.micStaticFallbackActive
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    private fun satisfyForegroundWindowAndStop(startId: Int) {
        ensureNotificationChannel()
        val notification = buildNotification(EngineMode.STOPPED, micStaticFallback = false)
        // Always satisfy Android 14/15 startForegroundService contract without MICROPHONE permission.
        try {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } catch (_: SecurityException) {
            // Fall through to clean shutdown.
        } catch (_: IllegalStateException) {
            // Fall through to clean shutdown.
        }
        stopCallMonitoring()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        isForeground = false
        lastNotifiedMode = null
        lastNotifiedFallback = null
        stopSelf(startId)
    }

    private fun updateNotificationIfNeeded(snapshot: AudioStatusSnapshot) {
        if (snapshot.mode == lastNotifiedMode &&
            snapshot.micStaticFallbackActive == lastNotifiedFallback
        ) {
            return
        }
        lastNotifiedMode = snapshot.mode
        lastNotifiedFallback = snapshot.micStaticFallbackActive
        val notification = buildNotification(snapshot.mode, snapshot.micStaticFallbackActive)
        runCatching { notificationManager.notify(NOTIF_ID, notification) }
    }

    private fun stopForegroundCompat() {
        if (!isForeground) return
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        isForeground = false
        lastNotifiedMode = null
        lastNotifiedFallback = null
    }

    private fun stopSelfForCommandOrUnbound(startId: Int?) {
        if (startId != null) {
            stopSelf(startId)
        } else {
            stopSelfIfUnbound()
        }
    }

    private fun stopSelfIfUnbound() {
        if (boundClientCount == 0) {
            stopSelf()
        }
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        ContextCompat.registerReceiver(
            this,
            becomingNoisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        noisyReceiverRegistered = true
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        runCatching { unregisterReceiver(becomingNoisyReceiver) }
        noisyReceiverRegistered = false
    }

    private fun startCallMonitoring() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (api31ModeListenerHandle == null) {
                api31ModeListenerHandle = Api31AudioModeMonitor.register(
                    audioManager = audioManager,
                    executor = ContextCompat.getMainExecutor(this)
                ) { mode ->
                    if (isCallAudioMode(mode)) {
                        handleAudioInterruption()
                    }
                }
            }
        } else {
            if (legacyCallPollJob?.isActive == true) return
            legacyCallPollJob = serviceScope.launch {
                while (isActive) {
                    if (isCallAudioMode(audioManager.mode)) {
                        handleAudioInterruption()
                        break
                    }
                    delay(CALL_MODE_POLL_INTERVAL_MS)
                }
            }
        }
    }

    private fun stopCallMonitoring() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            api31ModeListenerHandle?.let { handle ->
                runCatching { Api31AudioModeMonitor.unregister(audioManager, handle) }
            }
            api31ModeListenerHandle = null
        }
        legacyCallPollJob?.cancel()
        legacyCallPollJob = null
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun isCallAudioMode(audioMode: Int): Boolean {
        return audioMode == AudioManager.MODE_IN_CALL ||
            audioMode == AudioManager.MODE_IN_COMMUNICATION ||
            audioMode == AudioManager.MODE_RINGTONE
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            NOTIFICATION_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = NOTIFICATION_CHANNEL_DESCRIPTION
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(mode: EngineMode, micStaticFallback: Boolean): Notification {
        val contentIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_APP,
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, MaskingForegroundService::class.java).apply {
            action = ServiceActions.ACTION_NOTIFICATION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            REQUEST_STOP_ACTION,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(ServiceNotificationCopy.buildNotificationSummary(mode, micStaticFallback))
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPendingIntent)
            .build()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private object Api31AudioModeMonitor {
        fun register(
            audioManager: AudioManager,
            executor: Executor,
            onModeChanged: (Int) -> Unit
        ): Any {
            val listener = AudioManager.OnModeChangedListener { mode -> onModeChanged(mode) }
            audioManager.addOnModeChangedListener(executor, listener)
            return listener
        }

        fun unregister(audioManager: AudioManager, listenerHandle: Any) {
            audioManager.removeOnModeChangedListener(
                listenerHandle as AudioManager.OnModeChangedListener
            )
        }
    }

    companion object {
        const val NOTIFICATION_CHANNEL_ID = "quietmask_playback"
        private const val NOTIFICATION_CHANNEL_NAME = "QuietMask Playback"
        private const val NOTIFICATION_CHANNEL_DESCRIPTION = "Active QuietMask audio session controls"
        private const val NOTIF_ID = 1001
        private const val REQUEST_OPEN_APP = 101
        private const val REQUEST_STOP_ACTION = 102
        private const val EXTRA_PROMOTE_ONLY = "com.noisemask.app.extra.PROMOTE_ONLY"
        private const val CALL_MODE_POLL_INTERVAL_MS = 500L
    }
}
