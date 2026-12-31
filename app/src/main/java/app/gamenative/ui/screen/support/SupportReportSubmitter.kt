package app.gamenative.ui.screen.support

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.gamenative.R
import app.gamenative.api.AiServerConfig
import app.gamenative.api.ApiResult
import app.gamenative.api.SupportApi
import app.gamenative.service.SupportReplyWatchService
import app.gamenative.ui.component.dialog.state.DebugReportDialogState
import app.gamenative.ui.component.dialog.state.DebugReportOutcome
import app.gamenative.utils.DebugReportUtils
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

object SupportReportSubmitter {

    sealed class Outcome {
        data class Sent(val conversationId: String) : Outcome()
        data object NotConfigured : Outcome()
        data object RateLimited : Outcome()
        data class Failed(val reason: String) : Outcome()
    }

    val progress = mutableStateOf<Float?>(null)

    private fun outcomeOf(result: ApiResult<*>): Outcome = when (result) {
        is ApiResult.Success -> Outcome.Failed("unexpected")
        is ApiResult.NetworkError -> Outcome.Failed("network")
        is ApiResult.HttpError -> when {
            result.message == SupportApi.REASON_NOT_CONFIGURED -> Outcome.NotConfigured
            result.code == 429 -> Outcome.RateLimited
            else -> Outcome.Failed(result.message.ifBlank { "http_${result.code}" })
        }
    }

    internal fun buildSubmissionText(
        issueText: String,
        outcome: DebugReportOutcome,
        workedLabel: String,
        brokenLabel: String,
    ): String {
        val trimmed = issueText.trim()
        val label = when (outcome) {
            DebugReportOutcome.WORKED -> workedLabel.trim()
            DebugReportOutcome.BROKEN -> brokenLabel.trim()
            DebugReportOutcome.NONE -> ""
        }
        val combined = when {
            label.isEmpty() -> trimmed
            trimmed.isEmpty() -> label
            else -> "$label\n$trimmed"
        }
        return combined.take(SupportApi.TEXT_MAX)
    }

    fun watchForReply(context: Context, conversation: SupportApi.Conversation?, conversationId: String, game: String) {
        val baseline = conversation?.lastMessageAt ?: 0L
        SupportReplyWatcher.track(conversationId, baseline)
        if (conversation?.awaitingReply == true) {
            SupportReplyWatchService.start(context, conversationId, conversation.game.ifEmpty { game }, baseline)
        }
    }

    suspend fun submit(context: Context, state: DebugReportDialogState): Outcome {
        LocalSupportRepository.init(context)
        if (!AiServerConfig.isConfigured()) return Outcome.NotConfigured
        val dir = File(state.reportDir)
        val submissionText = buildSubmissionText(
            issueText = state.issueText,
            outcome = state.outcome,
            workedLabel = context.getString(R.string.support_outcome_worked),
            brokenLabel = context.getString(R.string.support_outcome_broken),
        )
        val header: JSONObject = withContext(Dispatchers.IO) {
            val saved = if (state.isFollowUp) {
                DebugReportUtils.writeReportMetadata(
                    reportDir = dir,
                    issueText = submissionText,
                    intent = null,
                    goals = emptyList(),
                    symptoms = emptyList(),
                )
            } else {
                DebugReportUtils.writeReportMetadata(
                    reportDir = dir,
                    issueText = submissionText,
                    intent = state.intent,
                    goals = state.goals,
                    symptoms = state.symptoms,
                )
            }
            if (saved) DebugReportUtils.readHeader(dir) else null
        } ?: return Outcome.Failed("missing_report")
        val attachments = withContext(Dispatchers.IO) { DebugReportUtils.attachmentsIn(dir) }
        if (!attachments.hasAny()) return Outcome.Failed("missing_report")
        val userAttachments = withContext(Dispatchers.IO) {
            val file = DebugReportUtils.logFile(dir).takeIf { it.isFile && it.length() > 0L }
                ?: attachments.existing().values.firstOrNull()
            file?.let {
                val timestampMs = dir.name.removePrefix("${state.appId}_").toLongOrNull()?.takeIf { ts -> ts > 0L }
                    ?: it.lastModified()
                listOf(
                    SupportApi.Attachment(
                        filename = it.name,
                        size = it.length(),
                        url = null,
                        localPath = it.absolutePath,
                        timestampMs = timestampMs,
                    ),
                )
            }.orEmpty()
        }
        val onProgress: (Float) -> Unit = { progress.value = it }
        progress.value = 0f
        try {
            val target = state.conversationId.ifBlank { SupportSession.conversationForRun(state.appId) }
            val result = LocalSupportRepository.submitReport(
                report = header,
                attachments = attachments,
                existingConversationId = target,
                textOverride = submissionText.ifEmpty { null },
                userAttachments = userAttachments,
                onProgress = onProgress,
            )
            return when (result) {
                is ApiResult.Success -> {
                    SupportSession.clearRun(state.appId)
                    val conversationId = result.data.conversation?.id ?: target ?: return Outcome.Failed("missing_conversation")
                    watchForReply(context, result.data.conversation, conversationId, state.gameName)
                    Outcome.Sent(conversationId)
                }
                else -> outcomeOf(result)
            }
        } finally {
            progress.value = null
        }
    }
}
