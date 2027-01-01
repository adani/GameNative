package app.gamenative.ui.component.dialog

import android.view.InputDevice
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.gamenative.R
import app.gamenative.api.AiAgentModels
import app.gamenative.api.AiServerConfig
import app.gamenative.ui.component.NoExtractOutlinedTextField
import app.gamenative.ui.component.RingButton
import app.gamenative.ui.component.RingTextButton
import app.gamenative.ui.component.dialog.state.DebugReportDialogState
import app.gamenative.ui.component.dialog.state.DebugReportOutcome
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.ThemedDialogSurface
import app.gamenative.utils.DebugRunParams

private val OPTIMIZE_GOALS = listOf("performance", "frame_pacing", "battery", "thermals", "quality")

private val FIX_SYMPTOM_ORDER = listOf(
    "crash_on_start",
    "crash_ingame",
    "black_screen",
    "hang",
    "graphics_glitch",
    "no_audio",
    "controller",
    "launcher",
    "stutter",
    "low_fps",
    "online",
)

private val INTENT_LABELS = listOf(
    AiAgentModels.INTENT_FIX to R.string.debug_report_intent_fix,
    AiAgentModels.INTENT_OPTIMIZE to R.string.debug_report_intent_optimize,
    AiAgentModels.INTENT_DIAGNOSE to R.string.debug_report_intent_diagnose,
)

private fun symptomLabelRes(symptom: String): Int = when (symptom) {
    "crash_on_start" -> R.string.debug_report_symptom_crash_on_start
    "crash_ingame" -> R.string.debug_report_symptom_crash_ingame
    "black_screen" -> R.string.debug_report_symptom_black_screen
    "hang" -> R.string.debug_report_symptom_hang
    "graphics_glitch" -> R.string.debug_report_symptom_graphics_glitch
    "no_audio" -> R.string.debug_report_symptom_no_audio
    "controller" -> R.string.debug_report_symptom_controller
    "launcher" -> R.string.debug_report_symptom_launcher
    "stutter" -> R.string.debug_report_symptom_stutter
    "low_fps" -> R.string.debug_report_symptom_low_fps
    "online" -> R.string.debug_report_symptom_online
    else -> R.string.debug_report_intent_fix
}

private fun goalLabelRes(goal: String): Int = when (goal) {
    "stability" -> R.string.debug_report_goal_stability
    "performance" -> R.string.debug_report_goal_performance
    "frame_pacing" -> R.string.debug_report_goal_frame_pacing
    "battery" -> R.string.debug_report_goal_battery
    "thermals" -> R.string.debug_report_goal_thermals
    "quality" -> R.string.debug_report_goal_quality
    else -> R.string.debug_report_goal_performance
}

internal fun diagnosticPartLabelRes(part: String): Int? = when (part) {
    DebugRunParams.ATTACH_LOG -> R.string.debug_report_part_log
    DebugRunParams.ATTACH_CONTAINER_LOG -> R.string.debug_report_part_container_log
    DebugRunParams.ATTACH_GAME_LOG -> R.string.debug_report_part_game_log
    DebugRunParams.ATTACH_DXVK_LOG -> R.string.debug_report_part_dxvk_log
    DebugRunParams.ATTACH_PERF -> R.string.debug_report_part_perf
    DebugRunParams.ATTACH_CPU, DebugRunParams.ATTACH_CPU_PROFILE -> R.string.debug_report_part_cpu_profile
    DebugRunParams.ATTACH_LOGCAT -> R.string.debug_report_part_logcat
    AiAgentModels.DiagnosticAttachmentKind.EXIT_TRACE.partName -> R.string.debug_report_part_exit_trace
    DebugRunParams.ATTACH_WRAPPER_DIAG -> R.string.support_suggestion_run_wrapper_diag
    else -> null
}

/** Kept for compatibility; local-first BYO AI Help always routes reports through the configured server. */
fun debugReportUsesApp(
    appChatEnabled: Boolean,
    accountSignedIn: Boolean,
    hasDiscordToken: Boolean,
    useDiscord: Boolean,
): Boolean = true

