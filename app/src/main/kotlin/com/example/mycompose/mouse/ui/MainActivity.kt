package com.example.mycompose.mouse.ui

import android.Manifest
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.mycompose.mouse.R
import com.example.mycompose.mouse.accessibility.ControlAccessibilityService
import com.example.mycompose.mouse.auth.ApiKeyStore
import com.example.mycompose.mouse.auth.RoutineStore
import com.example.mycompose.mouse.capture.LiveSessionService

/**
 * Main entry activity mirroring Joyride v0.1.22's dark minimal flow:
 * Welcome -> API Key & Model Setup -> Controls & Permissions Checklist -> Home (Start / Stop).
 */
class MainActivity : ComponentActivity() {

    private enum class Page {
        WELCOME,
        API_KEY,
        ACCESS,
        HOME,
        SETTINGS,
        ROUTINES,
    }

    private val keyStore by lazy { ApiKeyStore(applicationContext) }
    private val routineStore by lazy { RoutineStore(applicationContext) }
    private val controlsComponent by lazy { ComponentName(this, ControlAccessibilityService::class.java) }

    private var currentPage by mutableStateOf(Page.WELCOME)
    private var resumeTrigger by mutableIntStateOf(0)
    private var pendingStart by mutableStateOf(false)
    private var pendingRoutinePrompt by mutableStateOf("")
    private var widgetStartRequested = false
    private var stayInCurrentAppRequested = false
    private var localHintMessage by mutableStateOf("")

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        resumeTrigger++
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true || hasMicPermission()
        if (pendingStart) {
            if (micGranted) {
                launchScreenSharePrompt()
            } else {
                pendingStart = false
                localHintMessage = "Allow microphone access to start a live voice session."
            }
        }
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val shouldStart = pendingStart
        val stayInApp = stayInCurrentAppRequested
        pendingStart = false
        stayInCurrentAppRequested = false
        if (shouldStart && result.resultCode == RESULT_OK && result.data != null) {
            if (ControlAccessibilityService.instance == null) {
                localHintMessage = getString(R.string.controls_timeout)
                return@registerForActivityResult
            }
            val intent = Intent(this, LiveSessionService::class.java)
                .putExtra(LiveSessionService.EXTRA_PROJECTION_CODE, result.resultCode)
                .putExtra(LiveSessionService.EXTRA_PROJECTION_DATA, result.data)
                .putExtra(LiveSessionService.EXTRA_ROUTINE_PROMPT, pendingRoutinePrompt)
                .putExtra(LiveSessionService.EXTRA_STAY_IN_CURRENT_APP, stayInApp)
            pendingRoutinePrompt = ""
            startForegroundService(intent)
            if (stayInApp) {
                moveTaskToBack(true)
            }
        } else if (shouldStart) {
            pendingRoutinePrompt = ""
            localHintMessage = "Screen sharing cancelled."
            if (stayInApp) {
                moveTaskToBack(true)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        widgetStartRequested = isWidgetStart(intent)
        stayInCurrentAppRequested = widgetStartRequested &&
            intent?.getBooleanExtra(EXTRA_STAY_IN_APP, false) == true

        currentPage = savedInstanceState?.getString("current_page")?.let {
            runCatching { Page.valueOf(it) }.getOrNull()
        } ?: when {
            LiveSessionService.activeInstance != null -> Page.HOME
            !keyStore.isWelcomed() -> Page.WELCOME
            !keyStore.hasApiKey() -> Page.API_KEY
            !keyStore.isSetupFinished() -> Page.ACCESS
            else -> Page.HOME
        }

        setContent {
            val sessionStatus by LiveSessionService.sessionStatus.collectAsState()
            val serviceMsg by LiveSessionService.lastStatusMessage.collectAsState()
            val controlsConnected by ControlAccessibilityService.connected.collectAsState()

            // Observe resumeTrigger to re-evaluate permissions/settings after returning from system Settings.
            val refreshTick = resumeTrigger
            val controlsEnabled = remember(refreshTick, controlsConnected) {
                controlsConnected || isAccessibilityEnabled(contentResolver, controlsComponent)
            }
            val micGranted = remember(refreshTick) { hasMicPermission() }
            val notifGranted = remember(refreshTick) { hasNotificationPermission() }
            val hasApiKey = remember(refreshTick, currentPage) { keyStore.hasApiKey() }
            val liveConfig = remember(refreshTick, currentPage) { keyStore.getLiveConfig() }
            val cursorConfig = remember(refreshTick, currentPage) { keyStore.getCursorConfig() }
            val savedRoutines = remember(refreshTick, currentPage) { routineStore.listRoutines() }
            val memoryNotes = remember(refreshTick, currentPage) { routineStore.getMemoryNotes() }

            BackHandler(enabled = currentPage != Page.HOME && currentPage != Page.WELCOME) {
                currentPage = when (currentPage) {
                    Page.API_KEY -> Page.WELCOME
                    Page.ACCESS -> Page.API_KEY
                    Page.SETTINGS, Page.ROUTINES -> Page.HOME
                    else -> Page.HOME
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(JoyridePalette.Background)
                    .safeDrawingPadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 600.dp),
                ) {
                    when (currentPage) {
                        Page.WELCOME -> WelcomeScreen(
                            onNext = {
                                keyStore.setWelcomed(true)
                                currentPage = if (keyStore.hasApiKey()) Page.ACCESS else Page.API_KEY
                            },
                        )

                        Page.API_KEY -> SettingsScreen(
                            initialApiKeyPreview = keyStore.maskedKeyPreview(),
                            hasSavedKey = hasApiKey,
                            initialConfig = liveConfig,
                            initialCursorConfig = cursorConfig,
                            showBackButton = true,
                            primaryLabel = "Save & Continue",
                            onBack = { currentPage = Page.WELCOME },
                            onClearKey = { p ->
                                keyStore.clearApiKey(p)
                                resumeTrigger++
                            },
                            onLookupKey = { p -> keyStore.hasApiKey(p) to keyStore.maskedKeyPreview(p) },
                            onLookupRawKey = { p -> keyStore.getApiKey(p) },
                            onSave = { newKey, config, cursor ->
                                if (newKey != null) keyStore.saveApiKey(newKey, config.provider)
                                keyStore.saveLiveConfig(config)
                                keyStore.saveCursorConfig(cursor)
                                ControlAccessibilityService.instance?.refreshFloatingLauncher()
                                resumeTrigger++
                                currentPage = if (keyStore.isSetupFinished()) Page.HOME else Page.ACCESS
                            },
                        )

                        Page.ACCESS -> AccessChecklistScreen(
                            controlsEnabled = controlsEnabled,
                            controlsConnected = controlsConnected,
                            micGranted = micGranted,
                            notifGranted = notifGranted,
                            onBack = { currentPage = Page.API_KEY },
                            onEnableControls = { openAccessibilitySettings() },
                            onOpenAppInfo = { openAppInfoSettings() },
                            onRequestPermissions = { requestMicAndNotifications() },
                            onContinue = {
                                keyStore.setSetupFinished(true)
                                currentPage = Page.HOME
                            },
                        )

                        Page.HOME -> HomeScreen(
                            sessionStatus = sessionStatus,
                            pendingStart = pendingStart,
                            statusMessage = localHintMessage.ifBlank { serviceMsg },
                            controlsReady = controlsConnected,
                            hasApiKey = hasApiKey,
                            micGranted = micGranted,
                            routineCount = savedRoutines.size,
                            modelId = "${liveConfig.provider.label} · ${liveConfig.modelId}",
                            providerLabel = liveConfig.provider.label,
                            offerWidgetPin = shouldOfferWidget(sessionStatus),
                            onToggleSession = {
                                if (sessionStatus != LiveSessionService.Status.IDLE) {
                                    LiveSessionService.activeInstance?.endSession()
                                } else {
                                    startLiveSession()
                                }
                            },
                            onOpenSettings = { currentPage = Page.SETTINGS },
                            onOpenRoutines = { currentPage = Page.ROUTINES },
                            onOpenAccessChecklist = { currentPage = Page.ACCESS },
                            onPinWidget = { pinWidget() },
                            onAddTile = { requestQuickSettingsTile() },
                            onReplaySetup = { currentPage = Page.WELCOME },
                        )

                        Page.ROUTINES -> RoutinesScreen(
                            routines = savedRoutines,
                            initialMemoryNotes = memoryNotes,
                            onBack = { currentPage = Page.HOME },
                            onSaveRoutine = { title, instructions ->
                                routineStore.saveRoutine(title, instructions)
                                resumeTrigger++
                            },
                            onDeleteRoutine = { id ->
                                routineStore.deleteRoutine(id)
                                resumeTrigger++
                            },
                            onRunRoutine = { routine ->
                                currentPage = Page.HOME
                                startLiveSession("${routine.title}: ${routine.instructions}")
                            },
                            onSaveMemory = { notes ->
                                routineStore.saveMemoryNotes(notes)
                                resumeTrigger++
                            },
                        )

                        Page.SETTINGS -> SettingsScreen(
                            initialApiKeyPreview = keyStore.maskedKeyPreview(),
                            hasSavedKey = hasApiKey,
                            initialConfig = liveConfig,
                            initialCursorConfig = cursorConfig,
                            showBackButton = true,
                            primaryLabel = "Save Settings",
                            onBack = { currentPage = Page.HOME },
                            onClearKey = { p ->
                                keyStore.clearApiKey(p)
                                resumeTrigger++
                            },
                            onLookupKey = { p -> keyStore.hasApiKey(p) to keyStore.maskedKeyPreview(p) },
                            onLookupRawKey = { p -> keyStore.getApiKey(p) },
                            onSave = { newKey, config, cursor ->
                                if (newKey != null) keyStore.saveApiKey(newKey, config.provider)
                                keyStore.saveLiveConfig(config)
                                keyStore.saveCursorConfig(cursor)
                                ControlAccessibilityService.instance?.refreshFloatingLauncher()
                                resumeTrigger++
                                localHintMessage = "Saved ${config.provider.label} configuration."
                                currentPage = Page.HOME
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("current_page", currentPage.name)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (isWidgetStart(intent)) {
            widgetStartRequested = true
            stayInCurrentAppRequested = intent.getBooleanExtra(EXTRA_STAY_IN_APP, false)
            if (keyStore.hasApiKey() && keyStore.isSetupFinished()) {
                currentPage = Page.HOME
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTrigger++
        if (widgetStartRequested) {
            widgetStartRequested = false
            if (currentPage == Page.HOME && LiveSessionService.activeInstance == null && !pendingStart) {
                startLiveSession()
            }
        }
    }

    private fun startLiveSession(routinePrompt: String = "") {
        if (LiveSessionService.activeInstance != null || pendingStart) return
        localHintMessage = ""
        pendingRoutinePrompt = routinePrompt
        if (!keyStore.hasApiKey()) {
            currentPage = Page.API_KEY
            return
        }
        val controlsOk = ControlAccessibilityService.instance != null ||
            isAccessibilityEnabled(contentResolver, controlsComponent)
        if (!controlsOk) {
            currentPage = Page.ACCESS
            return
        }
        if (ControlAccessibilityService.instance == null) {
            localHintMessage = getString(R.string.controls_wait)
            return
        }
        pendingStart = true
        if (!hasMicPermission() || !hasNotificationPermission()) {
            requestMicAndNotifications()
        } else {
            launchScreenSharePrompt()
        }
    }

    private fun requestMicAndNotifications() {
        val perms = buildList {
            if (!hasMicPermission()) add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33 && !hasNotificationPermission()) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (perms.isNotEmpty()) {
            micPermissionLauncher.launch(perms.toTypedArray())
        }
    }

    private fun launchScreenSharePrompt() {
        val manager = getSystemService(MediaProjectionManager::class.java) ?: run {
            pendingStart = false
            localHintMessage = "Screen sharing is not supported on this device."
            return
        }
        val captureIntent = if (Build.VERSION.SDK_INT >= 34) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        projectionLauncher.launch(captureIntent)
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .putExtra(":settings:fragment_args_key", controlsComponent.flattenToString()),
            )
            Toast.makeText(this, "Enable NexusNav Controls in Accessibility.", Toast.LENGTH_LONG).show()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Open Accessibility in Android Settings.", Toast.LENGTH_LONG).show()
        }
    }

    private fun openAppInfoSettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null),
                ),
            )
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Open App info in Android Settings.", Toast.LENGTH_LONG).show()
        }
    }

    private fun pinWidget() {
        keyStore.markWidgetOffered()
        if (!StartWidget.requestPin(this)) {
            Toast.makeText(this, getString(R.string.manual_widget), Toast.LENGTH_LONG).show()
        }
    }

    private fun requestQuickSettingsTile() {
        val manager = getSystemService(StatusBarManager::class.java)
        if (manager == null) {
            Toast.makeText(this, R.string.manual_tile, Toast.LENGTH_LONG).show()
            return
        }
        manager.requestAddTileService(
            ComponentName(this, StartTile::class.java),
            getString(R.string.app_name),
            Icon.createWithResource(this, R.drawable.ic_notification_cursor),
            mainExecutor,
        ) { result ->
            when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED,
                -> Unit
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                    Toast.makeText(this, R.string.tile_already_added, Toast.LENGTH_SHORT).show()
                else -> Toast.makeText(this, R.string.manual_tile, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun shouldOfferWidget(status: LiveSessionService.Status): Boolean {
        if (status != LiveSessionService.Status.IDLE) return false
        if (keyStore.wasWidgetOffered() || StartWidget.hasPinnedWidget(this)) return false
        return keyStore.consumeWidgetOffer()
    }

    private fun hasMicPermission(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun isWidgetStart(source: Intent?): Boolean =
        source?.component?.className == "$packageName.WidgetStart" &&
            (source.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

    private fun isAccessibilityEnabled(resolver: ContentResolver, service: ComponentName): Boolean {
        val enabled = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        return enabled?.split(':')?.any { ComponentName.unflattenFromString(it) == service } == true
    }

    companion object {
        const val EXTRA_STAY_IN_APP = "mouse_stay_in_app"
    }
}

@Composable
private fun WelcomeScreen(onNext: () -> Unit) {
    val transition = rememberInfiniteTransition(label = "glow")
    val glowPulse by transition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "glowPulse",
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val compactHeight = maxHeight < 560.dp
        val compactWidth = maxWidth < 360.dp
        val horizontalPad = when {
            compactWidth -> 18.dp
            maxWidth >= 600.dp -> 40.dp
            else -> 30.dp
        }
        val glowSize = when {
            compactHeight -> 132.dp
            maxWidth >= 600.dp -> 220.dp
            else -> 188.dp
        }
        val cursorSize = glowSize * 0.49f

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = horizontalPad, vertical = if (compactHeight) 14.dp else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Spacer(Modifier.height(if (compactHeight) 8.dp else 24.dp))

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier.size(glowSize),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    JoyridePalette.Blue.copy(alpha = 0.36f * glowPulse),
                                    Color.Transparent,
                                ),
                                center = Offset(size.width / 2f, size.height / 2f),
                                radius = size.minDimension / 2f,
                            ),
                        )
                    }
                    Image(
                        painter = painterResource(R.drawable.cursor_pointer),
                        contentDescription = null,
                        modifier = Modifier.size(cursorSize),
                    )
                }

                Spacer(Modifier.height(if (compactHeight) 16.dp else 28.dp))
                Text(
                    text = "Hi, I'm NexusNav.",
                    color = JoyridePalette.Ink,
                    fontSize = if (compactWidth || compactHeight) 22.sp else 26.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(if (compactHeight) 12.dp else 18.dp))
                Text(
                    text = buildAnnotatedString {
                        append("Ask me to help with anything on your phone—powered by Gemini Live, while ")
                        withStyle(
                            SpanStyle(
                                color = JoyridePalette.BlueSoft.copy(alpha = 0.75f + 0.25f * glowPulse),
                                fontWeight = FontWeight.SemiBold,
                            ),
                        ) {
                            append("you always stay in control.")
                        }
                    },
                    color = JoyridePalette.Ink,
                    fontSize = if (compactWidth || compactHeight) 17.sp else 20.sp,
                    lineHeight = if (compactWidth || compactHeight) 24.sp else 28.sp,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(Modifier.height(if (compactHeight) 18.dp else 24.dp))
            PillButton(
                label = "Next",
                primary = true,
                onClick = onNext,
            )
        }
    }
}

