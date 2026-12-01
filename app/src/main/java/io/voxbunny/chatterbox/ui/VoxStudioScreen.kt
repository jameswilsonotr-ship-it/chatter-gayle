package io.voxbunny.chatterbox.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Eject
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.theme.ConsoleBorder
import com.example.ui.theme.ConsoleBorderBright
import com.example.ui.theme.ConsoleSurface
import com.example.ui.theme.ConsoleSurfaceHigh
import com.example.ui.theme.MarmaladeAmber
import com.example.ui.theme.MarmaladeAmberContainer
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.NeonCyanContainer
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TelemetryCritical
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import io.voxbunny.chatterbox.data.EngineMode
import io.voxbunny.chatterbox.data.ModelPresetRegistry
import io.voxbunny.chatterbox.ui.components.BbsAnsiTelemetryStrip
import io.voxbunny.chatterbox.ui.components.HardwareStatusPill
import io.voxbunny.chatterbox.ui.components.SiliconConsoleOutputPane
import io.voxbunny.chatterbox.ui.components.VoxStudioTopHeader
import io.voxbunny.chatterbox.ui.components.WaveformOutputPane

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoxStudioScreen(
    viewModel: VoxStudioViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.importReferenceAudio(uri)
    }

    val micDeniedMsg = stringResource(R.string.mic_permission_denied)
    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            viewModel.toggleMicRecording()
        } else {
            viewModel.onMicPermissionDenied(micDeniedMsg)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(ObsidianBg, ColorStopSlate, ObsidianBg),
                )
            )
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 680.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Minimalist Utilitarian Studio Header (zero mascot clutter)
            VoxStudioTopHeader(
                socModel = state.telemetry?.socModel ?: "ANDROID",
                hasHfToken = state.hfToken.isNotBlank(),
                showHfTokenBar = state.showHfTokenBar,
                onToggleHfTokenBar = viewModel::toggleHfTokenBar,
            )

            // 2. Single Main Studio Console Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = ConsoleSurface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, ConsoleBorderBright),
                tonalElevation = 2.dp,
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Single Compact Top Control Bar: Preset Dropdown + Hardware Pill + Unload Icon
                    SinglePresetControlBar(
                        state = state,
                        onSelectPreset = viewModel::selectPreset,
                        onUnload = viewModel::unloadActiveModel,
                        onUpdateCustomRepo = viewModel::updateCustomRepoId,
                        onLoadPreset = viewModel::loadSelectedPresetOnly,
                        onSaveToken = viewModel::saveHfToken,
                        onSelectLanguage = viewModel::selectLanguage,
                        onSelectVoice = viewModel::selectKokoroVoice,
                    )

                    // 1986 BBS ANSI Telemetry Strip
                    BbsAnsiTelemetryStrip(
                        progressFraction = state.progressFraction,
                        accelerator = state.activeAccelerator,
                        rateLabel = state.activeRateLabel,
                        telemetry = state.telemetry,
                        statusLog = state.statusLog,
                        isError = state.executionState is StudioExecutionState.Error,
                    )

                    // Main Prompt Input Box
                    PromptInputSection(
                        state = state,
                        onPromptChange = viewModel::updatePromptText,
                        onInsertTag = viewModel::insertParalinguisticTag,
                    )

                    // Mode-Aware Controls (TTS Voice Clone + Sliders + Mastering OR NPU Silicon Params)
                    if (state.effectiveMode == EngineMode.TTS_ONNX) {
                        TtsReferenceAndParamsSection(
                            state = state,
                            onImportAudio = { audioPickerLauncher.launch(arrayOf("audio/*")) },
                            onRecordMic = {
                                val hasPerm = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.RECORD_AUDIO,
                                ) == PackageManager.PERMISSION_GRANTED
                                if (hasPerm || state.isRecordingMic) {
                                    viewModel.toggleMicRecording()
                                } else {
                                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                            onResetRef = viewModel::resetReferenceClip,
                            onExaggerationChange = viewModel::updateExaggeration,
                            onCfgChange = viewModel::updateCfgWeight,
                            onToggleMastering = viewModel::toggleStudioMastering,
                        )
                    } else {
                        NpuParamsSection(
                            temperature = state.npuTemperature,
                            maxTokens = state.npuMaxTokens,
                            onTemperatureChange = viewModel::updateNpuTemperature,
                            onMaxTokensChange = viewModel::updateNpuMaxTokens,
                        )
                    }

                    // Mode-Aware Primary Action Button
                    PrimaryExecutionButton(
                        state = state,
                        onClick = viewModel::runPrimaryAction,
                    )
                }
            }

            // 3. Mode-Aware Output Pane (Waveform Player + Export .WAV OR Silicon Token Console)
            if (state.effectiveMode == EngineMode.TTS_ONNX) {
                WaveformOutputPane(
                    waveformPeaks = state.renderedWaveformPeaks,
                    hasAudio = state.renderedWavBytes != null,
                    playbackState = state.playbackState,
                    durationSec = state.renderedDurationSec,
                    masteringApplied = state.studioMasteringEnabled,
                    lastExportMessage = state.lastExportMessage,
                    onTogglePlayPause = viewModel::togglePlayback,
                    onSeek = viewModel::seekPlayback,
                    onExportWav = viewModel::exportRenderedWav,
                    onShareWav = {
                        viewModel.buildShareIntent { shareIntent ->
                            context.startActivity(android.content.Intent.createChooser(shareIntent, "Share Vox Studio WAV"))
                        }
                    },
                )
            } else {
                SiliconConsoleOutputPane(
                    outputText = state.npuOutputText,
                    isStreaming = state.executionState is StudioExecutionState.StreamingNpu,
                    tokensPerSec = state.npuTokensPerSec,
                    ttftMs = state.npuTtftMs,
                    onCopy = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Vox Studio Output", state.npuOutputText))
                    },
                    onClear = viewModel::clearNpuOutput,
                )
            }
        }
    }
}

