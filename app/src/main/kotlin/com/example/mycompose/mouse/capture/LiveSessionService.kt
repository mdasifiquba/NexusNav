package com.example.mycompose.mouse.capture

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.example.mycompose.mouse.R
import com.example.mycompose.mouse.accessibility.ControlAccessibilityService
import com.example.mycompose.mouse.accessibility.GestureExecutor
import com.example.mycompose.mouse.accessibility.OverlayManager
import com.example.mycompose.mouse.accessibility.SafetyGuard
import com.example.mycompose.mouse.accessibility.UiTreeExtractor
import com.example.mycompose.mouse.auth.ApiKeyStore
import com.example.mycompose.mouse.auth.RoutineStore
import com.example.mycompose.mouse.live.GeminiLiveClient
import com.example.mycompose.mouse.live.GeminiLiveProtocol
import com.example.mycompose.mouse.ui.StartWidget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

/**
 * Foreground service (mediaProjection | microphone) owning the live Gemini WebSocket session,
 * screen & audio streaming, safety guard, and overlay cursor/captions.
 */
class LiveSessionService : Service(), ControlAccessibilityService.SessionBridge {

    enum class Status {
        IDLE,
        CONNECTING,
        ACTIVE,
    }

    private val main = Handler(Looper.getMainLooper())
    private val toolExecutor = Executors.newSingleThreadExecutor { Thread(it, "Mouse-ToolQueue") }

    private var accessibilityService: ControlAccessibilityService? = null
    private val safetyGuard = SafetyGuard()
    private val uiTreeExtractor = UiTreeExtractor()
    private var overlayManager: OverlayManager? = null
    private var gestureExecutor: GestureExecutor? = null
    private var audioPlayer: AudioPlayer? = null
    private var audioStreamer: AudioStreamer? = null
    private var screenCapturer: ScreenCapturer? = null
    private var liveClient: GeminiLiveClient? = null

    private val outputCaptionBuffer = StringBuilder()
    private val inputCaptionBuffer = StringBuilder()
    private var outputTurnFinished = false
    @Volatile
    private var userSpeaking = false
    private var previousAudioMode: Int? = null
    private var screenReceiverRegistered = false

    private val delayedThinkingRunnable = Runnable {
        if (activeInstance === this && !userSpeaking && liveClient?.isReady() == true) {
            overlayManager?.onPhaseStatus("Thinking…", active = true)
        }
    }

    private val resetProcessingRunnable = Runnable {
        if (activeInstance === this && !userSpeaking && liveClient?.isReady() == true) {
            overlayManager?.onPhaseStatus(getString(R.string.listening), active = true)
        }
    }

    private val timeoutRunnable = Runnable {
        endSession(getString(R.string.session_timeout), timedOut = true)
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                endSession("Screen locked")
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            endSession()
            return START_NOT_STICKY
        }
        if (activeInstance != null) return START_NOT_STICKY

