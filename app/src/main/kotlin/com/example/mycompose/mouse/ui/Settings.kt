package com.example.mycompose.mouse.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.mycompose.mouse.accessibility.CharacterAvatarDrawer
import com.example.mycompose.mouse.accessibility.CharacterAvatarState
import com.example.mycompose.mouse.accessibility.CharacterMood
import com.example.mycompose.mouse.auth.ApiKeyStore
import com.example.mycompose.mouse.live.HttpVisionAgentClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal object JoyridePalette {
    val Background = Color(0xFF000000)
    val Surface = Color(0xFF141417)
    val SurfaceBorder = Color(0x22FFFFFF)
    val Panel = Color(0xFF222225)
    val PillSecondary = Color(0xFF262626)
    val Blue = Color(0xFF459DFF)
    val BlueSoft = Color(0xFF67B3FF)
    val Ink = Color(0xFFE6E6E6)
    val Muted = Color(0xFFA1A1A6)
    val Green = Color(0xFF14BD79)
    val Red = Color(0xFFFF4451)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    initialApiKeyPreview: String,
    hasSavedKey: Boolean,
    initialConfig: ApiKeyStore.LiveConfig,
    initialCursorConfig: ApiKeyStore.CursorConfig,
    showBackButton: Boolean,
    primaryLabel: String,
    onBack: () -> Unit,
    onClearKey: (ApiKeyStore.Provider) -> Unit,
    onLookupKey: (ApiKeyStore.Provider) -> Pair<Boolean, String> = { p ->
        if (p == initialConfig.provider) hasSavedKey to initialApiKeyPreview else false to ""
    },
    onLookupRawKey: (ApiKeyStore.Provider) -> String? = { null },
    onSave: (
        newApiKeyOrNull: String?,
        config: ApiKeyStore.LiveConfig,
        cursorConfig: ApiKeyStore.CursorConfig,
    ) -> Unit,
) {
    var provider by remember { mutableStateOf(initialConfig.provider) }
    var baseUrl by remember { mutableStateOf(initialConfig.baseUrl.ifBlank { initialConfig.provider.defaultBaseUrl }) }
    var apiKeyInput by remember { mutableStateOf("") }
    var keyVisible by remember { mutableStateOf(false) }
    var modelId by remember { mutableStateOf(initialConfig.modelId) }
    var systemPrompt by remember { mutableStateOf(initialConfig.systemPrompt) }
    var language by remember { mutableStateOf(initialConfig.language) }
    var maxMinutes by remember { mutableIntStateOf(initialConfig.maxSessionMinutes) }
    var vadIgnoreNoise by remember { mutableStateOf(initialConfig.vadIgnoreRoomNoise) }
    var cursorAvatar by remember { mutableStateOf(initialCursorConfig.avatar) }
    var cursorVoice by remember { mutableStateOf(initialCursorConfig.voiceName) }
    var cursorAnim by remember { mutableStateOf(initialCursorConfig.animation) }
    var cursorColor by remember { mutableStateOf(initialCursorConfig.color) }
    var cursorSize by remember { mutableStateOf(initialCursorConfig.size) }
    var cursorSparkles by remember { mutableStateOf(initialCursorConfig.sparkles) }
    var cursorIdleSway by remember { mutableStateOf(initialCursorConfig.idleSway) }
    var cursorTapPulse by remember { mutableStateOf(initialCursorConfig.tapPulse) }
    var cursorDynamicSize by remember { mutableStateOf(initialCursorConfig.dynamicSize) }
    var floatingButtonEnabled by remember { mutableStateOf(initialCursorConfig.floatingButtonEnabled) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var testStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testingApi by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val (activeHasSavedKey, activeKeyPreview) = remember(provider, hasSavedKey, initialApiKeyPreview) {
        onLookupKey(provider)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(JoyridePalette.Background),
    ) {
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
        if (showBackButton) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = JoyridePalette.Ink,
                )
            }
        } else {
            Spacer(Modifier.height(12.dp))
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = "AI Provider & Model",
            color = JoyridePalette.Ink,
            fontSize = 26.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Use Gemini Live (voice + screen) or your own OpenAI-compatible / Anthropic BYOK API key. Keys stay encrypted via AndroidKeyStore.",
            color = JoyridePalette.Muted,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )

        Spacer(Modifier.height(18.dp))
        Text(
            text = "Provider",
            color = JoyridePalette.Ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ApiKeyStore.Provider.entries.forEach { p ->
                SelectableChip(
                    label = p.label,
                    selected = provider == p,
                    onClick = {
                        if (provider != p) {
                            provider = p
                            modelId = p.defaultModel
                            baseUrl = p.defaultBaseUrl
                            apiKeyInput = ""
                            testStatus = null
                            errorMessage = null
                        }
                    },
                )
            }
        }

        if (provider != ApiKeyStore.Provider.GEMINI_LIVE) {
            Spacer(Modifier.height(14.dp))
            Text(
                text = "API Base URL",
                color = JoyridePalette.Ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = baseUrl,
                onValueChange = {
                    baseUrl = it
                    testStatus = null
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text(provider.defaultBaseUrl, color = JoyridePalette.Muted) },
                colors = darkFieldColors(),
                shape = RoundedCornerShape(16.dp),
            )
        }

        Spacer(Modifier.height(18.dp))
        Text(
            text = "${provider.label} API Key",
            color = JoyridePalette.Ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = apiKeyInput,
            onValueChange = {
                apiKeyInput = it
                errorMessage = null
                testStatus = null
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = {
                Text(
                    text = if (activeHasSavedKey) "Saved: $activeKeyPreview (leave blank to keep)" else provider.keyHint,
                    color = JoyridePalette.Muted,
                    fontSize = 14.sp,
                )
            },
            visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { keyVisible = !keyVisible }) {
                    Icon(
                        imageVector = if (keyVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (keyVisible) "Hide key" else "Show key",
                        tint = JoyridePalette.Muted,
                    )
                }
            },
            colors = darkFieldColors(),
            shape = RoundedCornerShape(16.dp),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                enabled = !testingApi,
                onClick = {
                    val keyToTest = apiKeyInput.trim().ifEmpty { onLookupRawKey(provider).orEmpty() }
                    if (keyToTest.isEmpty()) {
                        testStatus = false to "Enter or save an API key first."
                        return@TextButton
                    }
                    testingApi = true
                    testStatus = null
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            HttpVisionAgentClient.testConnection(
                                provider = provider,
                                apiKey = keyToTest,
                                modelId = modelId.trim().ifEmpty { provider.defaultModel },
                                baseUrl = baseUrl.trim().ifEmpty { provider.defaultBaseUrl },
                            )
                        }
                        testingApi = false
                        testStatus = res.fold(
                            onSuccess = { true to it },
                            onFailure = { false to (it.message ?: "Connection failed") },
                        )
                    }
                },
            ) {
                Text(
                    text = if (testingApi) "Testing…" else "Test API",
                    color = JoyridePalette.BlueSoft,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (activeHasSavedKey) {
                TextButton(onClick = {
                    onClearKey(provider)
                    testStatus = null
                }) {
                    Text("Remove saved key", color = JoyridePalette.Red, fontSize = 13.sp)
                }
            }
        }

        testStatus?.let { (ok, msg) ->
            Text(
                text = msg,
                color = if (ok) JoyridePalette.Green else JoyridePalette.Red,
                fontSize = 12.sp,
            )
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = "${provider.label} Model ID",
            color = JoyridePalette.Ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            provider.suggestedModels.forEach { preset ->
                val selected = modelId.trim() == preset
                SelectableChip(
                    label = preset,
                    selected = selected,
                    onClick = { modelId = preset },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = modelId,
            onValueChange = { modelId = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(provider.defaultModel, color = JoyridePalette.Muted) },
            colors = darkFieldColors(),
            shape = RoundedCornerShape(16.dp),
        )

        Spacer(Modifier.height(18.dp))
        Text(
            text = "Preferred Language (optional)",
            color = JoyridePalette.Ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                ApiKeyStore.DEFAULT_LANGUAGE,
                "Hindi",
                "Hinglish",
                "English",
            ).forEach { lang ->
                SelectableChip(
                    label = lang,
                    selected = language == lang,
                    onClick = { language = lang },
                )
            }
        }

        Spacer(Modifier.height(18.dp))
        Text(
            text = "Custom System Instructions (optional)",
            color = JoyridePalette.Ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = systemPrompt,
            onValueChange = { systemPrompt = it },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 4,
            placeholder = {
                Text(
                    "e.g. Confirm before sending messages or making payments.",
                    color = JoyridePalette.Muted,
                    fontSize = 14.sp,
                )
            },
            colors = darkFieldColors(),
            shape = RoundedCornerShape(16.dp),
        )

        Spacer(Modifier.height(18.dp))
        Text(
            text = "Voice Detection Speed",
            color = JoyridePalette.Ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SelectableChip(
                label = "Instant (Ultra-Fast)",
                selected = !vadIgnoreNoise,
                onClick = { vadIgnoreNoise = false },
            )
            SelectableChip(
                label = "Noise-Safe (Loud Room)",
                selected = vadIgnoreNoise,
                onClick = { vadIgnoreNoise = true },
            )
        }

        Spacer(Modifier.height(22.dp))
        Text(
            text = "Cursor Pointer & Animation",
            color = JoyridePalette.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
        CursorPreviewStage(
            avatar = cursorAvatar,
            animation = cursorAnim,
            color = cursorColor,
            size = cursorSize,
            sparkles = cursorSparkles,
            tapPulse = cursorTapPulse,
            dynamicSize = cursorDynamicSize,
        )

        Spacer(Modifier.height(12.dp))
        Text(
            text = "Character Style",
            color = JoyridePalette.Muted,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ApiKeyStore.CursorAvatar.entries.forEach { style ->
                SelectableChip(
                    label = style.label,
                    selected = cursorAvatar == style,
                    onClick = { cursorAvatar = style },
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Text(
            text = "Character Voice (Gemini Live)",
            color = JoyridePalette.Muted,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ApiKeyStore.SUGGESTED_VOICES.forEach { (voiceId, voiceLabel) ->
                val chipLabel = if (voiceId == ApiKeyStore.VOICE_AUTO) {
                    "Auto (${cursorAvatar.defaultVoiceName})"
                } else {
                    voiceLabel
                }
                SelectableChip(
                    label = chipLabel,
                    selected = cursorVoice == voiceId,
                    onClick = { cursorVoice = voiceId },
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Text(
            text = "Movement Style",
            color = JoyridePalette.Muted,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ApiKeyStore.CursorAnimation.entries.forEach { mode ->
                SelectableChip(
                    label = mode.label,
                    selected = cursorAnim == mode,
                    onClick = { cursorAnim = mode },
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Text(
            text = "Cursor Color",
            color = JoyridePalette.Muted,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ApiKeyStore.CursorColor.entries.forEach { swatch ->
                val selected = cursorColor == swatch
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(swatch.argb))
                        .border(
                            width = if (selected) 3.dp else 1.dp,
                            color = if (selected) Color.White else JoyridePalette.SurfaceBorder,
                            shape = CircleShape,
                        )
                        .clickable { cursorColor = swatch },
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Text(
            text = "Cursor Size & Effects",
            color = JoyridePalette.Muted,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ApiKeyStore.CursorSize.entries.forEach { sz ->
                SelectableChip(
                    label = sz.label,
                    selected = cursorSize == sz,
                    onClick = { cursorSize = sz },
                )
            }
            SelectableChip(
                label = "Genie Stars",
                selected = cursorSparkles,
                onClick = { cursorSparkles = !cursorSparkles },
            )
            SelectableChip(
                label = "Auto Size",
                selected = cursorDynamicSize,
                onClick = { cursorDynamicSize = !cursorDynamicSize },
            )
            SelectableChip(
                label = "Idle Sway",
                selected = cursorIdleSway,
                onClick = { cursorIdleSway = !cursorIdleSway },
            )
            SelectableChip(
                label = "Tap Ripple",
                selected = cursorTapPulse,
                onClick = { cursorTapPulse = !cursorTapPulse },
            )
            SelectableChip(
                label = "Floating Double-Tap",
                selected = floatingButtonEnabled,
                onClick = { floatingButtonEnabled = !floatingButtonEnabled },
            )
        }

        Spacer(Modifier.height(18.dp))
        Text(
            text = "Auto-stop Session Timeout",
            color = JoyridePalette.Ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(5, 10, 15, 30).forEach { mins ->
                SelectableChip(
                    label = "$mins min",
                    selected = maxMinutes == mins,
                    onClick = { maxMinutes = mins },
                )
            }
        }

        if (!errorMessage.isNullOrBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = errorMessage!!,
                color = JoyridePalette.Red,
                fontSize = 13.sp,
            )
        }

        Spacer(Modifier.height(24.dp))
        Button(
            onClick = {
                val trimmedKey = apiKeyInput.trim()
                if (trimmedKey.isEmpty() && !activeHasSavedKey) {
                    errorMessage = "Enter a valid ${provider.label} API key to continue."
                    return@Button
                }
                onSave(
                    trimmedKey.takeIf { it.isNotEmpty() },
                    ApiKeyStore.LiveConfig(
                        modelId = modelId.trim().ifEmpty { provider.defaultModel },
                        systemPrompt = systemPrompt.trim(),
                        language = language.trim().ifEmpty { ApiKeyStore.DEFAULT_LANGUAGE },
                        maxSessionMinutes = maxMinutes,
                        vadIgnoreRoomNoise = vadIgnoreNoise,
                        provider = provider,
                        baseUrl = baseUrl.trim().ifEmpty { provider.defaultBaseUrl },
                    ),
                    ApiKeyStore.CursorConfig(
                        avatar = cursorAvatar,
                        voiceName = cursorVoice,
                        animation = cursorAnim,
                        color = cursorColor,
                        size = cursorSize,
                        sparkles = cursorSparkles,
                        idleSway = cursorIdleSway,
                        tapPulse = cursorTapPulse,
                        dynamicSize = cursorDynamicSize,
                        floatingButtonEnabled = floatingButtonEnabled,
                    ),
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp),
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = Color.White,
                contentColor = Color.Black,
            ),
        ) {
            Text(
                text = primaryLabel,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(20.dp))
    }
    }
}

@Composable
private fun CursorPreviewStage(
    avatar: ApiKeyStore.CursorAvatar,
    animation: ApiKeyStore.CursorAnimation,
    color: ApiKeyStore.CursorColor,
    size: ApiKeyStore.CursorSize,
    sparkles: Boolean,
    tapPulse: Boolean,
    dynamicSize: Boolean,
) {
    var target by remember { mutableStateOf(Offset(140f, 84f)) }
    var tapCounter by remember { mutableIntStateOf(0) }
    var previewMood by remember { mutableStateOf(CharacterMood.IDLE) }
    val pulseProgress = remember { Animatable(1f) }
    val snapAnim = remember { Animatable(0f) }
    val blinkAnim = remember { Animatable(0f) }
    var isEnlarged by remember { mutableStateOf(false) }
    val avatarDrawer = remember(avatar) { CharacterAvatarDrawer.create(avatar) }
    val idleTransition = rememberInfiniteTransition(label = "avatarPreviewIdle")
    val idlePhase by idleTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "genieIdlePhase",
    )

    LaunchedEffect(Unit) {
        while (true) {
            delay(2300L)
            blinkAnim.snapTo(0f)
            blinkAnim.animateTo(1f, tween(60))
            blinkAnim.animateTo(0f, tween(110))
        }
    }

    LaunchedEffect(tapCounter) {
        if (tapCounter > 0) {
            isEnlarged = true
            delay(130L)
            snapAnim.snapTo(1f)
            if (tapPulse) {
                pulseProgress.snapTo(0f)
                launch { pulseProgress.animateTo(1f, tween(340)) }
            }
            snapAnim.animateTo(0f, tween(340))
            isEnlarged = false
        }
    }

    val animatedOffset by animateOffsetAsState(
        targetValue = target,
        animationSpec = when (animation) {
            ApiKeyStore.CursorAnimation.SPRING -> spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMediumLow,
            )
            ApiKeyStore.CursorAnimation.SNAPPY -> tween(85, easing = FastOutSlowInEasing)
            ApiKeyStore.CursorAnimation.GENIE_SPARKLES,
            ApiKeyStore.CursorAnimation.TRAIL,
            ApiKeyStore.CursorAnimation.GLIDE -> tween(220, easing = FastOutSlowInEasing)
        },
        label = "previewCursor",
    )

    val moving = animatedOffset != target
    val scaleFactor by animateFloatAsState(
        targetValue = when {
            !dynamicSize -> 1f
            isEnlarged && !moving -> 1.18f
            else -> 0.78f
        },
        animationSpec = spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMedium),
        label = "previewScale",
    )

    val isCharacter = avatarDrawer != null
    val sparklesActive = sparkles || animation == ApiKeyStore.CursorAnimation.GENIE_SPARKLES
    val showTrail = isCharacter || sparklesActive || animation == ApiKeyStore.CursorAnimation.TRAIL || animation == ApiKeyStore.CursorAnimation.SPRING

    Column {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (isCharacter) 142.dp else 118.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(JoyridePalette.Surface)
            .border(1.dp, JoyridePalette.SurfaceBorder, RoundedCornerShape(18.dp))
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    target = offset
                    tapCounter++
                }
            },
    ) {
        Text(
            text = "Tap anywhere here to preview cursor",
            color = JoyridePalette.Muted,
            fontSize = 12.sp,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(10.dp),
        )

        if (tapPulse && pulseProgress.value < 1f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val p = pulseProgress.value
                drawCircle(
                    color = Color(color.argb).copy(alpha = (1f - p) * 0.7f),
                    radius = (8 + 22 * p).dp.toPx(),
                    center = target,
                    style = Stroke(width = 2.5.dp.toPx()),
                )
            }
        }

        if (showTrail && (animatedOffset != target || (tapPulse && pulseProgress.value < 1f))) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val moving = animatedOffset != target
                val starColors = listOf(
                    Color(0xFFFFE57F),
                    Color(0xFF64F4FF),
                    Color(0xFFFF8A3D),
                    Color.White,
                    Color(color.argb),
                )
                for (i in 1..12) {
                    val t = i / 13f
                    val trailPos = if (moving) {
                        Offset(
                            x = animatedOffset.x + (target.x - animatedOffset.x) * (1f - t) + sin(i * 1.9f) * 8.dp.toPx(),
                            y = animatedOffset.y + (target.y - animatedOffset.y) * (1f - t) + cos(i * 2.1f) * 8.dp.toPx(),
                        )
                    } else {
                        val p = pulseProgress.value
                        val angle = (2.0 * PI * i / 12.0)
                        Offset(
                            x = target.x + (cos(angle) * (10 + 24 * p)).toFloat(),
                            y = target.y + (sin(angle) * (10 + 24 * p)).toFloat(),
                        )
                    }
                    val alpha = (1f - t) * 0.9f
                    val c = starColors[i % starColors.size].copy(alpha = alpha)
                    if (sparklesActive && i % 3 == 1) {
                        val r = (8.2f - i * 0.35f).coerceAtLeast(3.2f).dp.toPx()
                        val inner = r * 0.28f
                        val cx = trailPos.x
                        val cy = trailPos.y
                        val star = Path().apply {
                            moveTo(cx, cy - r)
                            lineTo(cx + inner, cy - inner)
                            lineTo(cx + r, cy)
                            lineTo(cx + inner, cy + inner)
                            lineTo(cx, cy + r)
                            lineTo(cx - inner, cy + inner)
                            lineTo(cx - r, cy)
                            lineTo(cx - inner, cy - inner)
                            close()
                        }
                        rotate(degrees = i * 25f, pivot = trailPos) {
                            drawPath(star, color = c)
                        }
                    } else if (sparklesActive && i % 3 == 2) {
                        drawLine(
                            color = c,
                            start = trailPos,
                            end = Offset(
                                trailPos.x + cos(i * 1.4f) * 7.dp.toPx(),
                                trailPos.y + sin(i * 1.4f) * 7.dp.toPx(),
                            ),
                            strokeWidth = 2.2.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    } else {
                        drawCircle(
                            color = c.copy(alpha = if (isCharacter) alpha * 0.48f else alpha),
                            radius = (if (isCharacter) 9.5f - i * 0.4f else 5.0f - i * 0.25f).coerceAtLeast(2.0f).dp.toPx(),
                            center = trailPos,
                        )
                    }
                }
            }
        }

        val cursorSizeDp = (size.dp * scaleFactor).dp
        val blink = blinkAnim.value
        val activeDrawer = avatarDrawer
        if (activeDrawer != null) {
            val avatarWidthDp = cursorSizeDp * 1.48f
            val avatarHeightDp = cursorSizeDp * 1.48f * 1.12f
            val snapVal = snapAnim.value
            val previewSpeech = when {
                snapVal > 0.05f -> snapVal * 0.85f
                previewMood == CharacterMood.SPEAKING -> ((sin(idlePhase * 5f) + 1f) * 0.42f)
                else -> ((sin(idlePhase * 3f) + 1f) * 0.18f)
            }
            val previewShape = ((sin(idlePhase * 2.2f) + 1f) * 0.5f)
            Canvas(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (animatedOffset.x - avatarWidthDp.toPx() * CharacterAvatarDrawer.PIVOT_X_RATIO).roundToInt(),
                            (animatedOffset.y - avatarHeightDp.toPx() * CharacterAvatarDrawer.PIVOT_Y_RATIO).roundToInt(),
                        )
                    }
                    .size(width = avatarWidthDp, height = avatarHeightDp),
            ) {
                val dx = target.x - animatedOffset.x
                val dy = target.y - animatedOffset.y
                val mag = kotlin.math.hypot(dx, dy)
                drawIntoCanvas { canvas ->
                    activeDrawer.draw(
                        canvas = canvas.nativeCanvas,
                        width = this.size.width,
                        height = this.size.height,
                        state = CharacterAvatarState(
                            fillColor = color.argb,
                            glowHalo = sparklesActive,
                            blinkAmount = blink,
                            lookX = if (mag > 4f) (dx / mag) * 1.1f else 0f,
                            lookY = if (mag > 4f) (dy / mag) * 0.8f else 0f,
                            moveAmount = if (moving) 0.85f else 0f,
                            speechLevel = previewSpeech,
                            speechShape = previewShape,
                            tapAmount = snapVal * 0.9f,
                            snapAmount = snapVal,
                            listening = previewMood == CharacterMood.LISTENING,
                            mood = if (moving) CharacterMood.DRAGGING else previewMood,
                            springVelocityX = if (moving) (dx / mag.coerceAtLeast(1f)) * 1.5f else 0f,
                            springVelocityY = if (moving) (dy / mag.coerceAtLeast(1f)) * 1.5f else 0f,
                            idlePhase = idlePhase,
                        ),
                    )
                }
            }
        } else {
        Canvas(
            modifier = Modifier
                .offset {
                    val pivotPx = (4f / 44f) * cursorSizeDp.toPx()
                    IntOffset(
                        (animatedOffset.x - pivotPx).roundToInt(),
                        (animatedOffset.y - pivotPx).roundToInt(),
                    )
                }
                .size(cursorSizeDp),
        ) {
            val sx = this.size.width / 44f
            val sy = this.size.height / 44f
            val path = Path().apply {
                moveTo(4.2f * sx, 9.2f * sy)
                cubicTo(3.1f * sx, 4.6f * sy, 5.4f * sx, 2.6f * sy, 9.6f * sx, 3.7f * sy)
                cubicTo(16.6f * sx, 5.5f * sy, 28.4f * sx, 9.8f * sy, 34.4f * sx, 12.8f * sy)
                cubicTo(38.8f * sx, 15.0f * sy, 39.2f * sx, 19.8f * sy, 34.5f * sx, 21.5f * sy)
                lineTo(26.2f * sx, 24.1f * sy)
                cubicTo(24.3f * sx, 24.7f * sy, 23.4f * sx, 25.5f * sy, 22.6f * sx, 27.2f * sy)
                lineTo(18.9f * sx, 35.6f * sy)
                cubicTo(16.9f * sx, 39.9f * sy, 12.2f * sx, 40.3f * sy, 10.2f * sx, 35.4f * sy)
                cubicTo(7.7f * sx, 29.1f * sy, 5.4f * sx, 17.2f * sy, 4.2f * sx, 9.2f * sy)
                close()
            }
            val fill = Color(color.argb)
            drawPath(path, color = fill)
            drawPath(
                path,
                color = if (fill == Color.White) Color(0xFF161522) else Color.White,
                style = Stroke(width = 2.2f * sx, join = StrokeJoin.Round),
            )
            val openness = (1f - blink).coerceIn(0f, 1f)
            if (openness < 0.25f) {
                drawLine(
                    color = Color(0xFF161522),
                    start = Offset(12.2f * sx, 16.5f * sy),
                    end = Offset(16.2f * sx, 16.5f * sy),
                    strokeWidth = 2.1f * sx,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = Color(0xFF161522),
                    start = Offset(19.2f * sx, 16.5f * sy),
                    end = Offset(23.2f * sx, 16.5f * sy),
                    strokeWidth = 2.1f * sx,
                    cap = StrokeCap.Round,
                )
            } else {
                val h = (5.3f * openness) * sy
                drawOval(
                    color = Color(0xFF161522),
                    topLeft = Offset(12.5f * sx, (16.5f * sy) - h / 2f),
                    size = Size(3.6f * sx, h),
                )
                drawOval(
                    color = Color(0xFF161522),
                    topLeft = Offset(19.5f * sx, (16.5f * sy) - h / 2f),
                    size = Size(3.6f * sx, h),
                )
                if (openness > 0.55f) {
                    drawCircle(Color.White.copy(alpha = 0.9f), radius = 0.58f * sx, center = Offset(13.6f * sx, (16.5f * sy) - h * 0.2f))
                    drawCircle(Color.White.copy(alpha = 0.9f), radius = 0.58f * sx, center = Offset(20.6f * sx, (16.5f * sy) - h * 0.2f))
                }
            }
            val mouthPath = Path().apply {
                moveTo(15.45f * sx, 21.35f * sy)
                quadraticTo(17.8f * sx, 22.85f * sy, 20.15f * sx, 21.35f * sy)
            }
            drawPath(
                mouthPath,
                color = Color(0xFF161522),
                style = Stroke(width = 1.65f * sx, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
        }
    }
    if (isCharacter) {
        Spacer(Modifier.height(8.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                CharacterMood.IDLE to "Idle",
                CharacterMood.THINKING to "Think",
                CharacterMood.SPEAKING to "Speak",
                CharacterMood.CELEBRATING to "Celebrate",
            ).forEach { (moodOpt, label) ->
                SelectableChip(
                    label = label,
                    selected = previewMood == moodOpt,
                    onClick = { previewMood = moodOpt },
                )
            }
        }
    }
    }
}

@Composable
private fun SelectableChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) JoyridePalette.Blue.copy(alpha = 0.22f) else JoyridePalette.Surface)
            .border(
                width = 1.dp,
                color = if (selected) JoyridePalette.Blue else JoyridePalette.SurfaceBorder,
                shape = CircleShape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            color = if (selected) JoyridePalette.BlueSoft else JoyridePalette.Ink,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun darkFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = JoyridePalette.Ink,
    unfocusedTextColor = JoyridePalette.Ink,
    focusedContainerColor = JoyridePalette.Surface,
    unfocusedContainerColor = JoyridePalette.Surface,
    focusedBorderColor = JoyridePalette.Blue,
    unfocusedBorderColor = JoyridePalette.SurfaceBorder,
    cursorColor = JoyridePalette.Blue,
)