private val ColorStopSlate = androidx.compose.ui.graphics.Color(0xFF0C1220)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SinglePresetControlBar(
    state: VoxStudioUiState,
    onSelectPreset: (io.voxbunny.chatterbox.data.ModelPreset) -> Unit,
    onUnload: () -> Unit,
    onUpdateCustomRepo: (String) -> Unit,
    onLoadPreset: () -> Unit,
    onSaveToken: (String) -> Unit,
    onSelectLanguage: (String) -> Unit,
    onSelectVoice: (String) -> Unit,
) {
    var presetExpanded by remember { mutableStateOf(false) }
    var tokenDraft by remember(state.hfToken) { mutableStateOf(state.hfToken) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Row 1: Single "Model & Engine Preset" dropdown
        ExposedDropdownMenuBox(
            expanded = presetExpanded,
            onExpandedChange = { if (!state.isBusy) presetExpanded = it },
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = state.selectedPreset.displayName,
                onValueChange = {},
                readOnly = true,
                singleLine = true,
                label = {
                    Text(
                        text = stringResource(R.string.preset_dropdown_label),
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = presetExpanded) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = NeonCyan,
                    unfocusedBorderColor = ConsoleBorderBright,
                    focusedContainerColor = ObsidianBg,
                    unfocusedContainerColor = ObsidianBg,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    focusedLabelColor = NeonCyan,
                    unfocusedLabelColor = TextSecondary,
                ),
                textStyle = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                    .fillMaxWidth()
                    .testTag("preset_dropdown"),
            )

            ExposedDropdownMenu(
                expanded = presetExpanded,
                onDismissRequest = { presetExpanded = false },
                modifier = Modifier
                    .background(ConsoleSurfaceHigh)
                    .border(1.dp, ConsoleBorderBright, RoundedCornerShape(6.dp)),
            ) {
                ModelPresetRegistry.presets.forEach { preset ->
                    val isSelected = preset.id == state.selectedPreset.id
                    val accent = if (preset.mode == EngineMode.NPU_LITERT_LM) NeonCyan else MarmaladeAmber
                    DropdownMenuItem(
                        text = {
                            Column(modifier = Modifier.padding(vertical = 2.dp)) {
                                Text(
                                    text = preset.displayName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isSelected) accent else TextPrimary,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                )
                                if (preset.notes.isNotBlank()) {
                                    Text(
                                        text = preset.notes,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        },
                        onClick = {
                            presetExpanded = false
                            onSelectPreset(preset)
                        },
                        modifier = Modifier.testTag("preset_item_${preset.id}"),
                    )
                }
            }
        }

        // Row 2: Inline hardware status pill + contextual pill + Unload button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                HardwareStatusPill(accelerator = state.activeAccelerator)

                if (state.selectedPreset.supportsLanguages) {
                    CompactLanguagePill(
                        selectedCode = state.selectedLanguage,
                        onSelect = onSelectLanguage,
                    )
                }

                if (state.selectedPreset.supportsVoices) {
                    CompactVoicePill(
                        selectedVoice = state.selectedKokoroVoice,
                        onSelect = onSelectVoice,
                    )
                }
            }

            OutlinedButton(
                onClick = onUnload,
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(1.dp, ConsoleBorderBright),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("unload_model_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Eject,
                    contentDescription = stringResource(R.string.unload_content_desc),
                    modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.unload_label),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }

        // Inline Custom Hugging Face Repo ID bar (only when Preset #9 is active)
        AnimatedVisibility(visible = state.selectedPreset.isCustom) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = state.customRepoId,
                    onValueChange = onUpdateCustomRepo,
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.custom_repo_placeholder),
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted,
                        )
                    },
                    textStyle = MaterialTheme.typography.bodySmall,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NeonCyan,
                        unfocusedBorderColor = ConsoleBorder,
                        focusedContainerColor = ObsidianBg,
                        unfocusedContainerColor = ObsidianBg,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("custom_repo_input"),
                )
                Button(
                    onClick = onLoadPreset,
                    enabled = !state.isBusy && state.customRepoId.contains("/"),
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonCyan,
                        contentColor = ObsidianBg,
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("custom_repo_load_button"),
                ) {
                    Text(
                        text = stringResource(R.string.custom_repo_load),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }

        // Collapsible Optional HF Token Bar (toggled from Header Key icon)
        AnimatedVisibility(visible = state.showHfTokenBar) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = tokenDraft,
                    onValueChange = { tokenDraft = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    placeholder = {
                        Text(
                            text = stringResource(R.string.hf_token_placeholder),
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted,
                        )
                    },
                    textStyle = MaterialTheme.typography.bodySmall,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MarmaladeAmber,
                        unfocusedBorderColor = ConsoleBorder,
                        focusedContainerColor = ObsidianBg,
                        unfocusedContainerColor = ObsidianBg,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("hf_token_input"),
                )
                OutlinedButton(
                    onClick = { onSaveToken(tokenDraft) },
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, MarmaladeAmber.copy(alpha = 0.7f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MarmaladeAmber),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("hf_token_save_button"),
                ) {
                    Text(
                        text = stringResource(if (tokenDraft.isBlank()) R.string.hf_token_clear else R.string.hf_token_save),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactLanguagePill(
    selectedCode: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val currentLabel = ModelPresetRegistry.multilingualLanguages
        .firstOrNull { it.first == selectedCode }?.let { "${it.first.uppercase()} • ${it.second}" }
        ?: selectedCode.uppercase()

    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        Surface(
            onClick = { expanded = true },
            color = ConsoleSurfaceHigh,
            shape = RoundedCornerShape(6.dp),
            border = BorderStroke(1.dp, ConsoleBorderBright),
            modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                .testTag("language_selector_pill"),
        ) {
            Text(
                text = currentLabel,
                style = MaterialTheme.typography.labelSmall,
                color = TextPrimary,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            )
        }
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(ConsoleSurfaceHigh),
        ) {
            ModelPresetRegistry.multilingualLanguages.forEach { (code, name) ->
                DropdownMenuItem(
                    text = { Text("${code.uppercase()} — $name", style = MaterialTheme.typography.labelMedium, color = TextPrimary) },
                    onClick = {
                        expanded = false
                        onSelect(code)
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactVoicePill(
    selectedVoice: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        Surface(
            onClick = { expanded = true },
            color = ConsoleSurfaceHigh,
            shape = RoundedCornerShape(6.dp),
            border = BorderStroke(1.dp, MarmaladeAmber.copy(alpha = 0.5f)),
            modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                .testTag("kokoro_voice_pill"),
        ) {
            Text(
                text = "VOICE: $selectedVoice",
                style = MaterialTheme.typography.labelSmall,
                color = MarmaladeAmber,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            )
        }
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(ConsoleSurfaceHigh),
        ) {
            ModelPresetRegistry.kokoroVoices.forEach { voice ->
                DropdownMenuItem(
                    text = { Text(voice, style = MaterialTheme.typography.labelMedium, color = TextPrimary) },
                    onClick = {
                        expanded = false
                        onSelect(voice)
                    },
                )
            }
        }
    }
}

@Composable
private fun PromptInputSection(
    state: VoxStudioUiState,
    onPromptChange: (String) -> Unit,
    onInsertTag: (String) -> Unit,
) {
    val isTts = state.effectiveMode == EngineMode.TTS_ONNX
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(if (isTts) R.string.prompt_label_tts else R.string.prompt_label_npu),
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            Text(
                text = if (isTts) {
                    "${state.promptText.length} ch • ${state.chunkCountPreview} chunk(s) ≤120ch"
                } else {
                    "${state.promptText.length} ch • max ${state.npuMaxTokens} tok"
                },
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
            )
        }

        OutlinedTextField(
            value = state.promptText,
            onValueChange = onPromptChange,
            minLines = 3,
            maxLines = 5,
            placeholder = {
                Text(
                    text = stringResource(if (isTts) R.string.prompt_hint_tts else R.string.prompt_hint_npu),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextMuted,
                )
            },
            textStyle = MaterialTheme.typography.bodyMedium,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = if (isTts) MarmaladeAmber else NeonCyan,
                unfocusedBorderColor = ConsoleBorder,
                focusedContainerColor = ObsidianBg,
                unfocusedContainerColor = ObsidianBg,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("prompt_input"),
        )

        if (state.selectedPreset.supportsParalinguistics) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ModelPresetRegistry.paralinguisticTags.forEach { tag ->
                    FilterChip(
                        selected = false,
                        onClick = { onInsertTag(tag) },
                        label = { Text(tag, style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = ConsoleSurfaceHigh,
                            labelColor = MarmaladeAmber,
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = false,
                            borderColor = MarmaladeAmber.copy(alpha = 0.4f),
                        ),
                        modifier = Modifier.testTag("tag_chip_$tag"),
                    )
                }
            }
        }
    }
}

@Composable
private fun TtsReferenceAndParamsSection(
    state: VoxStudioUiState,
    onImportAudio: () -> Unit,
    onRecordMic: () -> Unit,
    onResetRef: () -> Unit,
    onExaggerationChange: (Float) -> Unit,
    onCfgChange: (Float) -> Unit,
    onToggleMastering: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Zero-Shot Reference Voice Clip Strip
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(ObsidianBg, RoundedCornerShape(8.dp))
                .border(1.dp, ConsoleBorder, RoundedCornerShape(8.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.ref_voice_section),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                )
                val ref = state.referenceClip
                if (ref != null && !ref.isDefaultFallback) {
                    IconButton(
                        onClick = onResetRef,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.ref_clear_content_desc),
                            tint = TextMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onImportAudio,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, ConsoleBorderBright),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("import_ref_button"),
                ) {
                    Icon(Icons.Filled.AudioFile, contentDescription = null, modifier = Modifier.size(16.dp), tint = NeonCyan)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.ref_upload_btn), style = MaterialTheme.typography.labelMedium)
                }

                OutlinedButton(
                    onClick = onRecordMic,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(
                        1.dp,
                        if (state.isRecordingMic) TelemetryCritical else MarmaladeAmber.copy(alpha = 0.6f),
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = if (state.isRecordingMic) TelemetryCritical else MarmaladeAmber,
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("record_mic_button"),
                ) {
                    Icon(
                        imageVector = if (state.isRecordingMic) Icons.Filled.Stop else Icons.Filled.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(if (state.isRecordingMic) R.string.ref_stop_record_btn else R.string.ref_record_btn),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }

            if (state.isRecordingMic) {
                LinearProgressIndicator(
                    progress = { (state.micRmsLevel * 3.5f).coerceIn(0.05f, 1f) },
                    color = TelemetryCritical,
                    trackColor = ConsoleSurfaceHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                )
            } else {
                val clip = state.referenceClip
                Text(
                    text = if (clip == null || clip.isDefaultFallback) {
                        stringResource(R.string.ref_default_label)
                    } else {
                        "${clip.displayName} • %.1fs • 24 kHz Mono RIFF WAV".format(clip.durationSec)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (clip?.isDefaultFallback == false) NeonCyan else TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Compact Exaggeration (0.70) & Pace/CFG (0.50) Sliders
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(stringResource(R.string.slider_exaggeration), style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                    Text("%.2f".format(state.exaggeration), style = MaterialTheme.typography.labelSmall, color = MarmaladeAmber)
                }
                Slider(
                    value = state.exaggeration,
                    onValueChange = onExaggerationChange,
                    valueRange = 0.20f..1.40f,
                    colors = SliderDefaults.colors(
                        thumbColor = MarmaladeAmber,
                        activeTrackColor = MarmaladeAmber,
                        inactiveTrackColor = ConsoleSurfaceHigh,
                    ),
                    modifier = Modifier.testTag("exaggeration_slider"),
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(stringResource(R.string.slider_pace_cfg), style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                    Text("%.2f".format(state.cfgWeight), style = MaterialTheme.typography.labelSmall, color = NeonCyan)
                }
                Slider(
                    value = state.cfgWeight,
                    onValueChange = onCfgChange,
                    valueRange = 0.15f..1.00f,
                    colors = SliderDefaults.colors(
                        thumbColor = NeonCyan,
                        activeTrackColor = NeonCyan,
                        inactiveTrackColor = ConsoleSurfaceHigh,
                    ),
                    modifier = Modifier.testTag("cfg_slider"),
                )
            }
        }

        // Studio Warmth Mastering Toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ObsidianBg, RoundedCornerShape(8.dp))
                .border(1.dp, ConsoleBorder, RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.mastering_toggle_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = TextPrimary,
                )
                Text(
                    text = stringResource(R.string.mastering_toggle_subtitle),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted,
                )
            }
            Switch(
                checked = state.studioMasteringEnabled,
                onCheckedChange = onToggleMastering,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = ObsidianBg,
                    checkedTrackColor = MarmaladeAmber,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = ConsoleSurfaceHigh,
                ),
                modifier = Modifier.testTag("mastering_toggle"),
            )
        }
    }
}