        val projectionData = intent?.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
        val resultCode = intent?.getIntExtra(EXTRA_PROJECTION_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val ax = ControlAccessibilityService.instance
        val keyStore = ApiKeyStore(this)
        val apiKey = keyStore.getApiKey()
        val config = keyStore.getLiveConfig()

        if (projectionData == null || resultCode != Activity.RESULT_OK || ax == null || apiKey.isNullOrBlank()) {
            lastStatusMessageFlow.value = if (apiKey.isNullOrBlank()) {
                "Add a Gemini API key first."
            } else {
                "Screen sharing or NexusNav Controls unavailable."
            }
            stopSelf()
            return START_NOT_STICKY
        }

        activeInstance = this
        sessionStatusFlow.value = Status.CONNECTING
        lastStatusMessageFlow.value = getString(R.string.connecting)
        accessibilityService = ax
        ax.sessionBridge = this

        startForegroundNotification()
        registerReceiver(
            screenOffReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            Context.RECEIVER_NOT_EXPORTED,
        )
        screenReceiverRegistered = true
        StartWidget.refresh(this)

        try {
            val bounds = ax.windowTracker.currentScreenBounds()
            safetyGuard.reset()
            safetyGuard.updateScreenSize(bounds.width(), bounds.height())

            val overlays = OverlayManager(ax, keyStore.getCursorConfig())
            overlayManager = overlays
            val executor = GestureExecutor(ax, ax.windowTracker, safetyGuard, overlays, uiTreeExtractor)
            gestureExecutor = executor
            toolExecutor.execute { executor.warmAppCache() }
            configureCommunicationAudio()
            audioPlayer = AudioPlayer(
                onPlaybackStateChanged = { playing ->
                    overlayManager?.onAiSpeaking(playing)
                    if (playing) {
                        main.removeCallbacks(delayedThinkingRunnable)
                        main.removeCallbacks(resetProcessingRunnable)
                        overlayManager?.onPhaseStatus("Speaking…", active = true)
                    }
                },
            )

            // Immediately leave the setup UI so we capture the user's actual home/target screen.
            ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)

            val routineStore = RoutineStore(this)
            val savedRoutinesText = routineStore.listRoutines()
                .take(8)
                .joinToString("\n") { "- ${it.title}: ${it.instructions}" }
            val activeRoutinePrompt = intent.getStringExtra(EXTRA_ROUTINE_PROMPT).orEmpty()

            val setupOptions = GeminiLiveProtocol.SetupOptions(
                modelId = config.modelId,
                customSystemPrompt = config.systemPrompt,
                languageHint = config.language,
                savedRoutinesSummary = savedRoutinesText,
                memoryNotes = routineStore.getMemoryNotes(),
                activeRoutinePrompt = activeRoutinePrompt,
                vadIgnoreRoomNoise = config.vadIgnoreRoomNoise,
            )

            val client = GeminiLiveClient(
                apiKey = apiKey,
                setupOptions = setupOptions,
                listener = createLiveListener(),
            )
            liveClient = client
            client.connect()

            screenCapturer = ScreenCapturer(
                context = this,
                resultCode = resultCode,
                projectionData = projectionData,
                initialWidth = bounds.width(),
                initialHeight = bounds.height(),
                densityDpi = resources.configuration.densityDpi,
                isUserSpeaking = { false },
                onFrame = { jpegBase64, _, _ ->
                    handleCapturedFrame(jpegBase64)
                },
                onProjectionStopped = {
                    main.post { endSession("Screen sharing stopped") }
                },
            ).also { it.start() }

            audioStreamer = AudioStreamer(
                onAudioChunk = { pcmBase64 -> liveClient?.sendAudioChunk(pcmBase64) },
                onVoiceActivity = { speaking ->
                    userSpeaking = speaking
                    overlayManager?.onVoiceActivity(speaking)
                    if (liveClient?.isReady() == true) {
                        main.removeCallbacks(delayedThinkingRunnable)
                        main.removeCallbacks(resetProcessingRunnable)
                        if (speaking) {
                            overlayManager?.onPhaseStatus("Hearing…", active = true)
                        } else {
                            main.postDelayed(delayedThinkingRunnable, 420L)
                            main.postDelayed(resetProcessingRunnable, 2_800L)
                        }
                    }
                },
                onVoiceLevel = { level -> overlayManager?.onVoiceLevel(level) },
                onError = { err -> main.post { endSession(err) } },
            ).also { it.start() }

            val timeoutMs = config.maxSessionMinutes * 60_000L
            main.postDelayed(timeoutRunnable, timeoutMs)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start session: ${e.javaClass.simpleName}")
            endSession("Could not start live session.")
        }

