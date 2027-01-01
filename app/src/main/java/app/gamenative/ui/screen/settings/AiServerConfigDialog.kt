package app.gamenative.ui.screen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.api.AiServerConfig
import app.gamenative.api.ApiResult
import app.gamenative.ui.component.NoExtractOutlinedTextField
import app.gamenative.ui.component.RingButton
import app.gamenative.ui.component.RingTextButton
import app.gamenative.ui.component.ThemedOutlinedButton
import app.gamenative.ui.component.dialog.dialogScrollKeys
import app.gamenative.ui.component.focusOnOpen
import app.gamenative.ui.screen.support.LocalSupportRepository
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.ThemedDialogSurface
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal data class AiServerDraft(
    val baseUrl: String,
    val apiKey: String,
    val useBuiltInMock: Boolean,
)

internal sealed interface AiServerSaveState {
    data object Idle : AiServerSaveState
    data class InvalidUrl(val message: String) : AiServerSaveState
    data class Verifying(val draft: AiServerDraft) : AiServerSaveState
    data class VerificationFailed(val draft: AiServerDraft, val message: String) : AiServerSaveState
}

@Composable
fun AiServerConfigDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onSaved: () -> Unit = {},
) {
    if (!visible) return

    Dialog(onDismissRequest = onDismiss) {
        AiServerConfigDialogContent(
            onDismiss = onDismiss,
            onSaved = onSaved,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiServerConfigDialogContent(
    onDismiss: () -> Unit,
    onSaved: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val devOptionsAllowed = AiServerConfig.devOptionsAllowed()
    var baseUrlInput by remember { mutableStateOf(PrefManager.aiServerBaseUrl) }
    var apiKeyInput by remember { mutableStateOf(runCatching { PrefManager.aiServerApiKey }.getOrDefault("")) }
    var useMock by remember {
        mutableStateOf(if (devOptionsAllowed) PrefManager.aiUseBuiltInMock else false)
    }
    var saveState by remember { mutableStateOf<AiServerSaveState>(AiServerSaveState.Idle) }
    var verifyJob by remember { mutableStateOf<Job?>(null) }

    val invalidUrlMessage = stringResource(R.string.settings_ai_server_url_invalid)
    val unhealthyMessage = stringResource(R.string.settings_ai_server_test_unhealthy)
    val testFailedFormat = stringResource(R.string.settings_ai_server_test_failed)

    val effectiveUseMock = devOptionsAllowed && useMock
    val isVerifying = saveState is AiServerSaveState.Verifying

    val persistDraft: (AiServerDraft) -> Unit = { draft ->
        PrefManager.aiUseBuiltInMock = draft.useBuiltInMock
        PrefManager.aiServerBaseUrl = draft.baseUrl
        PrefManager.aiServerApiKey = draft.apiKey
    }

    val dismissDialog: () -> Unit = {
        verifyJob?.cancel()
        verifyJob = null
        onDismiss()
    }

    DisposableEffect(Unit) {
        onDispose {
            verifyJob?.cancel()
            verifyJob = null
        }
    }

    ThemedDialogSurface(
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentHeight(),
        shape = RoundedCornerShape(20.dp),
        color = PluviaTheme.colors.surfaceElevated,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
            val scrollState = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp)
                    .dialogScrollKeys(scrollState),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(scrollState),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_ai_server_configure_dialog_title),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )

                    if (devOptionsAllowed) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = stringResource(R.string.settings_ai_server_mock_title),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = stringResource(R.string.settings_ai_server_mock_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = PluviaTheme.colors.textMuted,
                                )
                            }
                            Switch(
                                checked = useMock,
                                enabled = !isVerifying,
                                onCheckedChange = {
                                    useMock = it
                                    saveState = AiServerSaveState.Idle
                                },
                            )
                        }
                    }

                    val invalidUrlState = saveState as? AiServerSaveState.InvalidUrl
                    NoExtractOutlinedTextField(
                        value = baseUrlInput,
                        onValueChange = {
                            baseUrlInput = it
                            saveState = AiServerSaveState.Idle
                        },
                        enabled = !effectiveUseMock && !isVerifying,
                        singleLine = true,
                        label = { Text(stringResource(R.string.settings_ai_server_url_title)) },
                        placeholder = {
                            Text(
                                stringResource(
                                    if (devOptionsAllowed) {
                                        R.string.settings_ai_server_url_placeholder
                                    } else {
                                        R.string.settings_ai_server_url_placeholder_release
                                    },
                                ),
                            )
                        },
                        isError = invalidUrlState != null,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (invalidUrlState != null) {
                        Text(
                            text = invalidUrlState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = PluviaTheme.colors.accentDanger,
                        )
                    }

                    if (devOptionsAllowed && !effectiveUseMock) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThemedOutlinedButton(
                                enabled = !isVerifying,
                                onClick = {
                                    baseUrlInput = AiServerConfig.EMULATOR_DEFAULT_URL
                                    saveState = AiServerSaveState.Idle
                                },
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(stringResource(R.string.settings_ai_server_emulator_preset))
                            }
                        }
                    }

                    NoExtractOutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = {
                            apiKeyInput = it
                            saveState = AiServerSaveState.Idle
                        },
                        enabled = !effectiveUseMock && !isVerifying,
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text(stringResource(R.string.settings_ai_server_api_key_title)) },
                        placeholder = { Text(stringResource(R.string.settings_ai_server_api_key_hint)) },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    val failedState = saveState as? AiServerSaveState.VerificationFailed
                    if (failedState != null) {
                        Text(
                            text = failedState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = PluviaTheme.colors.accentDanger,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RingTextButton(onClick = dismissDialog) {
                        Text(stringResource(R.string.cancel))
                    }
                    val failedState = saveState as? AiServerSaveState.VerificationFailed
                    if (failedState != null) {
                        ThemedOutlinedButton(
                            shape = RoundedCornerShape(12.dp),
                            onClick = {
                                persistDraft(failedState.draft)
                                onSaved()
                                onDismiss()
                            },
                        ) {
                            Text(stringResource(R.string.settings_ai_server_save_anyway))
                        }
                    }
                    RingButton(
                        modifier = Modifier.focusOnOpen(),
                        enabled = !isVerifying,
                        onClick = {
                            if (isVerifying) return@RingButton
                            val trimmedUrl = baseUrlInput.trim()
                            val trimmedApiKey = apiKeyInput.trim()
                            if (!effectiveUseMock && trimmedUrl.isEmpty()) {
                                persistDraft(AiServerDraft("", trimmedApiKey, false))
                                onSaved()
                                onDismiss()
                                return@RingButton
                            }
                            val normalizedUrl = if (effectiveUseMock) {
                                AiServerConfig.normalizeBaseUrl(trimmedUrl).orEmpty()
                            } else {
                                AiServerConfig.normalizeBaseUrl(trimmedUrl) ?: run {
                                    saveState = AiServerSaveState.InvalidUrl(invalidUrlMessage)
                                    return@RingButton
                                }
                            }
                            val draft = AiServerDraft(
                                baseUrl = normalizedUrl,
                                apiKey = trimmedApiKey,
                                useBuiltInMock = effectiveUseMock,
                            )
                            saveState = AiServerSaveState.Verifying(draft)
                            verifyJob?.cancel()
                            lateinit var job: Job
                            job = scope.launch(start = CoroutineStart.LAZY) {
                                val result = LocalSupportRepository.testConnection(
                                    baseUrlOverride = if (draft.useBuiltInMock) null else draft.baseUrl.ifEmpty { null },
                                    apiKeyOverride = draft.apiKey,
                                    useBuiltInMock = draft.useBuiltInMock,
                                )
                                if (!isActive || verifyJob !== job) return@launch
                                verifyJob = null
                                when (result) {
                                    is ApiResult.Success -> {
                                        if (result.data.ok) {
                                            persistDraft(draft)
                                            onSaved()
                                            onDismiss()
                                        } else {
                                            saveState = AiServerSaveState.VerificationFailed(
                                                draft,
                                                String.format(testFailedFormat, unhealthyMessage),
                                            )
                                        }
                                    }
                                    is ApiResult.HttpError -> {
                                        saveState = AiServerSaveState.VerificationFailed(
                                            draft,
                                            String.format(testFailedFormat, "HTTP ${result.code} ${result.message}".trim()),
                                        )
                                    }
                                    is ApiResult.NetworkError -> {
                                        saveState = AiServerSaveState.VerificationFailed(
                                            draft,
                                            String.format(
                                                testFailedFormat,
                                                result.exception.message ?: result.exception.javaClass.simpleName,
                                            ),
                                        )
                                    }
                                }
                            }
                            verifyJob = job
                            job.start()
                        },
                    ) {
                        if (isVerifying) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = LocalContentColor.current,
                            )
                            Spacer(modifier = Modifier.size(8.dp))
                            Text(stringResource(R.string.settings_ai_server_verifying))
                        } else {
                            Text(stringResource(R.string.settings_ai_server_save))
                        }
                    }
                }
            }
        }
}