@OptIn(ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
fun DebugReportDialog(
    state: DebugReportDialogState,
    serverLabel: String?,
    sendProgress: Float?,
    onStateChange: (DebugReportDialogState) -> Unit,
    onSend: () -> Unit,
    onShare: () -> Unit,
    onConfigureServer: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (state.visible) {
        val inputModeManager = LocalInputModeManager.current
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(
                dismissOnBackPress = state.phase != DebugReportDialogState.PHASE_SENDING,
                dismissOnClickOutside = state.phase != DebugReportDialogState.PHASE_SENDING,
                decorFitsSystemWindows = false,
            ),
        ) {
            ThemedDialogSurface(
                modifier = Modifier
                    .imePadding()
                    .fillMaxWidth()
                    .wrapContentHeight(),
                shape = RoundedCornerShape(20.dp),
                color = PluviaTheme.colors.surfaceElevated,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val titleRes = if (state.isFollowUp) R.string.support_run_check_title else R.string.debug_report_title
                    when (state.phase) {
                        DebugReportDialogState.PHASE_SENDING -> {
                            Text(
                                text = stringResource(titleRes),
                                style = MaterialTheme.typography.headlineSmall,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(bottom = 16.dp),
                            )
                            if (sendProgress != null && sendProgress > 0f) {
                                LinearProgressIndicator(
                                    progress = { sendProgress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 16.dp),
                                    color = PluviaTheme.progressColor,
                                    trackColor = PluviaTheme.sliderTrackColor(ProgressIndicatorDefaults.linearTrackColor),
                                )
                            } else {
                                CircularProgressIndicator(modifier = Modifier.padding(bottom = 16.dp), color = PluviaTheme.progressColor)
                            }
                            Text(
                                text = stringResource(R.string.debug_report_sending),
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                            )
                        }

                        DebugReportDialogState.PHASE_NO_LOG -> {
                            Text(
                                text = stringResource(titleRes),
                                style = MaterialTheme.typography.headlineSmall,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(bottom = 16.dp),
                            )
                            Text(
                                text = stringResource(R.string.debug_report_no_log),
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(bottom = 16.dp),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                RingTextButton(onClick = onDismiss) {
                                    Text(stringResource(R.string.close))
                                }
                            }
                        }

                        DebugReportDialogState.PHASE_ERROR -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f, fill = false)
                                    .verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = stringResource(R.string.debug_report_failed_title),
                                    style = MaterialTheme.typography.headlineSmall,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(bottom = 16.dp),
                                )
                                Text(
                                    text = stringResource(R.string.debug_report_failed_message),
                                    style = MaterialTheme.typography.bodyMedium,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(bottom = 16.dp),
                                )
                                RingTextButton(
                                    onClick = onShare,
                                    modifier = Modifier.padding(bottom = 16.dp),
                                ) {
                                    Text(stringResource(R.string.debug_report_share_instead))
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                RingTextButton(onClick = onDismiss) {
                                    Text(stringResource(R.string.debug_report_dont_send))
                                }
                                RingButton(
                                    onClick = onSend,
                                    modifier = Modifier.padding(start = 8.dp),
                                ) {
                                    Text(stringResource(R.string.debug_report_retry))
                                }
                            }
                        }

                        else -> {
                            val canSend = !state.preparing
                            val sendFocusRequester = remember { FocusRequester() }
                            val openedByTouch = remember { inputModeManager.inputMode == InputMode.Touch }
                            var padFocusedSend by remember { mutableStateOf(false) }
                            LaunchedEffect(canSend) {
                                if (openedByTouch || !canSend || padFocusedSend) return@LaunchedEffect
                                padFocusedSend = true
                                runCatching { sendFocusRequester.requestFocus() }
                            }
                            var padKeyboardOpen by remember { mutableStateOf(false) }
                            var focusSendAfterPadKeyboard by remember { mutableStateOf<Boolean?>(null) }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f, fill = false)
                                    .verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = stringResource(titleRes),
                                    style = MaterialTheme.typography.headlineSmall,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(bottom = 16.dp),
                                )

                                Text(
                                    text = stringResource(
                                        R.string.debug_report_summary,
                                        state.gameName,
                                        state.deviceName,
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier
                                        .align(Alignment.Start)
                                        .padding(bottom = 8.dp),
                                )

                                if (serverLabel != null) {
                                    Text(
                                        text = stringResource(R.string.debug_report_server_target, serverLabel),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = PluviaTheme.colors.textMuted,
                                        modifier = Modifier
                                            .align(Alignment.Start)
                                            .padding(bottom = if (state.preparing) 8.dp else 16.dp),
                                    )
                                } else {
                                    Text(
                                        text = stringResource(
                                            if (AiServerConfig.devOptionsAllowed()) {
                                                R.string.debug_report_server_not_configured
                                            } else {
                                                R.string.debug_report_server_not_configured_release
                                            },
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = PluviaTheme.colors.accentWarning,
                                        modifier = Modifier
                                            .align(Alignment.Start)
                                            .padding(bottom = 8.dp),
                                    )
                                    RingTextButton(
                                        onClick = onConfigureServer,
                                        modifier = Modifier.align(Alignment.Start).padding(bottom = 8.dp),
                                    ) {
                                        Text(stringResource(R.string.debug_report_configure_server))
                                    }
                                }

                                if (state.preparing) {
                                    Row(
                                        modifier = Modifier
                                            .align(Alignment.Start)
                                            .padding(bottom = 16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = PluviaTheme.progressColor,
                                        )
                                        Text(
                                            text = stringResource(R.string.debug_report_preparing),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = PluviaTheme.colors.textMuted,
                                            modifier = Modifier.padding(start = 8.dp),
                                        )
                                    }
                                }

                                Text(
                                    text = stringResource(R.string.debug_report_experience_prompt),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = PluviaTheme.colors.textMuted,
                                    modifier = Modifier
                                        .align(Alignment.Start)
                                        .padding(bottom = 12.dp),
                                )

                                val chipColors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = PluviaTheme.colors.accentPurple.copy(alpha = 0.22f),
                                    selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                                )

                                if (state.isFollowUp) {
                                    Text(
                                        text = stringResource(R.string.debug_report_outcome_label),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = PluviaTheme.colors.textMuted,
                                        modifier = Modifier
                                            .align(Alignment.Start)
                                            .padding(bottom = 4.dp),
                                    )
                                    FlowRow(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(bottom = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        listOf(
                                            DebugReportOutcome.WORKED to R.string.support_outcome_worked,
                                            DebugReportOutcome.BROKEN to R.string.support_outcome_broken,
                                        ).forEach { (option, labelRes) ->
                                            val selected = state.outcome == option
                                            FilterChip(
                                                selected = selected,
                                                onClick = {
                                                    val nextOutcome = if (selected) DebugReportOutcome.NONE else option
                                                    onStateChange(state.copy(outcome = nextOutcome))
                                                },
                                                label = { Text(stringResource(labelRes)) },
                                                colors = chipColors,
                                            )
                                        }
                                    }
                                } else {
                                    Text(
                                        text = stringResource(R.string.debug_report_intent_label),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = PluviaTheme.colors.textMuted,
                                        modifier = Modifier
                                            .align(Alignment.Start)
                                            .padding(bottom = 4.dp),
                                    )
                                    FlowRow(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(bottom = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        INTENT_LABELS.forEach { (intentValue, labelRes) ->
                                            FilterChip(
                                                selected = state.intent == intentValue,
                                                onClick = {
                                                    val next = when (intentValue) {
                                                        AiAgentModels.INTENT_FIX -> state.copy(
                                                            intent = AiAgentModels.INTENT_FIX,
                                                            goals = listOf("stability"),
                                                        )
                                                        AiAgentModels.INTENT_OPTIMIZE -> state.copy(
                                                            intent = AiAgentModels.INTENT_OPTIMIZE,
                                                            goals = listOf("performance"),
                                                            symptoms = emptyList(),
                                                        )
                                                        else -> state.copy(
                                                            intent = AiAgentModels.INTENT_DIAGNOSE,
                                                            goals = emptyList(),
                                                            symptoms = emptyList(),
                                                        )
                                                    }
                                                    onStateChange(next)
                                                },
                                                label = { Text(stringResource(labelRes)) },
                                                colors = chipColors,
                                            )
                                        }
                                    }

                                    if (state.intent == AiAgentModels.INTENT_FIX) {
                                        Text(
                                            text = stringResource(R.string.debug_report_symptoms_label),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = PluviaTheme.colors.textMuted,
                                            modifier = Modifier
                                                .align(Alignment.Start)
                                                .padding(bottom = 4.dp),
                                        )
                                        FlowRow(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(bottom = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            FIX_SYMPTOM_ORDER.forEach { symptom ->
                                                val selected = symptom in state.symptoms
                                                FilterChip(
                                                    selected = selected,
                                                    onClick = {
                                                        val updated = if (selected) state.symptoms - symptom else state.symptoms + symptom
                                                        onStateChange(state.copy(symptoms = updated))
                                                    },
                                                    label = { Text(stringResource(symptomLabelRes(symptom))) },
                                                    colors = chipColors,
                                                )
                                            }
                                        }
                                    } else if (state.intent == AiAgentModels.INTENT_OPTIMIZE) {
                                        Text(
                                            text = stringResource(R.string.debug_report_goals_label),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = PluviaTheme.colors.textMuted,
                                            modifier = Modifier
                                                .align(Alignment.Start)
                                                .padding(bottom = 4.dp),
                                        )
                                        FlowRow(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(bottom = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            OPTIMIZE_GOALS.forEach { goal ->
                                                val selected = goal in state.goals
                                                FilterChip(
                                                    selected = selected,
                                                    onClick = {
                                                        val updated = if (selected) state.goals - goal else state.goals + goal
                                                        onStateChange(state.copy(goals = updated))
                                                    },
                                                    label = { Text(stringResource(goalLabelRes(goal))) },
                                                    colors = chipColors,
                                                )
                                            }
                                        }
                                    }
                                }

                                if (state.attachedParts.isNotEmpty()) {
                                    val attachedLabels = state.attachedParts
                                        .mapNotNull { part -> diagnosticPartLabelRes(part)?.let { stringResource(it) } ?: part.takeIf { it.isNotBlank() } }
                                        .distinct()
                                    if (attachedLabels.isNotEmpty()) {
                                        Text(
                                            text = stringResource(R.string.debug_report_attached_summary, attachedLabels.joinToString(", ")),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = PluviaTheme.colors.textMuted,
                                            modifier = Modifier
                                                .align(Alignment.Start)
                                                .padding(bottom = 8.dp),
                                        )
                                    }
                                }

                                val issueFocusRequester = remember { FocusRequester() }
                                val focusManager = LocalFocusManager.current
                                val imeVisible = WindowInsets.isImeVisible
                                val keyboard = LocalSoftwareKeyboardController.current
                                LaunchedEffect(Unit) { if (openedByTouch) runCatching { issueFocusRequester.requestFocus() } }

                                val leaveField: (KeyEvent) -> Boolean = handler@{ event ->
                                    val sources = event.nativeKeyEvent.device?.sources ?: 0
                                    val fromPad = sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
                                        sources and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
                                    if (imeVisible && !fromPad) return@handler false
                                    if (fromPad && (event.key == Key.ButtonA || event.key == Key.DirectionCenter)) {
                                        if (event.type == KeyEventType.KeyDown) {
                                            keyboard?.hide()
                                            padKeyboardOpen = true
                                        }
                                        return@handler true
                                    }
                                    val direction = when (event.key) {
                                        Key.DirectionUp -> FocusDirection.Up
                                        Key.DirectionDown -> FocusDirection.Down
                                        Key.ButtonB -> if (imeVisible) null else return@handler false
                                        else -> return@handler false
                                    }
                                    if (event.type == KeyEventType.KeyDown) {
                                        if (direction != null) focusManager.moveFocus(direction)
                                        if (fromPad) keyboard?.hide()
                                    }
                                    true
                                }

                                NoExtractOutlinedTextField(
                                    value = state.issueText,
                                    onValueChange = { onStateChange(state.copy(issueText = it)) },
                                    label = { Text(stringResource(R.string.debug_report_describe_issue)) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 100.dp)
                                        .padding(bottom = 16.dp)
                                        .focusRequester(issueFocusRequester)
                                        .onPreInterceptKeyBeforeSoftKeyboard(leaveField)
                                        .onPreviewKeyEvent(leaveField),
                                    maxLines = 5,
                                )

                                if (padKeyboardOpen) {
                                    ScOnScreenKeyboardDialog(
                                        label = stringResource(R.string.debug_report_describe_issue),
                                        initial = state.issueText,
                                        onCancel = {
                                            padKeyboardOpen = false
                                            focusSendAfterPadKeyboard = canSend
                                        },
                                        onDone = { text ->
                                            onStateChange(state.copy(issueText = text))
                                            padKeyboardOpen = false
                                            focusSendAfterPadKeyboard = canSend
                                        },
                                    )
                                }

                                val windowFocused = LocalWindowInfo.current.isWindowFocused
                                LaunchedEffect(focusSendAfterPadKeyboard, windowFocused, canSend) {
                                    val toSend = focusSendAfterPadKeyboard ?: return@LaunchedEffect
                                    if (!windowFocused || (toSend && !canSend)) return@LaunchedEffect
                                    if (toSend) runCatching { sendFocusRequester.requestFocus() }
                                    keyboard?.hide()
                                    focusSendAfterPadKeyboard = null
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RingTextButton(onClick = onDismiss) {
                                    Text(stringResource(R.string.debug_report_dont_send))
                                }
                                RingButton(
                                    onClick = if (serverLabel != null) onSend else onConfigureServer,
                                    modifier = Modifier
                                        .padding(start = 8.dp)
                                        .focusRequester(sendFocusRequester),
                                    enabled = canSend,
                                ) {
                                    Text(
                                        stringResource(
                                            if (serverLabel != null) R.string.debug_report_send else R.string.debug_report_configure_server,
                                        ),
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RingTextButton(
                                    onClick = onShare,
                                    enabled = !state.preparing,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                ) {
                                    Text(
                                        stringResource(R.string.debug_report_share_instead),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
