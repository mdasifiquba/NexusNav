package com.example.mycompose.mouse.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.mycompose.mouse.auth.RoutineStore

@Composable
fun RoutinesScreen(
    routines: List<RoutineStore.SavedRoutine>,
    initialMemoryNotes: String,
    onBack: () -> Unit,
    onSaveRoutine: (title: String, instructions: String) -> Unit,
    onDeleteRoutine: (id: String) -> Unit,
    onRunRoutine: (RoutineStore.SavedRoutine) -> Unit,
    onSaveMemory: (String) -> Unit,
) {
    var titleInput by remember { mutableStateOf("") }
    var instructionsInput by remember { mutableStateOf("") }
    var memoryInput by remember(initialMemoryNotes) { mutableStateOf(initialMemoryNotes) }
    var feedback by remember { mutableStateOf<String?>(null) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = JoyridePalette.Ink,
        unfocusedTextColor = JoyridePalette.Ink,
        focusedContainerColor = JoyridePalette.Surface,
        unfocusedContainerColor = JoyridePalette.Surface,
        focusedBorderColor = JoyridePalette.Blue,
        unfocusedBorderColor = JoyridePalette.SurfaceBorder,
        cursorColor = JoyridePalette.Blue,
    )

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
        IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Back",
                tint = JoyridePalette.Ink,
            )
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = "Saved Routines & Memory",
            color = JoyridePalette.Ink,
            fontSize = 25.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Save multi-step tasks once. Tap Run or ask for a routine by name during any live session.",
            color = JoyridePalette.Muted,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )

        Spacer(Modifier.height(20.dp))
        Text(
            text = "Create Routine",
            color = JoyridePalette.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = titleInput,
            onValueChange = {
                titleInput = it
                feedback = null
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("Routine name (e.g. Morning Brief)", color = JoyridePalette.Muted) },
            colors = fieldColors,
            shape = RoundedCornerShape(16.dp),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = instructionsInput,
            onValueChange = {
                instructionsInput = it
                feedback = null
            },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 4,
            placeholder = {
                Text(
                    "Steps (e.g. Open Gmail, read unread subjects, then open Chrome)",
                    color = JoyridePalette.Muted,
                    fontSize = 13.5.sp,
                )
            },
            colors = fieldColors,
            shape = RoundedCornerShape(16.dp),
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                if (titleInput.isBlank() || instructionsInput.isBlank()) {
                    feedback = "Enter both a routine name and instructions."
                    return@Button
                }
                onSaveRoutine(titleInput, instructionsInput)
                titleInput = ""
                instructionsInput = ""
                feedback = "Routine saved."
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = Color.White,
                contentColor = Color.Black,
            ),
        ) {
            Text("Save Routine", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
        }

        if (!feedback.isNullOrBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = feedback!!,
                color = JoyridePalette.BlueSoft,
                fontSize = 13.sp,
            )
        }

        Spacer(Modifier.height(22.dp))
        Text(
            text = "Saved Workflows (${routines.size})",
            color = JoyridePalette.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(10.dp))

        if (routines.isEmpty()) {
            Text(
                text = "No saved routines yet.",
                color = JoyridePalette.Muted,
                fontSize = 13.5.sp,
            )
        } else {
            routines.forEach { routine ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(JoyridePalette.Surface)
                        .border(1.dp, JoyridePalette.SurfaceBorder, RoundedCornerShape(18.dp))
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (routine.steps.isNotEmpty()) {
                                "${routine.title}  •  Mimic (${routine.steps.size})"
                            } else {
                                routine.title
                            },
                            color = JoyridePalette.Ink,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = routine.instructions,
                            color = JoyridePalette.Muted,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(JoyridePalette.Blue.copy(alpha = 0.22f))
                            .clickable { onRunRoutine(routine) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Run",
                                tint = JoyridePalette.BlueSoft,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = "Run",
                                color = JoyridePalette.BlueSoft,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    IconButton(
                        onClick = { onDeleteRoutine(routine.id) },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete",
                            tint = JoyridePalette.Muted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            text = "Personal Memory & Preferences",
            color = JoyridePalette.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Saved preferences NexusNav should remember across sessions (preferred apps, city, safety rules).",
            color = JoyridePalette.Muted,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = memoryInput,
            onValueChange = { memoryInput = it },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 4,
            placeholder = {
                Text(
                    "e.g. Use Chrome for searches, prefer Hindi replies, always ask before deleting files.",
                    color = JoyridePalette.Muted,
                    fontSize = 13.5.sp,
                )
            },
            colors = fieldColors,
            shape = RoundedCornerShape(16.dp),
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                onSaveMemory(memoryInput)
                feedback = "Preferences saved."
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = JoyridePalette.PillSecondary,
                contentColor = JoyridePalette.Ink,
            ),
        ) {
            Text("Save Memory", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(20.dp))
    }
    }
}