@Composable
private fun AccessChecklistScreen(
    controlsEnabled: Boolean,
    controlsConnected: Boolean,
    micGranted: Boolean,
    notifGranted: Boolean,
    onBack: () -> Unit,
    onEnableControls: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onRequestPermissions: () -> Unit,
    onContinue: () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val horizontalPad = when {
            maxWidth < 360.dp -> 16.dp
            maxWidth >= 600.dp -> 32.dp
            else -> 24.dp
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = horizontalPad, vertical = 16.dp),
        ) {
        IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Back",
                tint = JoyridePalette.Ink,
            )
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = "I can use any app you ask me to",
            color = JoyridePalette.Ink,
            fontSize = 24.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Touch the screen anytime during a session to immediately interrupt AI actions.",
            color = JoyridePalette.Muted,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )

        Spacer(Modifier.height(22.dp))
        ChecklistCard(
            title = "NexusNav Controls (Accessibility)",
            subtitle = when {
                controlsConnected -> "Connected and ready"
                controlsEnabled -> "Enabled — binding service…"
                else -> "Required for taps, swipes, typing, and cursor overlay"
            },
            ready = controlsConnected,
            actionLabel = if (controlsEnabled) "Settings" else "Enable",
            onAction = onEnableControls,
        )

        Spacer(Modifier.height(10.dp))
        ChecklistCard(
            title = "Microphone & Notifications",
            subtitle = when {
                micGranted && notifGranted -> "Microphone and notifications granted"
                micGranted -> "Notification permission recommended for Stop control"
                else -> "Required for live voice conversation"
            },
            ready = micGranted && notifGranted,
            actionLabel = if (micGranted && notifGranted) "Granted" else "Allow",
            onAction = onRequestPermissions,
        )

        Spacer(Modifier.height(10.dp))
        ChecklistCard(
            title = "Screen Share (MediaProjection)",
            subtitle = "Prompted automatically each time you tap Start.",
            ready = true,
            actionLabel = null,
            onAction = {},
        )

        if (!controlsEnabled) {
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = onOpenAppInfo) {
                Text(
                    text = "Android blocked Accessibility? Open App info → ⋮ → Allow restricted settings",
                    color = JoyridePalette.BlueSoft,
                    fontSize = 13.sp,
                )
            }
        }

        Spacer(Modifier.weight(1f, fill = true))
        Spacer(Modifier.height(20.dp))

        PillButton(
            label = if (controlsEnabled && micGranted) "Continue" else "Enable app access",
            primary = true,
            onClick = if (controlsEnabled && micGranted) onContinue else onEnableControls,
        )
        Spacer(Modifier.height(12.dp))
        PillButton(
            label = "Skip for now",
            primary = false,
            onClick = onContinue,
        )
        Spacer(Modifier.height(12.dp))
    }
    }
}

