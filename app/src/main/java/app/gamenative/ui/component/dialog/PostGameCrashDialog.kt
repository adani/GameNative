package app.gamenative.ui.component.dialog

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.api.AiServerConfig
import app.gamenative.optimize.PostGameMetricsSummary
import app.gamenative.optimize.PostGameMetricsSummary.IssueFlag
import app.gamenative.ui.component.GradientBorderSurface
import app.gamenative.ui.component.HeroBadge
import app.gamenative.ui.component.PremiumDialogButton
import app.gamenative.ui.component.PremiumTextButton
import app.gamenative.ui.component.requestFocusAfterLayout
import app.gamenative.ui.model.FirstGameFollowUp
import app.gamenative.ui.screen.support.PostGameAiHandoff
import app.gamenative.ui.theme.PluviaTheme
import kotlinx.coroutines.launch

data class PostGameCrashOffer(
    val appId: String,
    val gameName: String,
    val trigger: String,
    val summary: PostGameMetricsSummary,
)

/**
 * Post-game crash / early-exit dialog displaying actual session metrics and crash diagnostics,
 * plus a direct button to invoke the configured BYO AI agent to fix the container config.
 */
@Composable
fun PostGameCrashDialog(
    offer: PostGameCrashOffer,
    onStartDebugRun: () -> Unit,
    onOpenSupportConversation: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val primaryFocus = remember { FocusRequester() }
    val configuredUrl by PrefManager.aiServerBaseUrlState
    val useMock by PrefManager.aiUseBuiltInMockState
    val aiServerConfigured = remember(configuredUrl, useMock) {
        !PrefManager.hideAiFeatures && AiServerConfig.isConfigured()
    }
    val aiServerLabel = remember(configuredUrl, useMock) { AiServerConfig.displayLabel() }
    var invokingAi by remember(offer) { mutableStateOf(false) }

    val asked = offer.trigger == FirstGameFollowUp.HELP_TRIGGER
    val title = when {
        asked -> stringResource(R.string.first_game_retry_help, offer.gameName)
        IssueFlag.FROZEN in offer.summary.flags -> stringResource(R.string.postgame_crash_title_frozen, offer.gameName)
        IssueFlag.SUDDEN_CRASH in offer.summary.flags -> stringResource(R.string.postgame_crash_title_sudden, offer.gameName)
        IssueFlag.NO_WINDOW in offer.summary.flags -> stringResource(R.string.postgame_crash_title_no_window, offer.gameName)
        else -> stringResource(R.string.postgame_crash_title_early, offer.gameName)
    }
    val body = when {
        aiServerConfigured -> stringResource(R.string.postgame_crash_body_byo)
        asked -> stringResource(R.string.debug_offer_message_asked, offer.gameName)
        else -> stringResource(R.string.postgame_crash_body_default, offer.gameName)
    }
    val accentColor = when {
        asked -> PluviaTheme.colors.accentCyan
        offer.summary.crashSeverity == PostGameMetricsSummary.Severity.CRITICAL -> PluviaTheme.colors.accentDanger
        else -> PluviaTheme.colors.accentWarning
    }
    val badgeIcon = when {
        asked -> Icons.Filled.BugReport
        offer.summary.crashSeverity == PostGameMetricsSummary.Severity.CRITICAL -> Icons.Filled.ErrorOutline
        else -> Icons.Filled.WarningAmber
    }

    val content: @Composable ColumnScope.() -> Unit = {
        HeroBadge(icon = badgeIcon, accent = accentColor)
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall.copy(
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
            ),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = PluviaTheme.colors.textMuted,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (offer.summary.hasAnyStats) {
            PostGameMetricsSection(
                summary = offer.summary,
                modifier = Modifier.padding(top = 14.dp),
            )
        }
    }

    val actions: @Composable ColumnScope.() -> Unit = {
        if (aiServerConfigured) {
            PremiumDialogButton(
                text = stringResource(if (invokingAi) R.string.postgame_ai_sending else R.string.postgame_ai_fix_button),
                subtitle = aiServerLabel?.let { stringResource(R.string.postgame_ai_subtitle, it) },
                enabled = !invokingAi,
                onClick = {
                    if (invokingAi) return@PremiumDialogButton
                    invokingAi = true
                    scope.launch {
                        val outcome = PostGameAiHandoff.invoke(
                            context = context,
                            appId = offer.appId,
                            gameName = offer.gameName,
                            summary = offer.summary,
                            mode = PostGameAiHandoff.Mode.FIX_CRASH,
                        )
                        invokingAi = false
                        if (outcome is PostGameAiHandoff.Outcome.Started) {
                            onOpenSupportConversation(outcome.conversationId)
                        }
                    }
                },
                modifier = Modifier.focusRequester(primaryFocus),
            )
            Spacer(modifier = Modifier.height(8.dp))
            PremiumDialogButton(
                text = stringResource(R.string.debug_offer_confirm),
                enabled = !invokingAi,
                onClick = onStartDebugRun,
                primary = false,
            )
            Spacer(modifier = Modifier.height(4.dp))
            PremiumTextButton(
                text = stringResource(R.string.close),
                enabled = !invokingAi,
                onClick = onDismiss,
            )
        } else {
            PremiumDialogButton(
                text = stringResource(R.string.debug_offer_confirm),
                onClick = onStartDebugRun,
                modifier = Modifier.focusRequester(primaryFocus),
            )
            Spacer(modifier = Modifier.height(8.dp))
            PremiumDialogButton(
                text = stringResource(R.string.close),
                onClick = onDismiss,
                primary = false,
            )
        }
    }

    Dialog(
        onDismissRequest = { if (!invokingAi) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = !landscape),
    ) {
        LaunchedEffect(offer) { primaryFocus.requestFocusAfterLayout() }
        val contentScroll = rememberScrollState()

        GradientBorderSurface(
            modifier = Modifier
                .then(if (landscape) Modifier.widthIn(max = 720.dp).padding(16.dp) else Modifier.fillMaxWidth())
                .wrapContentHeight(),
            accent = accentColor,
            dialogPanel = true,
        ) {
            if (landscape) {
                Row(
                    modifier = Modifier
                        .padding(24.dp)
                        .dialogScrollKeys(contentScroll),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1.2f)
                            .verticalScroll(contentScroll),
                        content = content,
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .align(Alignment.CenterVertically)
                            .verticalScroll(rememberScrollState()),
                        content = actions,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp)
                        .dialogScrollKeys(contentScroll),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(contentScroll),
                        content = content,
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                    actions()
                }
            }
        }
    }
}
