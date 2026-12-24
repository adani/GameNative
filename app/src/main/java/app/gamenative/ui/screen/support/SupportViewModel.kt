package app.gamenative.ui.screen.support

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.gamenative.api.AiAgentModels
import app.gamenative.api.AiServerConfig
import app.gamenative.api.ApiResult
import app.gamenative.api.SupportApi
import app.gamenative.utils.DebugReportUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@HiltViewModel
class SupportViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {

    enum class Problem {
        NETWORK,
        UNAVAILABLE,
        UNAUTHORIZED,
        RATE_LIMITED,
        NOT_FOUND,
        SERVER,
        TOO_LONG,
        TOO_LARGE,
        NO_LOGS,
        LOCKED,
        ALREADY_ANSWERED,
        NOT_CONFIGURED,
    }

    data class ListState(
        val loading: Boolean = false,
        val loaded: Boolean = false,
        val conversations: List<SupportApi.Conversation> = emptyList(),
        val problem: Problem? = null,
    )

    data class ChatState(
        val conversationId: String = "",
        val conversation: SupportApi.Conversation? = null,
        val messages: List<SupportApi.Message> = emptyList(),
        val cursor: Long = 0L,
        val loaded: Boolean = false,
        val problem: Problem? = null,
        val sending: Boolean = false,
        val actionProblem: Problem? = null,
        val outcomeBusy: Boolean = false,
    )

    var list by mutableStateOf(ListState())
        private set

    var chat by mutableStateOf(ChatState())
        private set

    var openConversationId by mutableStateOf(savedStateHandle.get<String>(KEY_OPEN))
        private set

    var draft by mutableStateOf(savedStateHandle.get<String>(KEY_DRAFT) ?: "")
        private set

    var uploadProgress by mutableStateOf<Float?>(null)
        private set

    var downloadingUrl by mutableStateOf<String?>(null)
        private set

    private val fetchMutex = Mutex()

    init {
        LocalSupportRepository.init(appContext)
        openConversationId?.let { chat = ChatState(conversationId = it) }
        viewModelScope.launch {
            LocalSupportRepository.revision.collect {
                syncFromLocalStore()
            }
        }
    }

    private suspend fun syncFromLocalStore() {
        val conversations = LocalSupportRepository.listConversations()
        list = ListState(loaded = true, conversations = conversations)
        val openId = chat.conversationId
        if (openId.isNotEmpty()) {
            val page = LocalSupportRepository.getMessages(openId)
            if (page != null && chat.conversationId == openId) {
                chat = chat.copy(
                    messages = page.messages,
                    cursor = page.cursor,
                    conversation = page.conversation,
                    loaded = true,
                )
                page.conversation?.let { SupportReplyWatcher.markSeen(it.id, it.lastMessageAt) }
            }
        }
    }

    fun updateDraft(text: String) {
        val value = text.take(SupportApi.TEXT_MAX)
        draft = value
        savedStateHandle[KEY_DRAFT] = value
    }

    fun refreshList() {
        list = list.copy(loading = true, problem = null)
        viewModelScope.launch {
            if (AiServerConfig.isConfigured()) {
                LocalSupportRepository.pollAllWaitingJobs()
            }
            val conversations = LocalSupportRepository.listConversations()
            SupportReplyWatcher.observe(conversations)
            list = ListState(loaded = true, conversations = conversations)
        }
    }

    fun open(id: String) {
        if (openConversationId == id && chat.conversationId == id && chat.loaded) return
        if (openConversationId != id) updateDraft("")
        openConversationId = id
        savedStateHandle[KEY_OPEN] = id
        chat = ChatState(conversationId = id, conversation = list.conversations.firstOrNull { it.id == id })
        viewModelScope.launch { loadLocalChat(id) }
    }

    fun close() {
        openConversationId = null
        savedStateHandle.remove<String>(KEY_OPEN)
        chat = ChatState()
        updateDraft("")
        refreshList()
    }

    fun createNewChat(title: String, appId: String? = null) {
        val name = title.trim().ifBlank { "AI Help" }
        viewModelScope.launch {
            val conversation = LocalSupportRepository.createConversation(name, appId)
            open(conversation.id)
        }
    }

    fun deleteConversation(conversationId: String, onDeleted: () -> Unit = {}) {
        viewModelScope.launch {
            LocalSupportRepository.deleteConversation(conversationId)
            if (openConversationId == conversationId) {
                openConversationId = null
                savedStateHandle.remove<String>(KEY_OPEN)
                chat = ChatState()
                updateDraft("")
            }
            refreshList()
            onDeleted()
        }
    }

