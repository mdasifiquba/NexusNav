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
import android.speech.tts.TextToSpeech
import android.util.Log
import com.example.mycompose.mouse.R
import com.example.mycompose.mouse.accessibility.ControlAccessibilityService
import com.example.mycompose.mouse.accessibility.DrawingPatternVectorizer
import com.example.mycompose.mouse.accessibility.GestureExecutor
import com.example.mycompose.mouse.accessibility.OverlayManager
import com.example.mycompose.mouse.accessibility.SafetyGuard
import com.example.mycompose.mouse.accessibility.ShapeGenerator
import com.example.mycompose.mouse.accessibility.TeachSessionRecorder
import com.example.mycompose.mouse.accessibility.TicTacToeEngine
import com.example.mycompose.mouse.accessibility.UiTreeExtractor
import com.example.mycompose.mouse.auth.ApiKeyStore
import com.example.mycompose.mouse.auth.RoutineStore
import com.example.mycompose.mouse.live.GeminiLiveClient
import com.example.mycompose.mouse.live.GeminiLiveProtocol
import com.example.mycompose.mouse.live.GoalSessionTracker
import com.example.mycompose.mouse.live.HttpVisionAgentClient
import com.example.mycompose.mouse.live.LocalCommandRouter
import com.example.mycompose.mouse.ui.StartWidget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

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
    private val httpExecutor = Executors.newSingleThreadExecutor { Thread(it, "Mouse-HttpAgent") }

    private var accessibilityService: ControlAccessibilityService? = null
    private val safetyGuard = SafetyGuard()
    private val uiTreeExtractor = UiTreeExtractor()
    private val teachRecorder = TeachSessionRecorder()
    private var overlayManager: OverlayManager? = null
    private var gestureExecutor: GestureExecutor? = null
    private var audioPlayer: AudioPlayer? = null
    private var audioStreamer: AudioStreamer? = null
    private var speechStreamer: SpeechCommandStreamer? = null
    private var textToSpeech: TextToSpeech? = null
    private var screenCapturer: ScreenCapturer? = null
    private var liveClient: GeminiLiveClient? = null
    private var activeConfig: ApiKeyStore.LiveConfig = ApiKeyStore.LiveConfig()
    private var activeCursorConfig: ApiKeyStore.CursorConfig = ApiKeyStore.CursorConfig()
    private var activeApiKey: String = ""
    private var liveSetupOptions: GeminiLiveProtocol.SetupOptions? = null
    private var liveReconnectAttempts = 0

    private val outputCaptionBuffer = StringBuilder()
    private val inputCaptionBuffer = StringBuilder()
    private var outputTurnFinished = false
    @Volatile
    private var userSpeaking = false
    @Volatile
    private var lastFastRoutedKey: String = ""
    @Volatile
    private var pendingSteeringNote: String? = null
    private val httpRunEpoch = AtomicLong(0L)
    @Volatile
    private var httpRunActive = false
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
                "Add an API key in Settings first."
            } else {
                "Screen sharing or NexusNav Controls unavailable."
            }
            stopSelf()
            return START_NOT_STICKY
        }

        activeInstance = this
        activeConfig = config
        activeApiKey = apiKey
        liveReconnectAttempts = 0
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

            val cursorConfig = keyStore.getCursorConfig()
            activeCursorConfig = cursorConfig
            val overlays = OverlayManager(ax, cursorConfig)
            overlayManager = overlays
            val executor = GestureExecutor(ax, ax.windowTracker, safetyGuard, overlays, uiTreeExtractor)
            gestureExecutor = executor
            toolExecutor.execute { executor.warmAppCache() }

            val stayInCurrentApp = intent?.getBooleanExtra(EXTRA_STAY_IN_CURRENT_APP, false) == true
            if (!stayInCurrentApp) {
                // Immediately leave the setup UI so we capture the user's actual home/target screen.
                ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            }

            val routineStore = RoutineStore(this)
            val savedRoutinesText = routineStore.listRoutines()
                .take(12)
                .joinToString("\n") {
                    val mimicTag = if (it.steps.isNotEmpty()) " [replay via mimic_task]" else ""
                    "- ${it.title}$mimicTag: ${it.instructions}"
                }
            val activeRoutinePrompt = intent.getStringExtra(EXTRA_ROUTINE_PROMPT).orEmpty()

            screenCapturer = ScreenCapturer(
                context = this,
                resultCode = resultCode,
                projectionData = projectionData,
                initialWidth = bounds.width(),
                initialHeight = bounds.height(),
                densityDpi = resources.configuration.densityDpi,
                isUserSpeaking = { userSpeaking },
                onFrame = { jpegBase64, _, _ ->
                    handleCapturedFrame(jpegBase64)
                },
                onProjectionStopped = {
                    main.post { endSession("Screen sharing stopped") }
                },
            ).also { it.start() }

            if (config.provider == ApiKeyStore.Provider.GEMINI_LIVE) {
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
                    onSpeechShape = { level, shape ->
                        overlayManager?.onAiSpeechLevel(level, shape)
                    },
                )

                val setupOptions = GeminiLiveProtocol.SetupOptions(
                    modelId = config.modelId,
                    customSystemPrompt = config.systemPrompt,
                    languageHint = config.language,
                    voiceName = cursorConfig.resolvedVoiceName(),
                    personaHint = cursorConfig.avatar.personaHint,
                    savedRoutinesSummary = savedRoutinesText,
                    memoryNotes = routineStore.getMemoryNotes(),
                    activeRoutinePrompt = activeRoutinePrompt,
                    vadIgnoreRoomNoise = config.vadIgnoreRoomNoise,
                )
                liveSetupOptions = setupOptions
                connectGeminiLive(apiKey, setupOptions)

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
                                screenCapturer?.requestImmediateFrame(delayMs = 0L)
                                main.postDelayed(delayedThinkingRunnable, 420L)
                                main.postDelayed(resetProcessingRunnable, 2_800L)
                            }
                        }
                    },
                    onVoiceLevel = { level -> overlayManager?.onVoiceLevel(level) },
                    onSpeechStreamEnd = {
                        liveClient?.sendAudioStreamEnd()
                    },
                    onError = { err -> main.post { endSession(err) } },
                ).also { it.start() }
            } else {
                startHttpByokSession(
                    config = config,
                    savedRoutinesText = savedRoutinesText,
                    memoryNotes = routineStore.getMemoryNotes(),
                    activeRoutinePrompt = activeRoutinePrompt,
                )
            }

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

    private fun connectGeminiLive(apiKey: String, setupOptions: GeminiLiveProtocol.SetupOptions) {
        liveClient?.close()
        val client = GeminiLiveClient(
            apiKey = apiKey,
            setupOptions = setupOptions,
            listener = createLiveListener(),
        )
        liveClient = client
        client.connect()
    }

    private fun startHttpByokSession(
        config: ApiKeyStore.LiveConfig,
        savedRoutinesText: String,
        memoryNotes: String,
        activeRoutinePrompt: String,
    ) {
        val baseSystem = GeminiLiveProtocol.buildDefaultSystemInstruction(
            customPrompt = config.systemPrompt,
            languageHint = config.language,
            savedRoutinesSummary = savedRoutinesText,
            memoryNotes = memoryNotes,
            activeRoutinePrompt = activeRoutinePrompt,
        )
        val plannerSystem = HttpVisionAgentClient.buildPlannerSystemPrompt(baseSystem)

        textToSpeech = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val locale = when {
                    config.language.equals("Hindi", ignoreCase = true) -> Locale("hi", "IN")
                    config.language.equals("Hinglish", ignoreCase = true) -> Locale("en", "IN")
                    else -> Locale.getDefault()
                }
                runCatching { textToSpeech?.setLanguage(locale) }
            }
        }

        speechStreamer = SpeechCommandStreamer(
            context = this,
            languageHint = config.language,
            onPartialTranscript = { partial ->
                overlayManager?.showCaption("You: $partial")
                handleStreamingTranscript(partial, isFinal = false)
            },
            onFinalTranscript = { finalText ->
                overlayManager?.showCaption("You: $finalText")
                val routed = handleStreamingTranscript(finalText, isFinal = true)
                if (routed is LocalCommandRouter.LocalIntent.StopRun) {
                    return@SpeechCommandStreamer
                }
                if (routed != null && !hasTrailingClause(routed)) {
                    // Instant local action completed without needing a cloud turn.
                    lastFastRoutedKey = ""
                    return@SpeechCommandStreamer
                }
                lastFastRoutedKey = ""
                if (httpRunActive) {
                    pendingSteeringNote = finalText
                    overlayManager?.onPhaseStatus("Steering…", active = true)
                } else {
                    launchHttpGoal(finalText, plannerSystem)
                }
            },
            onVoiceActivity = { speaking ->
                userSpeaking = speaking
                overlayManager?.onVoiceActivity(speaking)
                if (speaking) {
                    overlayManager?.onPhaseStatus("Hearing…", active = true)
                } else if (!httpRunActive) {
                    overlayManager?.onPhaseStatus(getString(R.string.listening), active = true)
                }
            },
            onVoiceLevel = { level -> overlayManager?.onVoiceLevel(level) },
            onError = { err -> main.post { endSession(err) } },
        ).also { it.start() }

        main.post {
            if (activeInstance !== this) return@post
            sessionStatusFlow.value = Status.ACTIVE
            lastStatusMessageFlow.value = getString(R.string.listening)
            overlayManager?.onConnected()
            onAccessibilityObserved()
            screenCapturer?.requestImmediateFrame()
            if (activeRoutinePrompt.isNotBlank()) {
                launchHttpGoal(activeRoutinePrompt, plannerSystem)
            }
        }
    }

    private fun hasTrailingClause(intent: LocalCommandRouter.LocalIntent): Boolean = when (intent) {
        is LocalCommandRouter.LocalIntent.OpenAppFast -> intent.hasTrailingClause
        is LocalCommandRouter.LocalIntent.PressKeyFast -> intent.hasTrailingClause
        is LocalCommandRouter.LocalIntent.StopRun -> false
    }

    private fun launchHttpGoal(goal: String, plannerSystem: String) {
        val epoch = httpRunEpoch.incrementAndGet()
        httpRunActive = true
        httpExecutor.execute {
            runHttpVisionLoop(goal, plannerSystem, epoch)
        }
    }

    private fun runHttpVisionLoop(goal: String, plannerSystem: String, epoch: Long) {
        try {
            val res = runAutonomousVisionGoalLoop(
                goal = goal,
                plannerSystem = plannerSystem,
                maxTurns = 16,
                epoch = epoch,
                saveAsTitle = null,
                speakCompletionTts = true,
            )
            if (!res.success && activeInstance === this && httpRunEpoch.get() == epoch) {
                overlayManager?.showCaption(res.message)
            }
            overlayManager?.onPhaseStatus(getString(R.string.listening), active = true)
        } finally {
            if (httpRunEpoch.get() == epoch) {
                httpRunActive = false
            }
        }
    }

    private fun runAutonomousVisionGoalLoop(
        goal: String,
        plannerSystem: String,
        maxTurns: Int,
        epoch: Long,
        saveAsTitle: String?,
        speakCompletionTts: Boolean,
    ): GestureExecutor.ExecutionResult {
        val tracker = GoalSessionTracker(goal)
        for (turn in 0 until maxTurns) {
            if (activeInstance !== this || httpRunEpoch.get() != epoch) {
                return GestureExecutor.ExecutionResult(false, "Autonomous goal interrupted by user")
            }
            overlayManager?.onPhaseStatus(if (turn == 0) "Planning…" else "Step ${turn + 1}…", active = true)

            val screenB64 = screenCapturer?.latestFrameBase64()
            val preSnap = captureUiSnapshotOnMainSync()
            tracker.observePreTurn(preSnap)
            val uiSummary = preSnap?.toCompactSummary(maxItems = 36).orEmpty()

            val userSteering = pendingSteeringNote?.also { pendingSteeringNote = null }
            val recoveryHint = tracker.buildSteeringHint(preSnap)
            val combinedSteering = listOfNotNull(userSteering, recoveryHint).joinToString(" | ").takeIf { it.isNotEmpty() }

            val decisionRes = HttpVisionAgentClient.planNext(
                provider = activeConfig.provider,
                apiKey = activeApiKey,
                modelId = activeConfig.modelId,
                baseUrl = activeConfig.baseUrl,
                systemInstruction = plannerSystem,
                goal = goal,
                screenJpegBase64 = screenB64,
                uiElementsSummary = uiSummary,
                recentHistory = tracker.recentHistory(),
                userSteering = combinedSteering,
                turnIndex = turn,
            )

            if (activeInstance !== this || httpRunEpoch.get() != epoch) {
                return GestureExecutor.ExecutionResult(false, "Autonomous goal interrupted by user")
            }
            if (decisionRes.isFailure) {
                val err = decisionRes.exceptionOrNull()?.message ?: "Planner error"
                return GestureExecutor.ExecutionResult(false, err)
            }

            when (val decision = decisionRes.getOrThrow()) {
                is HttpVisionAgentClient.Decision.Done -> {
                    if (!saveAsTitle.isNullOrBlank() && tracker.learnedSteps().isNotEmpty()) {
                        val learned = tracker.learnedSteps()
                        RoutineStore(this).saveRoutine(
                            title = saveAsTitle,
                            instructions = TeachSessionRecorder.summarizeSteps(learned),
                            steps = learned,
                        )
                    }
                    overlayManager?.showCaption(decision.summary)
                    overlayManager?.onPhaseStatus(getString(R.string.listening), active = true)
                    if (speakCompletionTts) speakTts(decision.summary)
                    return GestureExecutor.ExecutionResult(true, decision.summary)
                }
                is HttpVisionAgentClient.Decision.Single -> {
                    if (decision.thought.isNotBlank()) overlayManager?.showCaption(decision.thought)
                    val parsedAction = GeminiLiveProtocol.parseAndValidateToolCall(decision.call).getOrNull()
                    if (parsedAction is GeminiLiveProtocol.ValidatedAction.ExecuteAutonomousGoal) {
                        tracker.recordOutcome(decision.call, null, false, "Nested autonomous goal ignored", preSnap)
                        continue
                    }
                    val outcome = executeSingleCallLocally(decision.call)
                    val postSnap = captureUiSnapshotOnMainSync()
                    tracker.recordOutcome(decision.call, parsedAction, outcome.success, outcome.message, postSnap)
                }
                is HttpVisionAgentClient.Decision.Batch -> {
                    if (decision.thought.isNotBlank()) overlayManager?.showCaption(decision.thought)
                    for (c in decision.calls) {
                        if (activeInstance !== this || httpRunEpoch.get() != epoch) {
                            return GestureExecutor.ExecutionResult(false, "Autonomous goal interrupted by user")
                        }
                        val parsedAction = GeminiLiveProtocol.parseAndValidateToolCall(c).getOrNull()
                        if (parsedAction is GeminiLiveProtocol.ValidatedAction.ExecuteAutonomousGoal) continue
                        val outcome = executeSingleCallLocally(c)
                        val postSnap = captureUiSnapshotOnMainSync()
                        tracker.recordOutcome(c, parsedAction, outcome.success, outcome.message, postSnap)
                        if (!outcome.success) break
                    }
                }
            }
        }
        return GestureExecutor.ExecutionResult(
            false,
            "Reached $maxTurns autonomous steps. Last history: ${tracker.recentHistory().takeLast(3).joinToString("; ")}",
        )
    }

    private fun captureUiSnapshotOnMainSync(): UiTreeExtractor.Snapshot? {
        val executor = gestureExecutor ?: return null
        val snapLatch = java.util.concurrent.CountDownLatch(1)
        var snapshot: UiTreeExtractor.Snapshot? = null
        main.post {
            onAccessibilityObserved()
            snapshot = executor.captureUiSnapshot()
            snapLatch.countDown()
        }
        snapLatch.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        return snapshot
    }

    private fun speakTts(text: String) {
        if (text.isBlank()) return
        val tts = textToSpeech ?: return
        speechStreamer?.setPaused(true)
        main.post {
            val pitch = when (activeCursorConfig.avatar) {
                ApiKeyStore.CursorAvatar.IRON_MAN -> 0.88f
                ApiKeyStore.CursorAvatar.ALADDIN_GENIE -> 1.04f
                ApiKeyStore.CursorAvatar.ROCKET_POINTER -> 1.0f
            }
            runCatching { tts.setPitch(pitch) }
            overlayManager?.onAiSpeaking(true)
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nn_tts_${SystemClock.elapsedRealtime()}")
        }
        main.postDelayed({
            overlayManager?.onAiSpeaking(false)
            if (activeInstance === this) {
                speechStreamer?.setPaused(false)
            }
        }, (text.length * 55L).coerceIn(900L, 4500L))
    }

    private fun createLiveListener() = object : GeminiLiveClient.Listener {
        override fun onSetupComplete() {
            main.post {
                if (activeInstance !== this@LiveSessionService) return@post
                liveReconnectAttempts = 0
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
                    pendingSteeringNote = preview
                    handleStreamingTranscript(preview, isFinal = false)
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
            gestureExecutor?.cancelOngoingExecution()
            lastFastRoutedKey = ""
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
            lastFastRoutedKey = ""
            synchronized(outputCaptionBuffer) { outputTurnFinished = true }
            synchronized(inputCaptionBuffer) { inputCaptionBuffer.setLength(0) }
            overlayManager?.onPhaseStatus(getString(R.string.listening), active = true)
        }

        override fun onToolCalls(calls: List<GeminiLiveProtocol.ToolCallRequest>) {
            main.removeCallbacks(delayedThinkingRunnable)
            main.removeCallbacks(resetProcessingRunnable)
            toolExecutor.execute {
                processToolCallsSequentially(calls)
            }
        }

        override fun onError(message: String) {
            main.post {
                val authOrBadReq = message.contains("HTTP 400") ||
                    message.contains("HTTP 401") ||
                    message.contains("HTTP 403")
                if (!authOrBadReq && attemptGeminiReconnect()) return@post
                endSession("Gemini Live error: $message")
            }
        }

        override fun onClosed(reason: String) {
            main.post {
                if (attemptGeminiReconnect()) return@post
                endSession()
            }
        }
    }

    private fun attemptGeminiReconnect(): Boolean {
        if (activeInstance !== this) return false
        val setup = liveSetupOptions ?: return false
        if (liveReconnectAttempts >= 2) return false
        liveReconnectAttempts++
        overlayManager?.onPhaseStatus("Reconnecting…", active = false)
        main.postDelayed({
            if (activeInstance === this) {
                connectGeminiLive(activeApiKey, setup)
            }
        }, 650L)
        return true
    }

    private fun handleStreamingTranscript(
        transcript: String,
        isFinal: Boolean,
    ): LocalCommandRouter.LocalIntent? {
        val executor = gestureExecutor ?: return null
        val intent = LocalCommandRouter.detectFastIntent(transcript, executor.installedAppLabels())
            ?: return null

        when (intent) {
            is LocalCommandRouter.LocalIntent.StopRun -> {
                if (lastFastRoutedKey != "stop:${intent.phrase}") {
                    lastFastRoutedKey = "stop:${intent.phrase}"
                    httpRunEpoch.incrementAndGet()
                    pendingSteeringNote = null
                    safetyGuard.onUserTouch()
                    executor.cancelOngoingExecution()
                    overlayManager?.onPhaseStatus("Stopped", active = false)
                }
                return intent
            }
            is LocalCommandRouter.LocalIntent.OpenAppFast -> {
                val key = "open:${intent.appName.lowercase()}"
                if (lastFastRoutedKey == key) return intent
                lastFastRoutedKey = key
                overlayManager?.onPhaseStatus("Fast: ${intent.appName}", active = true)
                toolExecutor.execute {
                    val res = executeSingleCallLocally(
                        GeminiLiveProtocol.ToolCallRequest(
                            id = "local_open_${SystemClock.elapsedRealtime()}",
                            name = "open_app",
                            args = org.json.JSONObject().put("name", intent.appName),
                        ),
                    )
                    if (res.success && intent.hasTrailingClause) {
                        liveClient?.sendSteeringContext(
                            "[local_fast_action executed=\"open_app(${intent.appName})\" status=\"opened\"]",
                        )
                    }
                }
                return intent
            }
            is LocalCommandRouter.LocalIntent.PressKeyFast -> {
                if (!isFinal && intent.key != "home" && intent.key != "back") return null
                val key = "key:${intent.key}"
                if (lastFastRoutedKey == key) return intent
                lastFastRoutedKey = key
                overlayManager?.onPhaseStatus("Fast: ${intent.key}", active = true)
                toolExecutor.execute {
                    executeSingleCallLocally(
                        GeminiLiveProtocol.ToolCallRequest(
                            id = "local_key_${SystemClock.elapsedRealtime()}",
                            name = "press_key",
                            args = org.json.JSONObject().put("key", intent.key),
                        ),
                    )
                }
                return intent
            }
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

    private fun executeSingleCallLocally(call: GeminiLiveProtocol.ToolCallRequest): GestureExecutor.ExecutionResult {
        val validated = GeminiLiveProtocol.parseAndValidateToolCall(call)
        if (validated.isFailure) {
            return GestureExecutor.ExecutionResult(
                false,
                validated.exceptionOrNull()?.message ?: "Invalid tool arguments",
            )
        }
        val action = validated.getOrThrow()
        if (action is GeminiLiveProtocol.ValidatedAction.EndSession) {
            main.post { endSession(action.reason) }
            return GestureExecutor.ExecutionResult(true, action.reason)
        }
        return executeValidatedAction(action)
    }

    private fun executeValidatedAction(action: GeminiLiveProtocol.ValidatedAction): GestureExecutor.ExecutionResult {
        updateActivityPill(action)
        val preActionPackage = safetyGuard.focusedPackage
        val result = when (action) {
            is GeminiLiveProtocol.ValidatedAction.CopyVisibleDrawing -> handleCopyVisibleDrawing(action)
            is GeminiLiveProtocol.ValidatedAction.TicTacToeMove -> handleTicTacToeMove(action)
            is GeminiLiveProtocol.ValidatedAction.StartTeaching -> handleStartTeaching(action)
            is GeminiLiveProtocol.ValidatedAction.FinishTeaching -> handleFinishTeaching(action)
            is GeminiLiveProtocol.ValidatedAction.MimicTask -> handleMimicTask(action)
            is GeminiLiveProtocol.ValidatedAction.ExecuteAutonomousGoal -> handleExecuteAutonomousGoal(action)
            else -> dispatchToGestureExecutorSync(action)
        }
        if (result.success) {
            syncPostActionScreen(action, preActionPackage)
        }
        return result
    }

    private fun dispatchToGestureExecutorSync(action: GeminiLiveProtocol.ValidatedAction): GestureExecutor.ExecutionResult {
        val timeoutSec = when (action) {
            is GeminiLiveProtocol.ValidatedAction.DrawStrokes,
            is GeminiLiveProtocol.ValidatedAction.DrawShape,
            is GeminiLiveProtocol.ValidatedAction.WaitForUi,
            is GeminiLiveProtocol.ValidatedAction.BatchActions -> 30L
            else -> 6L
        }
        val latch = java.util.concurrent.CountDownLatch(1)
        var result = GestureExecutor.ExecutionResult(false, "Gesture executor unavailable")
        val executor = gestureExecutor
        if (executor != null) {
            executor.execute(action) { res ->
                result = res
                latch.countDown()
            }
            latch.await(timeoutSec, java.util.concurrent.TimeUnit.SECONDS)
        } else {
            latch.countDown()
        }
        return result
    }

    private fun awaitHighResScreenBitmap(): android.graphics.Bitmap? {
        val capturer = screenCapturer ?: return null
        capturer.latestHighResBitmapCopy()?.let { return it }
        val seq = capturer.currentFrameSequence()
        capturer.requestImmediateFrame(delayMs = 0L)
        capturer.awaitNextFrame(seq, 450L)
        return capturer.latestHighResBitmapCopy()
    }

    private fun handleCopyVisibleDrawing(
        action: GeminiLiveProtocol.ValidatedAction.CopyVisibleDrawing,
    ): GestureExecutor.ExecutionResult {
        val executor = gestureExecutor
            ?: return GestureExecutor.ExecutionResult(false, "Gesture executor unavailable")
        val bmp = awaitHighResScreenBitmap()
            ?: return GestureExecutor.ExecutionResult(false, "No screen bitmap captured yet")
        val srcRect = if (action.srcLeft != null || action.srcTop != null || action.srcRight != null || action.srcBottom != null) {
            DrawingPatternVectorizer.NormRect(
                left = action.srcLeft ?: 30,
                top = action.srcTop ?: 80,
                right = action.srcRight ?: 970,
                bottom = action.srcBottom ?: 920,
            )
        } else {
            null
        }
        val dstRect = DrawingPatternVectorizer.NormRect(
            left = action.dstLeft,
            top = action.dstTop,
            right = action.dstRight,
            bottom = action.dstBottom,
        )
        val extracted = try {
            DrawingPatternVectorizer.extractFromBitmap(
                bitmap = bmp,
                srcBoundsNorm = srcRect,
                dstBoundsNorm = dstRect,
                screenWidth = safetyGuard.screenWidth,
                screenHeight = safetyGuard.screenHeight,
            )
        } finally {
            bmp.recycle()
        }

        if (extracted.strokes.isEmpty()) {
            return GestureExecutor.ExecutionResult(
                false,
                "Could not extract clear drawing strokes from the visible region",
            )
        }

        val rawStrokePoints = extracted.strokes.map { it.points }
        if (!action.saveAsTitle.isNullOrBlank()) {
            val step = RoutineStore.RecordedStep.DrawStrokes(rawStrokePoints, smooth = true)
            RoutineStore(this).saveRoutine(
                title = action.saveAsTitle,
                instructions = "Mimic drawing '${action.saveAsTitle}' (${rawStrokePoints.size} strokes)",
                steps = listOf(step),
            )
        }
        if (teachRecorder.isRecording) {
            teachRecorder.recordStrokes(rawStrokePoints, smooth = true)
        }

        if (!action.drawNow) {
            return GestureExecutor.ExecutionResult(
                true,
                "Learned drawing '${action.saveAsTitle ?: "pattern"}' (${extracted.strokes.size} strokes)",
            )
        }

        val latch = java.util.concurrent.CountDownLatch(1)
        var drawResult = GestureExecutor.ExecutionResult(false, "Drawing timed out")
        executor.executeStrokeSpecsAsync(
            specs = extracted.strokes,
            pauseBetweenMs = 45L,
            expectedGen = action.generation,
        ) { res ->
            drawResult = res
            latch.countDown()
        }
        latch.await(45L, java.util.concurrent.TimeUnit.SECONDS)
        return if (drawResult.success) {
            GestureExecutor.ExecutionResult(
                true,
                "Copied visible drawing (${extracted.strokes.size} strokes, ${extracted.sourcePointCount} keypoints)",
            )
        } else {
            drawResult
        }
    }

    private fun handleTicTacToeMove(
        action: GeminiLiveProtocol.ValidatedAction.TicTacToeMove,
    ): GestureExecutor.ExecutionResult {
        val executor = gestureExecutor
            ?: return GestureExecutor.ExecutionResult(false, "Gesture executor unavailable")
        val hintRoi = if (action.gridLeft != null && action.gridTop != null &&
            action.gridRight != null && action.gridBottom != null
        ) {
            DrawingPatternVectorizer.NormRect(action.gridLeft, action.gridTop, action.gridRight, action.gridBottom)
        } else {
            TicTacToeEngine.DEFAULT_BOARD_ROI
        }

        val bmp = awaitHighResScreenBitmap()
        val detected = try {
            bmp?.let { TicTacToeEngine.detectBoardFromBitmap(it, hintRoi) }
        } finally {
            bmp?.recycle()
        }

        val explicitBoard = action.board?.let { TicTacToeEngine.parseBoardString(it) }
        val board = explicitBoard ?: detected?.board
            ?: return GestureExecutor.ExecutionResult(
                false,
                "Could not read 3x3 Tic-Tac-Toe board from screen",
            )
        val cells = detected?.cellRectsNorm ?: TicTacToeEngine.defaultCellsForRect(hintRoi)
        val move = TicTacToeEngine.chooseBestMove(board, action.aiMark)

        if (move.cellIndex < 0) {
            val status = when (move.winner) {
                'D' -> "Game is a draw"
                else -> "${move.winner} already won"
            }
            return GestureExecutor.ExecutionResult(true, "$status (board: ${detected?.formatBoard() ?: board.concatToString()})")
        }

        val targetCell = cells[move.cellIndex]
        val latch = java.util.concurrent.CountDownLatch(1)
        var moveResult = GestureExecutor.ExecutionResult(false, "Move execution timed out")

        if (action.actionMode == "tap") {
            executor.execute(
                GeminiLiveProtocol.ValidatedAction.Tap(
                    x = targetCell.centerX,
                    y = targetCell.centerY,
                    generation = action.generation,
                    fast = true,
                ),
            ) { res ->
                moveResult = res
                latch.countDown()
            }
            latch.await(6L, java.util.concurrent.TimeUnit.SECONDS)
        } else {
            val specs = TicTacToeEngine.buildMarkStrokes(
                mark = action.aiMark,
                cell = targetCell,
                screenWidth = safetyGuard.screenWidth,
                screenHeight = safetyGuard.screenHeight,
            )
            executor.executeStrokeSpecsAsync(
                specs = specs,
                pauseBetweenMs = 55L,
                expectedGen = action.generation,
            ) { res ->
                moveResult = res
                latch.countDown()
            }
            latch.await(12L, java.util.concurrent.TimeUnit.SECONDS)
        }

        return if (moveResult.success) {
            val row = move.cellIndex / 3 + 1
            val col = move.cellIndex % 3 + 1
            val reasonNote = when (move.reason) {
                TicTacToeEngine.MoveReason.WINNING_MOVE -> "winning move"
                TicTacToeEngine.MoveReason.BLOCKING_MOVE -> "blocked opponent win"
                TicTacToeEngine.MoveReason.STRATEGIC_MOVE -> "optimal Minimax move"
                TicTacToeEngine.MoveReason.ALREADY_OVER -> "game over"
            }
            val postWinner = move.winner?.let { if (it == 'D') " — Draw!" else " — $it wins!" }.orEmpty()
            GestureExecutor.ExecutionResult(
                true,
                "Played ${action.aiMark} at row $row col $col ($reasonNote$postWinner)",
            )
        } else {
            moveResult
        }
    }

    private fun handleStartTeaching(action: GeminiLiveProtocol.ValidatedAction.StartTeaching): GestureExecutor.ExecutionResult {
        teachRecorder.start(action.title)
        if (action.mode == "draw") {
            overlayManager?.startTeachStrokePad(
                title = teachRecorder.currentTitle,
                onDone = { strokes ->
                    if (strokes.isNotEmpty()) {
                        teachRecorder.recordStrokes(strokes, smooth = true)
                    }
                    val (title, steps) = teachRecorder.finish()
                    if (steps.isNotEmpty()) {
                        RoutineStore(this).saveRoutine(
                            title = title,
                            instructions = TeachSessionRecorder.summarizeSteps(steps),
                            steps = steps,
                        )
                        overlayManager?.showCaption("Saved '$title'")
                        liveClient?.sendSteeringContext("[teach_saved title=\"$title\" steps=${steps.size}]")
                    } else {
                        overlayManager?.showCaption("Nothing drawn")
                    }
                },
                onCancel = {
                    teachRecorder.cancel()
                    overlayManager?.showCaption("Teaching cancelled")
                },
            )
            return GestureExecutor.ExecutionResult(
                true,
                "Teach Pad open for '${teachRecorder.currentTitle}'. Draw your strokes and tap Save & Mimic.",
            )
        }
        return GestureExecutor.ExecutionResult(
            true,
            "Watching your actions for '${teachRecorder.currentTitle}'. Perform the task and tell me when done.",
        )
    }

    private fun handleFinishTeaching(action: GeminiLiveProtocol.ValidatedAction.FinishTeaching): GestureExecutor.ExecutionResult {
        val padStrokes = overlayManager?.stopTeachStrokePad().orEmpty()
        if (padStrokes.isNotEmpty()) {
            teachRecorder.recordStrokes(padStrokes, smooth = true)
        }
        val (title, steps) = teachRecorder.finish(action.title)
        if (steps.isEmpty()) {
            return GestureExecutor.ExecutionResult(false, "No actions or strokes were recorded to save")
        }
        val summary = TeachSessionRecorder.summarizeSteps(steps)
        RoutineStore(this).saveRoutine(
            title = title,
            instructions = summary,
            steps = steps,
        )
        return GestureExecutor.ExecutionResult(
            true,
            "Learned '$title' (${steps.size} step(s)): $summary",
        )
    }

    private fun handleMimicTask(action: GeminiLiveProtocol.ValidatedAction.MimicTask): GestureExecutor.ExecutionResult {
        val executor = gestureExecutor
            ?: return GestureExecutor.ExecutionResult(false, "Gesture executor unavailable")
        val store = RoutineStore(this)
        val routine = action.title?.let { store.findRoutineByName(it) }
            ?: store.listRoutines().firstOrNull { it.steps.isNotEmpty() }
            ?: return GestureExecutor.ExecutionResult(
                false,
                "No learned task or drawing found matching '${action.title.orEmpty()}'",
            )

        if (routine.steps.isEmpty()) {
            return GestureExecutor.ExecutionResult(
                true,
                "Routine '${routine.title}' has text instructions: ${routine.instructions}",
            )
        }

        val targetBox = if (action.dstLeft != null && action.dstTop != null &&
            action.dstRight != null && action.dstBottom != null
        ) {
            DrawingPatternVectorizer.NormRect(action.dstLeft, action.dstTop, action.dstRight, action.dstBottom)
        } else {
            null
        }

        val stepsToRun = if (targetBox != null) {
            routine.steps.map { step ->
                if (step is RoutineStore.RecordedStep.DrawStrokes) {
                    step.copy(strokes = rescaleStrokesToBox(step.strokes, targetBox))
                } else {
                    step
                }
            }
        } else {
            routine.steps
        }

        val latch = java.util.concurrent.CountDownLatch(1)
        var mimicResult = GestureExecutor.ExecutionResult(false, "Mimic replay timed out")
        executor.executeRecordedStepsAsync(stepsToRun) { res ->
            mimicResult = res
            latch.countDown()
        }
        latch.await(45L, java.util.concurrent.TimeUnit.SECONDS)
        return if (mimicResult.success) {
            GestureExecutor.ExecutionResult(true, "Mimicked '${routine.title}' (${stepsToRun.size} step(s))")
        } else {
            mimicResult
        }
    }

    private fun handleExecuteAutonomousGoal(
        action: GeminiLiveProtocol.ValidatedAction.ExecuteAutonomousGoal,
    ): GestureExecutor.ExecutionResult {
        val epoch = httpRunEpoch.incrementAndGet()
        val baseSystem = GeminiLiveProtocol.buildDefaultSystemInstruction(
            customPrompt = activeConfig.systemPrompt,
            languageHint = activeConfig.language,
            memoryNotes = RoutineStore(this).getMemoryNotes(),
        )
        val plannerSystem = HttpVisionAgentClient.buildPlannerSystemPrompt(baseSystem)
        return runAutonomousVisionGoalLoop(
            goal = action.goal,
            plannerSystem = plannerSystem,
            maxTurns = action.maxSteps,
            epoch = epoch,
            saveAsTitle = action.saveAsTitle,
            speakCompletionTts = false,
        )
    }

    private fun rescaleStrokesToBox(
        strokes: List<List<Pair<Int, Int>>>,
        box: DrawingPatternVectorizer.NormRect,
    ): List<List<Pair<Int, Int>>> {
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxY = Int.MIN_VALUE
        for (stroke in strokes) {
            for ((x, y) in stroke) {
                if (x < minX) minX = x
                if (y < minY) minY = y
                if (x > maxX) maxX = x
                if (y > maxY) maxY = y
            }
        }
        val spanX = (maxX - minX).coerceAtLeast(1)
        val spanY = (maxY - minY).coerceAtLeast(1)
        val scale = minOf(box.width().toFloat() / spanX, box.height().toFloat() / spanY)
        val outW = spanX * scale
        val outH = spanY * scale
        val ox = box.left + (box.width() - outW) / 2f
        val oy = box.top + (box.height() - outH) / 2f
        val maxN = GeminiLiveProtocol.NORMALIZED_MAX
        return strokes.map { stroke ->
            stroke.map { (x, y) ->
                val nx = (ox + (x - minX) * scale).toInt().coerceIn(0, maxN)
                val ny = (oy + (y - minY) * scale).toInt().coerceIn(0, maxN)
                nx to ny
            }
        }
    }

    private fun updateActivityPill(action: GeminiLiveProtocol.ValidatedAction) {
        val label = when (action) {
            is GeminiLiveProtocol.ValidatedAction.OpenApp -> "Opening ${action.appName}…"
            is GeminiLiveProtocol.ValidatedAction.DrawShape -> "Drawing ${action.shape}…"
            is GeminiLiveProtocol.ValidatedAction.DrawStrokes -> "Drawing…"
            is GeminiLiveProtocol.ValidatedAction.CopyVisibleDrawing -> "Tracing pattern…"
            is GeminiLiveProtocol.ValidatedAction.TicTacToeMove -> "Thinking move…"
            is GeminiLiveProtocol.ValidatedAction.StartTeaching -> "Teaching mode…"
            is GeminiLiveProtocol.ValidatedAction.FinishTeaching -> "Saving learned task…"
            is GeminiLiveProtocol.ValidatedAction.MimicTask -> "Mimicking…"
            is GeminiLiveProtocol.ValidatedAction.ExecuteAutonomousGoal -> "Auto-executing…"
            is GeminiLiveProtocol.ValidatedAction.WaitForUi,
            is GeminiLiveProtocol.ValidatedAction.WaitMs -> "Watching…"
            is GeminiLiveProtocol.ValidatedAction.BatchActions -> "Acting (${action.steps.size})…"
            is GeminiLiveProtocol.ValidatedAction.GetScreenElements,
            is GeminiLiveProtocol.ValidatedAction.ReadScreenText,
            is GeminiLiveProtocol.ValidatedAction.ReadClipboard -> "Reading…"
            else -> "Acting…"
        }
        overlayManager?.onPhaseStatus(label, active = true)
    }

    private fun processToolCallsSequentially(calls: List<GeminiLiveProtocol.ToolCallRequest>) {
        for (call in calls) {
            if (activeInstance !== this) return
            if (!safetyGuard.markCallIdIfNew(call.id)) continue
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

            val executor = gestureExecutor
            val result = executeValidatedAction(action)

            val isFastGameAction =
                (action is GeminiLiveProtocol.ValidatedAction.Tap && action.fast) ||
                    (action is GeminiLiveProtocol.ValidatedAction.TapElement && action.fast) ||
                    (action is GeminiLiveProtocol.ValidatedAction.Swipe && action.fast) ||
                    action is GeminiLiveProtocol.ValidatedAction.BatchActions ||
                    action is GeminiLiveProtocol.ValidatedAction.DrawStrokes ||
                    action is GeminiLiveProtocol.ValidatedAction.DrawShape ||
                    action is GeminiLiveProtocol.ValidatedAction.CopyVisibleDrawing ||
                    action is GeminiLiveProtocol.ValidatedAction.TicTacToeMove ||
                    action is GeminiLiveProtocol.ValidatedAction.MimicTask

            val shouldIncludeElements = executor != null &&
                !isFastGameAction &&
                action !is GeminiLiveProtocol.ValidatedAction.GetScreenElements &&
                action !is GeminiLiveProtocol.ValidatedAction.ReadScreenText &&
                action !is GeminiLiveProtocol.ValidatedAction.ReadClipboard &&
                action !is GeminiLiveProtocol.ValidatedAction.SetClipboard &&
                action !is GeminiLiveProtocol.ValidatedAction.GoogleSearch &&
                action !is GeminiLiveProtocol.ValidatedAction.Scroll &&
                action !is GeminiLiveProtocol.ValidatedAction.StartAutoScroll &&
                action !is GeminiLiveProtocol.ValidatedAction.StopAutoScroll &&
                action !is GeminiLiveProtocol.ValidatedAction.DrawAnnotation &&
                action !is GeminiLiveProtocol.ValidatedAction.ClearAnnotations

            val uiSummary = if (shouldIncludeElements && result.success) {
                if (action is GeminiLiveProtocol.ValidatedAction.OpenApp ||
                    action is GeminiLiveProtocol.ValidatedAction.DrawShape ||
                    action is GeminiLiveProtocol.ValidatedAction.DrawStrokes ||
                    action is GeminiLiveProtocol.ValidatedAction.ExecuteAutonomousGoal ||
                    action is GeminiLiveProtocol.ValidatedAction.BatchActions ||
                    action is GeminiLiveProtocol.ValidatedAction.GoogleSearch
                ) {
                    overlayManager?.onActionSuccess()
                }
                val snapLatch = java.util.concurrent.CountDownLatch(1)
                var summary: String? = null
                main.post {
                    onAccessibilityObserved()
                    summary = executor?.captureUiSummary(maxItems = 22)
                    snapLatch.countDown()
                }
                snapLatch.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                summary
            } else {
                null
            }

            val steering = pendingSteeringNote?.also { pendingSteeringNote = null }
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
                userSteering = steering,
            )
        }
    }

    private fun syncPostActionScreen(
        action: GeminiLiveProtocol.ValidatedAction,
        preActionPackage: String?,
    ) {
        val capturer = screenCapturer
        when (action) {
            is GeminiLiveProtocol.ValidatedAction.OpenApp,
            is GeminiLiveProtocol.ValidatedAction.GoogleSearch -> {
                val deadline = SystemClock.elapsedRealtime() + 750L
                while (SystemClock.elapsedRealtime() < deadline && activeInstance === this) {
                    val curPkg = safetyGuard.focusedPackage
                    if (curPkg != null && curPkg != preActionPackage && curPkg != packageName) {
                        runCatching { Thread.sleep(160L) }
                        break
                    }
                    runCatching { Thread.sleep(60L) }
                }
                if (capturer != null) {
                    val seq = capturer.currentFrameSequence()
                    capturer.requestImmediateFrame(delayMs = 0L)
                    capturer.awaitNextFrame(seq, 320L)
                }
            }

            is GeminiLiveProtocol.ValidatedAction.WaitMs,
            is GeminiLiveProtocol.ValidatedAction.WaitForUi -> {
                if (capturer != null) {
                    val seq = capturer.currentFrameSequence()
                    capturer.requestImmediateFrame(delayMs = 0L)
                    capturer.awaitNextFrame(seq, 280L)
                }
            }

            is GeminiLiveProtocol.ValidatedAction.DrawStrokes,
            is GeminiLiveProtocol.ValidatedAction.DrawShape,
            is GeminiLiveProtocol.ValidatedAction.CopyVisibleDrawing,
            is GeminiLiveProtocol.ValidatedAction.TicTacToeMove,
            is GeminiLiveProtocol.ValidatedAction.MimicTask -> {
                runCatching { Thread.sleep(80L) }
                if (capturer != null) {
                    val seq = capturer.currentFrameSequence()
                    capturer.requestImmediateFrame(delayMs = 0L)
                    capturer.awaitNextFrame(seq, 240L)
                }
            }

            is GeminiLiveProtocol.ValidatedAction.BatchActions -> {
                runCatching { Thread.sleep(45L) }
                if (capturer != null) {
                    val seq = capturer.currentFrameSequence()
                    capturer.requestImmediateFrame(delayMs = 0L)
                    capturer.awaitNextFrame(seq, 160L)
                }
            }

            is GeminiLiveProtocol.ValidatedAction.Tap,
            is GeminiLiveProtocol.ValidatedAction.TapElement,
            is GeminiLiveProtocol.ValidatedAction.Swipe -> {
                val isFast = (action as? GeminiLiveProtocol.ValidatedAction.Tap)?.fast == true ||
                    (action as? GeminiLiveProtocol.ValidatedAction.TapElement)?.fast == true ||
                    (action as? GeminiLiveProtocol.ValidatedAction.Swipe)?.fast == true
                runCatching { Thread.sleep(if (isFast) 35L else 120L) }
                if (capturer != null) {
                    val seq = capturer.currentFrameSequence()
                    capturer.requestImmediateFrame(delayMs = 0L)
                    capturer.awaitNextFrame(seq, if (isFast) 130L else 220L)
                }
            }

            is GeminiLiveProtocol.ValidatedAction.FindAndTap,
            is GeminiLiveProtocol.ValidatedAction.LongPress,
            is GeminiLiveProtocol.ValidatedAction.Scroll,
            is GeminiLiveProtocol.ValidatedAction.TypeText,
            is GeminiLiveProtocol.ValidatedAction.PressKey -> {
                runCatching { Thread.sleep(130L) }
                if (capturer != null) {
                    val seq = capturer.currentFrameSequence()
                    capturer.requestImmediateFrame(delayMs = 0L)
                    capturer.awaitNextFrame(seq, 220L)
                }
            }

            else -> Unit
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onAccessibilityObserved()
    }

    override fun onUserTouchInteraction() {
        httpRunEpoch.incrementAndGet()
        safetyGuard.onUserTouch()
        gestureExecutor?.stopAutoScroll()
        overlayManager?.onUserTouchInterrupted()
        screenCapturer?.requestImmediateFrame()
    }

    override fun onUserTouchEnded() {
        // Flush finished ink/UI state right after finger lifts (critical for Tic-Tac-Toe & drawing mimicry).
        screenCapturer?.requestImmediateFrame(delayMs = 110L)
    }

    override fun onUserViewClicked(packageName: String?, label: String?, bounds: android.graphics.Rect) {
        if (!teachRecorder.isRecording) return
        val w = safetyGuard.screenWidth
        val h = safetyGuard.screenHeight
        if (w <= 0 || h <= 0 || bounds.isEmpty) return
        val nx = ((bounds.centerX().toFloat() / (w - 1).coerceAtLeast(1)) * GeminiLiveProtocol.NORMALIZED_MAX)
            .toInt().coerceIn(0, GeminiLiveProtocol.NORMALIZED_MAX)
        val ny = ((bounds.centerY().toFloat() / (h - 1).coerceAtLeast(1)) * GeminiLiveProtocol.NORMALIZED_MAX)
            .toInt().coerceIn(0, GeminiLiveProtocol.NORMALIZED_MAX)
        teachRecorder.recordUiTap(label, nx, ny)
    }

    override fun onUserTextChanged(packageName: String?, text: String?) {
        if (!teachRecorder.isRecording || text.isNullOrBlank()) return
        teachRecorder.recordTextTyped(text)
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
        if (teachRecorder.isRecording && targetChanged && target != null) {
            val appLabel = gestureExecutor?.resolveAppLabelForPackage(target.packageName)
            teachRecorder.recordAppSwitch(target.packageName, appLabel)
        }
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
        runCatching { speechStreamer?.close() }
        speechStreamer = null
        runCatching { textToSpeech?.stop() }
        runCatching { textToSpeech?.shutdown() }
        textToSpeech = null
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
        gestureExecutor?.cancelOngoingExecution()
        gestureExecutor = null
        safetyGuard.reset()
        httpRunEpoch.incrementAndGet()
        httpRunActive = false
        toolExecutor.shutdownNow()
        httpExecutor.shutdownNow()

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
        const val EXTRA_STAY_IN_CURRENT_APP = "stay_in_current_app"

        @Volatile
        var activeInstance: LiveSessionService? = null
            private set

        private val sessionStatusFlow = MutableStateFlow(Status.IDLE)
        val sessionStatus = sessionStatusFlow.asStateFlow()

        private val lastStatusMessageFlow = MutableStateFlow("")
        val lastStatusMessage = lastStatusMessageFlow.asStateFlow()
    }
}
