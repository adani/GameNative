package app.gamenative.ui.screen.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.api.AiServerConfig
import app.gamenative.api.ApiResult
import app.gamenative.ui.component.settings.SettingsMenuLink
import app.gamenative.ui.component.settings.SettingsSwitch
import app.gamenative.ui.screen.support.LocalSupportRepository
import app.gamenative.ui.theme.settingsTileColors
import app.gamenative.ui.theme.settingsTileColorsAlt
import app.gamenative.ui.util.SnackbarManager
import com.alorma.compose.settings.ui.SettingsGroup
import kotlinx.coroutines.launch

@Composable
fun SettingsGroupAiServer() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val configuredUrl by PrefManager.aiServerBaseUrlState
    val apiKeyPresent by PrefManager.aiServerApiKeyPresent
    val useMock by PrefManager.aiUseBuiltInMockState
    var showConfigDialog by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }

    AiServerConfigDialog(
        visible = showConfigDialog,
        onDismiss = { showConfigDialog = false },
    )

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(stringResource(R.string.settings_ai_server_clear_chats_title)) },
            text = { Text(stringResource(R.string.settings_ai_server_clear_chats_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        scope.launch {
                            LocalSupportRepository.init(context)
                            LocalSupportRepository.clearAllConversations()
                            SnackbarManager.show(context.getString(R.string.settings_ai_server_clear_chats_title))
                        }
                    },
                ) {
                    Text(stringResource(R.string.ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    SettingsGroup {
        SettingsMenuLink(
            colors = settingsTileColors(),
            title = { Text(stringResource(R.string.settings_ai_server_url_title)) },
            subtitle = {
                Text(
                    configuredUrl.ifBlank {
                        AiServerConfig.effectiveBaseUrl() ?: stringResource(R.string.settings_ai_server_url_not_set)
                    },
                )
            },
            icon = { Icon(Icons.Default.SmartToy, contentDescription = null) },
            onClick = { showConfigDialog = true },
        )

        SettingsMenuLink(
            colors = settingsTileColors(),
            title = { Text(stringResource(R.string.settings_ai_server_api_key_title)) },
            subtitle = {
                Text(
                    if (apiKeyPresent) {
                        "••••••••"
                    } else {
                        stringResource(R.string.settings_ai_server_api_key_hint)
                    },
                )
            },
            icon = { Icon(Icons.Default.Key, contentDescription = null) },
            onClick = { showConfigDialog = true },
        )

        SettingsSwitch(
            colors = settingsTileColorsAlt(),
            state = useMock,
            title = { Text(stringResource(R.string.settings_ai_server_mock_title)) },
            subtitle = { Text(stringResource(R.string.settings_ai_server_mock_subtitle)) },
            onCheckedChange = { PrefManager.aiUseBuiltInMock = it },
        )

        SettingsMenuLink(
            colors = settingsTileColors(),
            enabled = !testing,
            title = { Text(stringResource(R.string.settings_ai_server_test_title)) },
            subtitle = { Text(stringResource(R.string.settings_ai_server_test_subtitle)) },
            icon = { Icon(Icons.Default.NetworkCheck, contentDescription = null) },
            onClick = {
                testing = true
                scope.launch {
                    val result = LocalSupportRepository.testConnection()
                    testing = false
                    val message = when (result) {
                        is ApiResult.Success -> context.getString(
                            R.string.settings_ai_server_test_ok,
                            result.data.agent ?: result.data.service ?: "OK",
                        )
                        is ApiResult.HttpError -> context.getString(
                            R.string.settings_ai_server_test_failed,
                            "HTTP ${result.code} ${result.message}".trim(),
                        )
                        is ApiResult.NetworkError -> context.getString(
                            R.string.settings_ai_server_test_failed,
                            result.exception.message ?: result.exception.javaClass.simpleName,
                        )
                    }
                    SnackbarManager.show(message)
                }
            },
        )

        SettingsMenuLink(
            colors = settingsTileColors(),
            title = { Text(stringResource(R.string.settings_ai_server_clear_chats_title)) },
            subtitle = { Text(stringResource(R.string.settings_ai_server_clear_chats_subtitle)) },
            icon = { Icon(Icons.Default.DeleteOutline, contentDescription = null) },
            onClick = { showClearConfirm = true },
        )
    }
}