    private suspend fun loadLocalChat(conversationId: String) {
        val page = LocalSupportRepository.getMessages(conversationId)
        if (chat.conversationId != conversationId) return
        if (page == null) {
            chat = chat.copy(loaded = true, problem = Problem.NOT_FOUND)
            return
        }
        chat = chat.copy(
            messages = page.messages,
            cursor = page.cursor,
            conversation = page.conversation,
            loaded = true,
            problem = null,
        )
        page.conversation?.let {
            updateListEntry(it)
            SupportReplyWatcher.markSeen(it.id, it.lastMessageAt)
        }
    }

    suspend fun poll(conversationId: String) {
        loadLocalChat(conversationId)
        while (chat.conversationId == conversationId) {
            val activeJobId = LocalSupportRepository.getActiveJobId(conversationId)
            if (activeJobId == null) {
                delay(IDLE_POLL_MS)
                continue
            }
            val wait = fetchMutex.withLock {
                if (chat.conversationId != conversationId) return@withLock -1L
                when (val result = LocalSupportRepository.pollJobOnce(conversationId)) {
                    is ApiResult.Success -> {
                        loadLocalChat(conversationId)
                        if (result.data.awaitingReply && result.data.progress?.stage != SupportApi.STAGE_FAILED) {
                            AiAgentModels.clampPollAfterMs(LocalSupportRepository.getPollAfterMs(conversationId))
                        } else {
                            IDLE_POLL_MS
                        }
                    }
                    else -> {
                        val problem = problemOf(result)
                        chat = chat.copy(problem = problem)
                        when (problem) {
                            Problem.NOT_FOUND, Problem.UNAUTHORIZED, Problem.NOT_CONFIGURED -> IDLE_POLL_MS
                            Problem.RATE_LIMITED -> RATE_LIMITED_POLL_MS
                            else -> ERROR_POLL_MS
                        }
                    }
                }
            }
            if (wait < 0) return
            delay(wait)
        }
    }

    private fun updateListEntry(conversation: SupportApi.Conversation) {
        if (list.conversations.none { it.id == conversation.id }) return
        list = list.copy(conversations = list.conversations.map { if (it.id == conversation.id) conversation else it })
    }

    fun ingest(conversationId: String, posted: SupportApi.Posted) {
        if (chat.conversationId != conversationId) return
        viewModelScope.launch {
            loadLocalChat(conversationId)
            posted.conversation?.let { if (it.awaitingReply) onFollowUpPosted(it) }
        }
    }

    private fun onFollowUpPosted(conversation: SupportApi.Conversation) {
        SupportReportSubmitter.watchForReply(appContext, conversation, conversation.id, conversation.game)
    }

    fun send() {
        val id = chat.conversationId
        val text = draft.trim()
        if (id.isEmpty() || text.isEmpty() || chat.sending || uploadProgress != null) return
        if (!AiServerConfig.isConfigured()) {
            chat = chat.copy(actionProblem = Problem.NOT_CONFIGURED)
            return
        }
        chat = chat.copy(sending = true, actionProblem = null)
        viewModelScope.launch {
            val result = LocalSupportRepository.sendMessage(id, text)
            if (chat.conversationId != id) return@launch
            if (result is ApiResult.Success) {
                updateDraft("")
                loadLocalChat(id)
                result.data.conversation?.let { if (it.awaitingReply) onFollowUpPosted(it) }
                chat = chat.copy(sending = false)
            } else {
                chat = chat.copy(sending = false, actionProblem = problemOf(result))
                loadLocalChat(id)
            }
        }
    }

    fun retryFailed(context: Context) {
        val id = chat.conversationId
        if (id.isEmpty() || chat.sending || uploadProgress != null) return
        if (!AiServerConfig.isConfigured()) {
            chat = chat.copy(actionProblem = Problem.NOT_CONFIGURED)
            return
        }
        chat = chat.copy(sending = true, actionProblem = null)
        viewModelScope.launch {
            val result = LocalSupportRepository.retryLastFailed(id)
            if (chat.conversationId != id) return@launch
            chat = chat.copy(sending = false, actionProblem = if (result is ApiResult.Success) null else problemOf(result))
            loadLocalChat(id)
            if (result is ApiResult.Success) {
                result.data.conversation?.let { if (it.awaitingReply) onFollowUpPosted(it) }
            }
        }
    }

    suspend fun requestFix(conversationId: String): SupportApi.FixRequestResult =
        LocalSupportRepository.requestCustomFix(conversationId)