@Composable
private fun NpuParamsSection(
    temperature: Float,
    maxTokens: Int,
    onTemperatureChange: (Float) -> Unit,
    onMaxTokensChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(stringResource(R.string.slider_temperature), style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                Text("%.2f".format(temperature), style = MaterialTheme.typography.labelSmall, color = NeonCyan)
            }
            Slider(
                value = temperature,
                onValueChange = onTemperatureChange,
                valueRange = 0.10f..1.30f,
                colors = SliderDefaults.colors(
                    thumbColor = NeonCyan,
                    activeTrackColor = NeonCyan,
                    inactiveTrackColor = ConsoleSurfaceHigh,
                ),
                modifier = Modifier.testTag("npu_temperature_slider"),
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(stringResource(R.string.slider_max_tokens), style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                Text("$maxTokens", style = MaterialTheme.typography.labelSmall, color = MarmaladeAmber)
            }
            Slider(
                value = maxTokens.toFloat(),
                onValueChange = { onMaxTokensChange(it.toInt()) },
                valueRange = 64f..1024f,
                steps = 14,
                colors = SliderDefaults.colors(
                    thumbColor = MarmaladeAmber,
                    activeTrackColor = MarmaladeAmber,
                    inactiveTrackColor = ConsoleSurfaceHigh,
                ),
                modifier = Modifier.testTag("npu_max_tokens_slider"),
            )
        }
    }
}

@Composable
private fun PrimaryExecutionButton(
    state: VoxStudioUiState,
    onClick: () -> Unit,
) {
    val isTts = state.effectiveMode == EngineMode.TTS_ONNX
    val isLoadedForCurrent = state.loadedHandle?.presetId == state.selectedPreset.id

    val containerColor = when {
        state.isBusy -> TelemetryCritical
        isTts -> MarmaladeAmber
        else -> NeonCyan
    }
    val contentColor = if (state.isBusy) TextPrimary else ObsidianBg

    val labelRes = when {
        state.isBusy -> R.string.action_stop
        isTts && isLoadedForCurrent -> R.string.action_synthesize
        isTts -> R.string.action_load_and_synthesize
        isLoadedForCurrent -> R.string.action_run_silicon
        else -> R.string.action_load_and_run
    }

    Button(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
        contentPadding = PaddingValues(vertical = 14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag("primary_action_button"),
    ) {
        Icon(
            imageVector = when {
                state.isBusy -> Icons.Filled.Stop
                isTts -> Icons.Filled.PlayArrow
                else -> Icons.Filled.Memory
            },
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
        )
    }
}
