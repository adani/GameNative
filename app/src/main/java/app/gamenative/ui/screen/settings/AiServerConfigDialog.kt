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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiServerConfigDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onSaved: () -> Unit = {},
) {
    if (!visible) return

    val scope = rememberCoroutineScope()
    var baseUrlInput by remember(visible) { mutableStateOf(PrefManager.aiServerBaseUrl) }
    var apiKeyInput by remember(visible) { mutableStateOf(runCatching { PrefManager.aiServerApiKey }.getOrDefault("")) }
    var useMock by remember(visible) { mutableStateOf(PrefManager.aiUseBuiltInMock) }
    var urlError by remember(visible) { mutableStateOf<String?>(null) }
    var testing by remember(visible) { mutableStateOf(false) }
    var testStatus by remember(visible) { mutableStateOf<Pair<Boolean, String>?>(null) }

    val invalidUrlMessage = stringResource(R.string.settings_ai_server_url_invalid)
    val testOkFormat = stringResource(R.string.settings_ai_server_test_ok)
    val testFailedFormat = stringResource(R.string.settings_ai_server_test_failed)

    LaunchedEffect(useMock, baseUrlInput) {
        urlError = null
        testStatus = null
    }

    Dialog(onDismissRequest = onDismiss) {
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
                        Switch(checked = useMock, onCheckedChange = { useMock = it })
                    }

                    NoExtractOutlinedTextField(
                        value = baseUrlInput,
                        onValueChange = { baseUrlInput = it },
                        enabled = !useMock,
                        singleLine = true,
                        label = { Text(stringResource(R.string.settings_ai_server_url_title)) },
                        placeholder = { Text(stringResource(R.string.settings_ai_server_url_placeholder)) },
                        isError = urlError != null,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (urlError != null) {
                        Text(
                            text = urlError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = PluviaTheme.colors.accentDanger,
                        )
                    }

                    if (!useMock) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThemedOutlinedButton(
                                onClick = { baseUrlInput = AiServerConfig.EMULATOR_DEFAULT_URL },
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(stringResource(R.string.settings_ai_server_emulator_preset))
                            }
                        }
                    }

                    NoExtractOutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        enabled = !useMock,
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text(stringResource(R.string.settings_ai_server_api_key_title)) },
                        placeholder = { Text(stringResource(R.string.settings_ai_server_api_key_hint)) },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ThemedOutlinedButton(
                            enabled = !testing,
                            shape = RoundedCornerShape(12.dp),
                            onClick = {
                                val normalized = if (useMock) {
                                    null
                                } else {
                                    AiServerConfig.normalizeBaseUrl(baseUrlInput)
                                }
                                if (!useMock && normalized == null) {
                                    urlError = invalidUrlMessage
                                    return@ThemedOutlinedButton
                                }
                                testing = true
                                testStatus = null
                                scope.launch {
                                    val result = LocalSupportRepository.testConnection(
                                        baseUrlOverride = normalized,
                                        apiKeyOverride = apiKeyInput,
                                        useBuiltInMock = useMock,
                                    )
                                    testing = false
                                    testStatus = when (result) {
                                        is ApiResult.Success -> {
                                            val label = result.data.agent
                                                ?: result.data.service
                                                ?: "OK"
                                            true to String.format(testOkFormat, label)
                                        }
                                        is ApiResult.HttpError ->
                                            false to String.format(testFailedFormat, "HTTP ${result.code} ${result.message}".trim())
                                        is ApiResult.NetworkError ->
                                            false to String.format(
                                                testFailedFormat,
                                                result.exception.message ?: result.exception.javaClass.simpleName,
                                            )
                                    }
                                }
                            },
                        ) {
                            if (testing) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.size(8.dp))
                            }
                            Text(stringResource(R.string.settings_ai_server_test_title))
                        }
                    }

                    testStatus?.let { (ok, message) ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (ok) PluviaTheme.colors.accentSuccess else PluviaTheme.colors.accentDanger,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    RingTextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.cancel))
                    }
                    RingButton(
                        modifier = Modifier.padding(start = 8.dp).focusOnOpen(),
                        onClick = {
                            val trimmed = baseUrlInput.trim()
                            val normalized = if (trimmed.isEmpty()) "" else AiServerConfig.normalizeBaseUrl(trimmed)
                            if (!useMock && normalized == null) {
                                urlError = invalidUrlMessage
                                return@RingButton
                            }
                            PrefManager.aiUseBuiltInMock = useMock
                            PrefManager.aiServerBaseUrl = normalized.orEmpty()
                            PrefManager.aiServerApiKey = apiKeyInput.trim()
                            onSaved()
                            onDismiss()
                        },
                    ) {
                        Text(stringResource(R.string.settings_ai_server_save))
                    }
                }
            }
        }
    }
}
