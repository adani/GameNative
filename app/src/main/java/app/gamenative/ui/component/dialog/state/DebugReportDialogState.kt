package app.gamenative.ui.component.dialog.state

import androidx.compose.runtime.saveable.mapSaver
import app.gamenative.api.AiAgentModels

enum class DebugReportOutcome {
    NONE,
    WORKED,
    BROKEN,
}

data class DebugReportDialogState(
    val visible: Boolean,
    val appId: String = "",
    val reportDir: String = "",
    val gameName: String = "",
    val deviceName: String = "",
    val issueText: String = "",
    val phase: String = PHASE_COMPOSE,
    val threadUrl: String = "",
    val preparing: Boolean = false,
    val intent: String = AiAgentModels.INTENT_FIX,
    val goals: List<String> = listOf("stability"),
    val symptoms: List<String> = emptyList(),
    val attachedParts: List<String> = emptyList(),
    val conversationId: String = "",
    val outcome: DebugReportOutcome = DebugReportOutcome.NONE,
) {
    val isFollowUp: Boolean
        get() = conversationId.isNotEmpty()

    companion object {
        const val PHASE_COMPOSE = "compose"
        const val PHASE_SENDING = "sending"
        const val PHASE_SUCCESS = "success"
        const val PHASE_ERROR = "error"
        const val PHASE_NO_LOG = "no_log"

        val Saver = mapSaver(
            save = { state ->
                mapOf(
                    "visible" to state.visible,
                    "appId" to state.appId,
                    "reportDir" to state.reportDir,
                    "gameName" to state.gameName,
                    "deviceName" to state.deviceName,
                    "issueText" to state.issueText,
                    "phase" to state.phase,
                    "threadUrl" to state.threadUrl,
                    "preparing" to state.preparing,
                    "intent" to state.intent,
                    "goals" to ArrayList(state.goals),
                    "symptoms" to ArrayList(state.symptoms),
                    "attachedParts" to ArrayList(state.attachedParts),
                    "conversationId" to state.conversationId,
                    "outcome" to state.outcome.name,
                )
            },
            restore = { savedMap ->
                DebugReportDialogState(
                    visible = savedMap["visible"] as Boolean,
                    appId = savedMap["appId"] as String,
                    reportDir = savedMap["reportDir"] as String,
                    gameName = savedMap["gameName"] as String,
                    deviceName = savedMap["deviceName"] as String,
                    issueText = savedMap["issueText"] as String,
                    phase = (savedMap["phase"] as String).let { if (it == PHASE_SENDING) PHASE_ERROR else it },
                    threadUrl = savedMap["threadUrl"] as String,
                    preparing = savedMap["preparing"] as? Boolean ?: false,
                    intent = (savedMap["intent"] as? String)?.takeIf { it.isNotBlank() } ?: AiAgentModels.INTENT_FIX,
                    goals = (savedMap["goals"] as? List<*>)?.filterIsInstance<String>() ?: listOf("stability"),
                    symptoms = (savedMap["symptoms"] as? List<*>)?.filterIsInstance<String>() ?: emptyList(),
                    attachedParts = (savedMap["attachedParts"] as? List<*>)?.filterIsInstance<String>() ?: emptyList(),
                    conversationId = savedMap["conversationId"] as? String ?: "",
                    outcome = (savedMap["outcome"] as? String)
                        ?.let { name -> DebugReportOutcome.entries.firstOrNull { it.name == name } }
                        ?: DebugReportOutcome.NONE,
                )
            },
        )
    }
}