        return START_NOT_STICKY
    }

    private fun startForegroundNotification() {
        val manager = getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.app_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )

        val stopIntent = Intent(this, LiveSessionService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_cursor)
            .setContentTitle(getString(R.string.session_active))
            .setContentText("Sharing screen and microphone with Gemini Live")
            .addAction(
                Notification.Action.Builder(
                    null,
                    getString(R.string.session_stop),
                    stopPending,
                ).build(),
            )
            .setContentIntent(stopPending)
            .setOngoing(true)
            .build()

        startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
    }

    private fun createLiveListener() = object : GeminiLiveClient.Listener {
        override fun onSetupComplete() {
            main.post {
                if (activeInstance !== this@LiveSessionService) return@post
                sessionStatusFlow.value = Status.ACTIVE
                lastStatusMessageFlow.value = getString(R.string.listening)
                overlayManager?.onConnected()
                onAccessibilityObserved()
                screenCapturer?.requestImmediateFrame()
            }
        }

        override fun onAudioChunk(pcmBase64: String, mimeType: String) {
            audioPlayer?.enqueue(pcmBase64)
        }

        override fun onInputTranscription(text: String) {
            synchronized(inputCaptionBuffer) {
                outputCaptionBuffer.setLength(0)
                outputTurnFinished = false
                inputCaptionBuffer.append(text)
                val preview = inputCaptionBuffer.toString().trim()
                if (preview.isNotEmpty()) {
                    overlayManager?.showCaption("You: $preview")
                }
            }
        }

        override fun onOutputTranscription(text: String) {
            main.removeCallbacks(delayedThinkingRunnable)
            main.removeCallbacks(resetProcessingRunnable)
            synchronized(outputCaptionBuffer) {
                if (outputTurnFinished) {
                    outputCaptionBuffer.setLength(0)
                    outputTurnFinished = false
                }
                inputCaptionBuffer.setLength(0)
                outputCaptionBuffer.append(text)
                val caption = outputCaptionBuffer.toString().trim()
                if (caption.isNotEmpty()) {
                    overlayManager?.showCaption(caption)
                }
            }
        }

        override fun onInterrupted() {
            main.removeCallbacks(delayedThinkingRunnable)
            main.removeCallbacks(resetProcessingRunnable)
            audioPlayer?.flushOnInterrupt()
            synchronized(outputCaptionBuffer) {
                outputCaptionBuffer.setLength(0)
                outputTurnFinished = false
            }
            synchronized(inputCaptionBuffer) { inputCaptionBuffer.setLength(0) }
            overlayManager?.onAiSpeaking(false)
            overlayManager?.clearCaption()
            overlayManager?.onPhaseStatus(getString(R.string.listening), active = true)
        }

        override fun onTurnComplete() {
            main.removeCallbacks(delayedThinkingRunnable)
            main.removeCallbacks(resetProcessingRunnable)
            synchronized(outputCaptionBuffer) { outputTurnFinished = true }
            synchronized(inputCaptionBuffer) { inputCaptionBuffer.setLength(0) }
            overlayManager?.onPhaseStatus(getString(R.string.listening), active = true)
        }

        override fun onToolCalls(calls: List<GeminiLiveProtocol.ToolCallRequest>) {
            main.removeCallbacks(delayedThinkingRunnable)
            main.removeCallbacks(resetProcessingRunnable)
            overlayManager?.onPhaseStatus("Working…", active = true)
            toolExecutor.execute {
                processToolCallsSequentially(calls)
            }
        }

        override fun onError(message: String) {
            main.post { endSession("Gemini Live error: $message") }
        }

        override fun onClosed(reason: String) {
            main.post { endSession() }
        }
    }

    private fun handleCapturedFrame(jpegBase64: String) {
        val client = liveClient ?: return
        if (!client.canSendVideoFrame()) return
        client.sendScreenFrame(jpegBase64)
    }

    private fun configureCommunicationAudio() {
        val am = getSystemService(AudioManager::class.java) ?: return
        runCatching {
            previousAudioMode = am.mode
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            val devices = am.availableCommunicationDevices
            val hasExternalAudio = devices.any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
            if (!hasExternalAudio) {
                devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?.let { am.setCommunicationDevice(it) }
            }
        }
    }

    private fun restoreCommunicationAudio() {
        val am = getSystemService(AudioManager::class.java) ?: return
        runCatching {
            am.clearCommunicationDevice()
            previousAudioMode?.let { am.mode = it }
            previousAudioMode = null
        }
    }

    private fun processToolCallsSequentially(calls: List<GeminiLiveProtocol.ToolCallRequest>) {
        for (call in calls) {
            if (activeInstance !== this) return
            val validated = GeminiLiveProtocol.parseAndValidateToolCall(call)
            if (validated.isFailure) {
                val err = validated.exceptionOrNull()?.message ?: "Invalid tool arguments"
                liveClient?.sendToolResponse(
                    callId = call.id,
                    name = call.name,
                    success = false,
                    message = err,
                    generation = safetyGuard.captureGeneration(),
                    screenWidth = safetyGuard.screenWidth,
                    screenHeight = safetyGuard.screenHeight,
                    focusedApp = safetyGuard.focusedPackage,
                )
                continue
            }

            val action = validated.getOrThrow()
            if (action is GeminiLiveProtocol.ValidatedAction.EndSession) {
                liveClient?.sendToolResponse(
                    callId = call.id,
                    name = call.name,
                    success = true,
                    message = action.reason,
                    generation = safetyGuard.captureGeneration(),
                    screenWidth = safetyGuard.screenWidth,
                    screenHeight = safetyGuard.screenHeight,
                    focusedApp = safetyGuard.focusedPackage,
                )
                main.post { endSession(action.reason) }
                return
            }

            val latch = java.util.concurrent.CountDownLatch(1)
            var result = GestureExecutor.ExecutionResult(false, "Gesture executor unavailable")
            val executor = gestureExecutor
            if (executor != null) {
                executor.execute(action) { res ->
                    result = res
                    latch.countDown()
                }
                latch.await(5, java.util.concurrent.TimeUnit.SECONDS)
            } else {
                latch.countDown()
            }

            if (result.success) {
                screenCapturer?.requestImmediateFrame(delayMs = 50L)
            }

            val shouldIncludeElements = executor != null &&
                action !is GeminiLiveProtocol.ValidatedAction.GetScreenElements &&
                action !is GeminiLiveProtocol.ValidatedAction.ReadScreenText &&
                action !is GeminiLiveProtocol.ValidatedAction.OpenApp &&
                action !is GeminiLiveProtocol.ValidatedAction.GoogleSearch &&
                action !is GeminiLiveProtocol.ValidatedAction.Scroll &&
                action !is GeminiLiveProtocol.ValidatedAction.StartAutoScroll &&
                action !is GeminiLiveProtocol.ValidatedAction.StopAutoScroll &&
                action !is GeminiLiveProtocol.ValidatedAction.DrawAnnotation &&
                action !is GeminiLiveProtocol.ValidatedAction.ClearAnnotations

            val uiSummary = if (shouldIncludeElements && result.success) {
                val snapLatch = java.util.concurrent.CountDownLatch(1)
                var summary: String? = null
                main.post {
                    summary = executor?.captureUiSummary(maxItems = 22)
                    snapLatch.countDown()
                }
                snapLatch.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                summary
            } else {
                null
            }

            liveClient?.sendToolResponse(
                callId = call.id,
                name = call.name,
                success = result.success,
                message = result.message,
                generation = safetyGuard.captureGeneration(),
                screenWidth = safetyGuard.screenWidth,
                screenHeight = safetyGuard.screenHeight,
                focusedApp = safetyGuard.focusedPackage,
                uiElementsSummary = uiSummary,
            )
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onAccessibilityObserved()
    }

    override fun onUserTouchInteraction() {
        safetyGuard.onUserTouch()
        gestureExecutor?.stopAutoScroll()
        overlayManager?.onUserTouchInterrupted()
        screenCapturer?.requestImmediateFrame()
    }

    override fun onAccessibilityObserved() {
        val ax = accessibilityService ?: return
        val bounds = ax.windowTracker.currentScreenBounds()
        val resized = safetyGuard.updateScreenSize(bounds.width(), bounds.height())
        if (resized) {
            screenCapturer?.resize(bounds.width(), bounds.height())
        }
        val target = runCatching { ax.windowTracker.currentTarget() }.getOrNull()
        val targetChanged = safetyGuard.updateTarget(
            safe = target != null,
            windowId = target?.windowId ?: -1,
            packageName = target?.packageName,
        )
        if (targetChanged || resized) {
            overlayManager?.onTargetChanged(target != null)
            screenCapturer?.requestImmediateFrame()
        }
    }

    override fun onAccessibilityDisconnected() {
        main.post { endSession("NexusNav Controls disconnected") }
    }

    fun endSession(reason: String? = null, timedOut: Boolean = false) {
        if (activeInstance !== this) return
        activeInstance = null
        sessionStatusFlow.value = Status.IDLE
        lastStatusMessageFlow.value = reason.orEmpty()

        main.removeCallbacksAndMessages(null)
        if (screenReceiverRegistered) {
            screenReceiverRegistered = false
            runCatching { unregisterReceiver(screenOffReceiver) }
        }

        accessibilityService?.let {
            if (it.sessionBridge === this) it.sessionBridge = null
        }
        accessibilityService = null

        runCatching { audioStreamer?.close() }
        audioStreamer = null
        runCatching { screenCapturer?.close() }
        screenCapturer = null
        runCatching { liveClient?.close() }
        liveClient = null
        runCatching { audioPlayer?.close() }
        audioPlayer = null
        restoreCommunicationAudio()

        val overlays = overlayManager
        overlayManager = null
        if (timedOut && reason != null && overlays != null) {
            overlays.showEndPill(reason)
        }
        overlays?.close()
        gestureExecutor?.stopAutoScroll()
        gestureExecutor = null
        safetyGuard.reset()
        toolExecutor.shutdownNow()

        if (reason == null) {
            ApiKeyStore(this).setSessionCompletedForWidgetOffer()
        }
        StartWidget.refresh(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        endSession()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MouseSessionService"
        private const val CHANNEL_ID = "mouse_live_session"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_STOP = "com.example.mycompose.mouse.ACTION_STOP"
        const val EXTRA_PROJECTION_CODE = "projection_code"
        const val EXTRA_PROJECTION_DATA = "projection_data"
        const val EXTRA_ROUTINE_PROMPT = "routine_prompt"

        @Volatile
        var activeInstance: LiveSessionService? = null
            private set

        private val sessionStatusFlow = MutableStateFlow(Status.IDLE)
        val sessionStatus = sessionStatusFlow.asStateFlow()

        private val lastStatusMessageFlow = MutableStateFlow("")
        val lastStatusMessage = lastStatusMessageFlow.asStateFlow()
    }
}
