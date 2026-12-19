package com.example.mycompose.mouse.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.mycompose.mouse.auth.ApiKeyStore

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
    showBackButton: Boolean,
    primaryLabel: String,
    onBack: () -> Unit,
    onClearKey: () -> Unit,
    onSave: (newApiKeyOrNull: String?, config: ApiKeyStore.LiveConfig) -> Unit,
) {
    var apiKeyInput by remember { mutableStateOf("") }
    var keyVisible by remember { mutableStateOf(false) }
    var modelId by remember { mutableStateOf(initialConfig.modelId) }
    var systemPrompt by remember { mutableStateOf(initialConfig.systemPrompt) }
    var language by remember { mutableStateOf(initialConfig.language) }
    var maxMinutes by remember { mutableIntStateOf(initialConfig.maxSessionMinutes) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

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
            text = "Connect Gemini Live",
            color = JoyridePalette.Ink,
            fontSize = 26.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Your Gemini API key is encrypted locally via AndroidKeyStore AES-GCM and never logged.",
            color = JoyridePalette.Muted,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )

        Spacer(Modifier.height(22.dp))
        Text(
            text = "Gemini API Key",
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
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = {
                Text(
                    text = if (hasSavedKey) "Saved: $initialApiKeyPreview (leave blank to keep)" else "AIza...",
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

        if (hasSavedKey) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onClearKey) {
                    Text("Remove saved key", color = JoyridePalette.Red, fontSize = 13.sp)
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = "Gemini Live Model ID",
            color = JoyridePalette.Ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ApiKeyStore.SUGGESTED_MODELS.forEach { preset ->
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
            placeholder = { Text(ApiKeyStore.DEFAULT_MODEL_ID, color = JoyridePalette.Muted) },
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
                if (trimmedKey.isEmpty() && !hasSavedKey) {
                    errorMessage = "Enter a valid Gemini API key to continue."
                    return@Button
                }
                onSave(
                    trimmedKey.takeIf { it.isNotEmpty() },
                    ApiKeyStore.LiveConfig(
                        modelId = modelId.trim().ifEmpty { ApiKeyStore.DEFAULT_MODEL_ID },
                        systemPrompt = systemPrompt.trim(),
                        language = language.trim().ifEmpty { ApiKeyStore.DEFAULT_LANGUAGE },
                        maxSessionMinutes = maxMinutes,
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