@Composable
private fun ChecklistCard(
    title: String,
    subtitle: String,
    ready: Boolean,
    actionLabel: String?,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(JoyridePalette.Surface)
            .border(1.dp, JoyridePalette.SurfaceBorder, RoundedCornerShape(18.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (ready) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (ready) JoyridePalette.Green else JoyridePalette.Muted,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = JoyridePalette.Ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = JoyridePalette.Muted,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
            )
        }
        if (actionLabel != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = actionLabel,
                color = JoyridePalette.BlueSoft,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onAction)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeScreen(
    sessionStatus: LiveSessionService.Status,
    pendingStart: Boolean,
    statusMessage: String,
    controlsReady: Boolean,
    hasApiKey: Boolean,
    micGranted: Boolean,
    routineCount: Int,
    modelId: String,
    providerLabel: String,
    offerWidgetPin: Boolean,
    onToggleSession: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenRoutines: () -> Unit,
    onOpenAccessChecklist: () -> Unit,
    onPinWidget: () -> Unit,
    onAddTile: () -> Unit,
    onReplaySetup: () -> Unit,
) {
    val live = sessionStatus != LiveSessionService.Status.IDLE
    var menuExpanded by remember { mutableStateOf(false) }

    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val buttonScale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 450f),
        label = "startScale",
    )

    val transition = rememberInfiniteTransition(label = "liveWash")
    val livePulse by transition.animateFloat(
        initialValue = 0.65f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "livePulse",
    )

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
    ) {
        val compactHeight = maxHeight < 500.dp
        val horizontalPad = when {
            maxWidth < 360.dp -> 16.dp
            maxWidth >= 600.dp -> 32.dp
            else -> 24.dp
        }
        val orbSize = minOf(maxHeight * 0.42f, maxWidth * 0.54f).coerceIn(136.dp, 232.dp)
        val cursorSize = orbSize * 0.35f
        val orbLabelSize = if (orbSize < 170.dp) 19.sp else 23.sp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .let { if (compactHeight) it.verticalScroll(rememberScrollState()) else it }
                .padding(horizontal = horizontalPad, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top bar with Joyride "•••" overflow button
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
            ) {
                if (!live && !pendingStart) {
                    Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Color(0x1AFFFFFF)),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreHoriz,
                                contentDescription = "More options",
                                tint = Color.White,
                            )
                        }

                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                            modifier = Modifier.background(JoyridePalette.Panel),
                        ) {
                            DropdownMenuItem(
                                text = { Text("Saved Routines & Memory", color = JoyridePalette.Ink) },
                                onClick = {
                                    menuExpanded = false
                                    onOpenRoutines()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("API Key & Model Settings", color = JoyridePalette.Ink) },
                                onClick = {
                                    menuExpanded = false
                                    onOpenSettings()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Permissions & Controls", color = JoyridePalette.Ink) },
                                onClick = {
                                    menuExpanded = false
                                    onOpenAccessChecklist()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Add Widget to Home", color = JoyridePalette.Ink) },
                                onClick = {
                                    menuExpanded = false
                                    onPinWidget()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Add to Quick Settings", color = JoyridePalette.Ink) },
                                onClick = {
                                    menuExpanded = false
                                    onAddTile()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Replay setup", color = JoyridePalette.Ink) },
                                onClick = {
                                    menuExpanded = false
                                    onReplaySetup()
                                },
                            )
                        }
                    }
                }
            }

            // Centered responsive circular orb + cursor + Start/Stop
            Column(
                modifier = Modifier.padding(vertical = if (compactHeight) 12.dp else 0.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(orbSize)
                        .scale(buttonScale)
                        .clip(CircleShape)
                        .clickable(
                            enabled = live || !pendingStart,
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = onToggleSession,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val washColor = if (live) JoyridePalette.Green else JoyridePalette.Blue
                        val alpha = if (live) 0.42f * livePulse else 0.34f
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(washColor.copy(alpha = alpha), Color(0x16459DFF), Color.Transparent),
                                center = Offset(size.width / 2f, size.height / 2f),
                                radius = size.minDimension / 2f,
                            ),
                        )
                        drawCircle(
                            color = Color(0x55ABDCFF),
                            radius = size.minDimension / 2f - 2.dp.toPx(),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx()),
                        )
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Image(
                            painter = painterResource(R.drawable.cursor_pointer),
                            contentDescription = null,
                            modifier = Modifier.size(cursorSize),
                        )
                        Spacer(Modifier.height((orbSize * 0.05f).coerceAtLeast(6.dp)))
                        Text(
                            text = if (live) "Stop" else "Start",
                            color = Color.White,
                            fontSize = orbLabelSize,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.3).sp,
                        )
                    }
                }

                Spacer(Modifier.height(if (compactHeight) 12.dp else 18.dp))

                if (offerWidgetPin && statusMessage.isBlank()) {
                    Text(
                        text = "Add Widget to Home",
                        color = JoyridePalette.BlueSoft,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(onClick = onPinWidget)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                } else if (statusMessage.isNotBlank()) {
                    Text(
                        text = statusMessage,
                        color = JoyridePalette.Muted,
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }

            // Bottom readiness chips & model summary
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusPill(
                        label = if (hasApiKey) "$providerLabel Key" else "No API Key",
                        ok = hasApiKey,
                        onClick = onOpenSettings,
                    )
                    StatusPill(
                        label = if (controlsReady) "Controls Ready" else "Controls Off",
                        ok = controlsReady,
                        onClick = onOpenAccessChecklist,
                    )
                    StatusPill(
                        label = if (micGranted) "Mic Ready" else "Mic Needed",
                        ok = micGranted,
                        onClick = onOpenAccessChecklist,
                    )
                    StatusPill(
                        label = "Routines ($routineCount)",
                        ok = true,
                        onClick = onOpenRoutines,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Model: $modelId",
                    color = JoyridePalette.Muted,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun StatusPill(
    label: String,
    ok: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(JoyridePalette.Surface)
            .border(1.dp, JoyridePalette.SurfaceBorder, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(if (ok) JoyridePalette.Green else JoyridePalette.Red),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            color = JoyridePalette.Ink,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun PillButton(
    label: String,
    primary: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp),
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) Color.White else JoyridePalette.PillSecondary,
            contentColor = if (primary) Color.Black else JoyridePalette.Ink,
        ),
    ) {
        Text(
            text = label,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