    fun sendLogs(context: Context) {
        val id = chat.conversationId
        val appId = chat.conversation?.appId
        if (id.isEmpty() || uploadProgress != null || chat.sending) return
        if (!AiServerConfig.isConfigured()) {
            chat = chat.copy(actionProblem = Problem.NOT_CONFIGURED)
            return
        }
        if (appId.isNullOrEmpty()) {
            chat = chat.copy(actionProblem = Problem.NO_LOGS)
            return
        }
        val appCtx = context.applicationContext
        uploadProgress = 0f
        chat = chat.copy(actionProblem = null)
        viewModelScope.launch {
            try {
                val dir = withContext(Dispatchers.IO) { DebugReportUtils.newestReport(appCtx, appId) }
                if (dir == null) {
                    chat = chat.copy(actionProblem = Problem.NO_LOGS)
                    return@launch
                }
                val header = withContext(Dispatchers.IO) { DebugReportUtils.readHeader(dir) }
                    ?: run {
                        chat = chat.copy(actionProblem = Problem.NO_LOGS)
                        return@launch
                    }
                val attachments = withContext(Dispatchers.IO) { DebugReportUtils.attachmentsIn(dir) }
                if (!attachments.hasAny()) {
                    chat = chat.copy(actionProblem = Problem.NO_LOGS)
                    return@launch
                }
                val text = draft.trim().ifEmpty { null }
                var lastReported = 0
                val result = LocalSupportRepository.submitReport(
                    report = header,
                    attachments = attachments,
                    existingConversationId = id,
                    textOverride = text,
                ) { progress ->
                    val percent = (progress * 100).toInt()
                    if (percent != lastReported) {
                        lastReported = percent
                        uploadProgress = progress
                    }
                }
                if (chat.conversationId != id) return@launch
                if (result is ApiResult.Success) {
                    withContext(Dispatchers.IO) { DebugReportUtils.deleteReport(dir) }
                    if (text != null) updateDraft("")
                    loadLocalChat(id)
                    result.data.conversation?.let { if (it.awaitingReply) onFollowUpPosted(it) }
                } else {
                    chat = chat.copy(actionProblem = problemOf(result))
                    loadLocalChat(id)
                }
            } finally {
                uploadProgress = null
            }
        }
    }

    fun setOutcome(solved: Boolean) {
        val id = chat.conversationId
        if (id.isEmpty() || chat.outcomeBusy) return
        chat = chat.copy(outcomeBusy = true, actionProblem = null)
        viewModelScope.launch {
            val result = LocalSupportRepository.setOutcome(id, solved)
            if (chat.conversationId != id) return@launch
            if (result is ApiResult.Success) {
                chat = chat.copy(conversation = result.data)
                updateListEntry(result.data)
            } else {
                chat = chat.copy(actionProblem = problemOf(result))
            }
            loadLocalChat(id)
            chat = chat.copy(outcomeBusy = false)
        }
    }

    fun refreshAfterResume() {
        val id = chat.conversationId
        viewModelScope.launch {
            if (id.isEmpty()) {
                refreshList()
                return@launch
            }
            if (AiServerConfig.isConfigured()) {
                LocalSupportRepository.pollJobOnce(id)
            }
            loadLocalChat(id)
        }
    }

    fun refreshConversation() {
        val id = chat.conversationId
        if (id.isEmpty()) return
        viewModelScope.launch { loadLocalChat(id) }
    }

    fun clearActionProblem() {
        chat = chat.copy(actionProblem = null)
    }

    fun downloadAttachment(context: Context, attachment: SupportApi.Attachment, onReady: (File) -> Unit) {
        val url = attachment.url ?: return
        if (downloadingUrl != null) return
        val id = chat.conversationId
        val name = attachment.filename.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifBlank { "attachment" }
        val destination = File(context.cacheDir, "support_attachments/$id/$name")
        downloadingUrl = url
        viewModelScope.launch {
            val result = LocalSupportRepository.downloadAttachment(url, destination)
            downloadingUrl = null
            if (result is ApiResult.Success) {
                onReady(result.data)
            } else {
                chat = chat.copy(actionProblem = problemOf(result))
            }
        }
    }

    private fun problemOf(result: ApiResult<*>, notFound: Problem = Problem.NOT_FOUND): Problem =
        when (result) {
            is ApiResult.HttpError -> when {
                result.message == SupportApi.REASON_NOT_CONFIGURED -> Problem.NOT_CONFIGURED
                result.code == 401 -> Problem.UNAUTHORIZED
                result.code == 404 -> notFound
                result.code == 409 -> Problem.ALREADY_ANSWERED
                result.code == 413 -> Problem.TOO_LARGE
                result.code == 429 -> Problem.RATE_LIMITED
                result.code == 400 && result.message == "text_too_long" -> Problem.TOO_LONG
                else -> Problem.SERVER
            }
            is ApiResult.NetworkError -> Problem.NETWORK
            is ApiResult.Success -> Problem.SERVER
        }

    companion object {
        private const val KEY_OPEN = "support_open_conversation"
        private const val KEY_DRAFT = "support_draft"
        private const val IDLE_POLL_MS = 2_000L
        private const val ERROR_POLL_MS = 10_000L
        private const val RATE_LIMITED_POLL_MS = 30_000L
    }
}
