package app.gamenative.ui.screen.support

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.gamenative.api.AiServerConfig
import app.gamenative.api.ApiResult
import app.gamenative.api.SupportApi
import app.gamenative.service.SupportReplyWatchService
import app.gamenative.ui.component.dialog.state.DebugReportDialogState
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

    fun watchForReply(context: Context, conversation: SupportApi.Conversation?, conversationId: String, game: String) {
        val baseline = conversation?.lastMessageAt ?: 0L
        SupportReplyWatcher.track(conversationId, baseline)
        if (conversation?.awaitingReply == true) {
            SupportReplyWatchService.start(context, conversationId, conversation.game.ifEmpty { game }, baseline)
        }
    }

    suspend fun sendRun(
        context: Context,
        dir: File,
        conversationId: String,
        gameName: String,
        answer: () -> String?,
        onProgress: (Float) -> Unit,
    ): Pair<Outcome, SupportApi.Posted?> {
        LocalSupportRepository.init(context)
        if (!AiServerConfig.isConfigured()) return Outcome.NotConfigured to null
        val header: JSONObject = withContext(Dispatchers.IO) { DebugReportUtils.readHeader(dir) }
            ?: return Outcome.Failed("missing_report") to null
        val logFile = DebugReportUtils.logFile(dir)
        if (!logFile.exists()) return Outcome.Failed("missing_report") to null
        val perfFile = DebugReportUtils.perfFile(dir)
        val logcatFile = DebugReportUtils.logcatFile(dir)
        onProgress(0f)
        val text = answer()?.trim()?.take(SupportApi.TEXT_MAX)?.ifEmpty { null }
        val result = LocalSupportRepository.submitReport(
            report = header,
            logFile = logFile,
            perfFile = perfFile,
            logcatFile = logcatFile,
            existingConversationId = conversationId,
            textOverride = text,
            onProgress = onProgress,
        )
        return when (result) {
            is ApiResult.Success -> {
                val targetId = result.data.conversation?.id ?: conversationId
                watchForReply(context, result.data.conversation, targetId, gameName)
                Outcome.Sent(targetId) to result.data
            }
            else -> outcomeOf(result) to null
        }
    }

    suspend fun submit(context: Context, state: DebugReportDialogState): Outcome {
        LocalSupportRepository.init(context)
        if (!AiServerConfig.isConfigured()) return Outcome.NotConfigured
        val dir = File(state.reportDir)
        val header: JSONObject = withContext(Dispatchers.IO) {
            if (DebugReportUtils.writeIssueText(dir, state.issueText)) DebugReportUtils.readHeader(dir) else null
        } ?: return Outcome.Failed("missing_report")
        val logFile = DebugReportUtils.logFile(dir)
        if (!logFile.exists()) return Outcome.Failed("missing_report")
        val perfFile = DebugReportUtils.perfFile(dir)
        val logcatFile = DebugReportUtils.logcatFile(dir)
        val onProgress: (Float) -> Unit = { progress.value = it }
        progress.value = 0f
        try {
            val target = SupportSession.conversationForRun(state.appId)
            val text = state.issueText.trim().take(SupportApi.TEXT_MAX).ifEmpty { null }
            val result = LocalSupportRepository.submitReport(
                report = header,
                logFile = logFile,
                perfFile = perfFile,
                logcatFile = logcatFile,
                existingConversationId = target,
                textOverride = text,
                onProgress = onProgress,
            )
            if (target != null) SupportSession.clearRun(state.appId)
            return when (result) {
                is ApiResult.Success -> {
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
