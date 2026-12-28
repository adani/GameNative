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
import app.gamenative.data.GameSource
import app.gamenative.data.gameSource
import app.gamenative.data.libraryAppId
import app.gamenative.db.dao.AmazonGameDao
import app.gamenative.db.dao.EpicGameDao
import app.gamenative.db.dao.GOGGameDao
import app.gamenative.db.dao.LibraryPlayHistoryDao
import app.gamenative.db.dao.SteamAppDao
import app.gamenative.db.dao.StoreGameDao
import app.gamenative.service.SteamService
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.CustomGameScanner
import app.gamenative.utils.DebugReportUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@HiltViewModel
class SupportViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    @ApplicationContext private val appContext: Context,
    private val steamAppDao: SteamAppDao,
    private val gogGameDao: GOGGameDao,
    private val epicGameDao: EpicGameDao,
    private val amazonGameDao: AmazonGameDao,
    private val storeGameDao: StoreGameDao,
    private val libraryPlayHistoryDao: LibraryPlayHistoryDao,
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

    data class InstalledGameOption(
        val appId: String,
        val name: String,
        val source: GameSource,
        val lastPlayed: Long = 0L,
    )

    data class GameContextPreview(
        val appId: String,
        val gameName: String,
        val deviceSummary: String,
        val containerSummary: String?,
        val latestLog: DebugReportUtils.LatestRunLog?,
        val loading: Boolean = false,
    )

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

    var installedGames by mutableStateOf<List<InstalledGameOption>>(emptyList())
        private set

    var installedGamesLoading by mutableStateOf(false)
        private set

    var newChatContext by mutableStateOf<GameContextPreview?>(null)
        private set

    var activeChatLatestLog by mutableStateOf<DebugReportUtils.LatestRunLog?>(null)
        private set

    var activeChatLogLoading by mutableStateOf(false)
        private set

    private val fetchMutex = Mutex()
    private var contextPreviewJob: Job? = null
    private var activeLogJob: Job? = null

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
            val previousAppId = chat.conversation?.appId
            val page = LocalSupportRepository.getMessages(openId)
            if (page != null && chat.conversationId == openId) {
                chat = chat.copy(
                    messages = page.messages,
                    cursor = page.cursor,
                    conversation = page.conversation,
                    loaded = true,
                )
                page.conversation?.let { SupportReplyWatcher.markSeen(it.id, it.lastMessageAt) }
                if (page.conversation?.appId != previousAppId) {
                    refreshActiveChatLatestLog()
                }
            }
        }
    }

    fun updateDraft(text: String) {
        val value = text.take(SupportApi.TEXT_MAX)
        draft = value
        savedStateHandle[KEY_DRAFT] = value
    }

    fun loadInstalledGames(preferredAppId: String? = null) {
        installedGamesLoading = true
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val playHistory = runCatching {
                    libraryPlayHistoryDao.getAll().first().associate { it.appId to it.lastPlayed }
                }.getOrDefault(emptyMap())

                val byAppId = linkedMapOf<String, InstalledGameOption>()

                fun putOption(appId: String, name: String, source: GameSource, lastPlayed: Long = 0L) {
                    if (appId.isBlank()) return
                    val cleanName = name.trim().ifEmpty {
                        runCatching { ContainerUtils.resolveGameName(appId) }.getOrDefault(appId)
                    }
                    val mergedLastPlayed = maxOf(lastPlayed, playHistory[appId] ?: 0L)
                    val existing = byAppId[appId]
                    if (existing == null || (existing.lastPlayed < mergedLastPlayed)) {
                        byAppId[appId] = InstalledGameOption(
                            appId = appId,
                            name = cleanName,
                            source = source,
                            lastPlayed = mergedLastPlayed,
                        )
                    }
                }

                val seenSteamIds = mutableSetOf<Int>()
                runCatching { steamAppDao.getInstalledGames() }.getOrDefault(emptyList()).forEach { app ->
                    seenSteamIds += app.id
                    putOption(
                        appId = "${GameSource.STEAM.containerPrefix}${app.id}",
                        name = app.name,
                        source = GameSource.STEAM,
                    )
                }
                runCatching { steamAppDao.getAllOwnedAppsAsList() }.getOrDefault(emptyList()).forEach { app ->
                    if (app.id !in seenSteamIds && runCatching { SteamService.isAppInstalled(app.id) }.getOrDefault(false)) {
                        seenSteamIds += app.id
                        putOption(
                            appId = "${GameSource.STEAM.containerPrefix}${app.id}",
                            name = app.name,
                            source = GameSource.STEAM,
                        )
                    }
                }

                runCatching { gogGameDao.getInstalledGames() }.getOrDefault(emptyList()).forEach { game ->
                    putOption(
                        appId = "${GameSource.GOG.containerPrefix}${game.id}",
                        name = game.title,
                        source = GameSource.GOG,
                        lastPlayed = game.lastPlayed,
                    )
                }

                runCatching { epicGameDao.getInstalledGames() }.getOrDefault(emptyList()).forEach { game ->
                    putOption(
                        appId = "${GameSource.EPIC.containerPrefix}${game.id}",
                        name = game.title,
                        source = GameSource.EPIC,
                        lastPlayed = game.lastPlayed,
                    )
                }

                runCatching { amazonGameDao.getInstalledGames() }.getOrDefault(emptyList()).forEach { game ->
                    putOption(
                        appId = "${GameSource.AMAZON.containerPrefix}${game.appId}",
                        name = game.title,
                        source = GameSource.AMAZON,
                        lastPlayed = game.lastPlayed,
                    )
                }

                runCatching { storeGameDao.getAll() }.getOrDefault(emptyList())
                    .filter { it.isInstalled }
                    .forEach { game ->
                        val source = runCatching { game.gameSource() }.getOrNull() ?: return@forEach
                        putOption(
                            appId = game.libraryAppId(),
                            name = game.title,
                            source = source,
                            lastPlayed = game.lastPlayed,
                        )
                    }

                runCatching { CustomGameScanner.scanAsLibraryItems() }.getOrDefault(emptyList()).forEach { item ->
                    putOption(
                        appId = item.appId,
                        name = item.name,
                        source = item.gameSource,
                    )
                }

                val preferred = preferredAppId?.trim()?.takeIf { it.isNotEmpty() }
                if (preferred != null && preferred !in byAppId) {
                    val source = GameSource.fromContainerId(preferred) ?: GameSource.CUSTOM_GAME
                    val resolvedName = runCatching { ContainerUtils.resolveGameName(preferred) }.getOrDefault(preferred)
                    putOption(
                        appId = preferred,
                        name = resolvedName,
                        source = source,
                    )
                }

                byAppId.values.sortedWith(
                    compareByDescending<InstalledGameOption> { it.lastPlayed }
                        .thenBy { it.name.lowercase(Locale.ROOT) },
                )
            }
            installedGames = loaded
            installedGamesLoading = false
        }
    }

    fun loadGameContextPreview(appId: String, gameName: String) {
        contextPreviewJob?.cancel()
        newChatContext = GameContextPreview(
            appId = appId,
            gameName = gameName,
            deviceSummary = "",
            containerSummary = null,
            latestLog = null,
            loading = true,
        )
        contextPreviewJob = viewModelScope.launch {
            val preview = withContext(Dispatchers.IO) {
                val device = AiContextCollector.deviceInfo(appContext)
                val deviceSummary = listOfNotNull(
                    device.name.takeIf { it.isNotBlank() },
                    device.soc,
                    device.gpu.takeIf { it.isNotBlank() && it != "Unknown GPU" },
                    device.androidVersion.takeIf { it.isNotBlank() }?.let { "Android $it" },
                ).distinct().joinToString(" · ").ifBlank { device.model }

                val container = AiContextCollector.containerInfo(appContext, appId, null)
                val containerSummary = container?.let { info ->
                    listOfNotNull(
                        info.wineVersion,
                        info.emulator?.let { emu -> info.emulatorVersion?.let { "$emu $it" } ?: emu },
                        info.graphicsDriver?.let { drv -> info.graphicsDriverVersion?.let { "$drv $it" } ?: drv },
                        info.dxWrapper?.let { dx -> info.dxWrapperVersion?.let { "$dx $it" } ?: dx },
                        info.screenSize,
                    ).joinToString(" · ").ifBlank { null }
                }

                val latestLog = DebugReportUtils.findLatestRunLog(appContext, appId)
                GameContextPreview(
                    appId = appId,
                    gameName = gameName,
                    deviceSummary = deviceSummary,
                    containerSummary = containerSummary,
                    latestLog = latestLog,
                    loading = false,
                )
            }
            if (newChatContext?.appId == appId) {
                newChatContext = preview
            }
        }
    }

    fun refreshActiveChatLatestLog() {
        activeLogJob?.cancel()
        val targetAppId = chat.conversation?.appId?.takeIf { it.isNotBlank() }
        if (targetAppId == null) {
            activeChatLatestLog = null
            activeChatLogLoading = false
            return
        }
        activeChatLogLoading = true
        val targetConvId = chat.conversationId
        activeLogJob = viewModelScope.launch {
            val log = withContext(Dispatchers.IO) {
                DebugReportUtils.findLatestRunLog(appContext, targetAppId)
            }
            if (chat.conversationId == targetConvId && chat.conversation?.appId == targetAppId) {
                activeChatLatestLog = log
                activeChatLogLoading = false
            }
        }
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
        if (openConversationId != id) {
            updateDraft("")
            activeChatLatestLog = null
            activeChatLogLoading = false
        }
        openConversationId = id
        savedStateHandle[KEY_OPEN] = id
        chat = ChatState(conversationId = id, conversation = list.conversations.firstOrNull { it.id == id })
        refreshActiveChatLatestLog()
        viewModelScope.launch { loadLocalChat(id) }
    }

    fun close() {
        activeLogJob?.cancel()
        openConversationId = null
        savedStateHandle.remove<String>(KEY_OPEN)
        chat = ChatState()
        activeChatLatestLog = null
        activeChatLogLoading = false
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

    fun startGameChat(
        context: Context,
        game: InstalledGameOption,
        issueText: String,
        onNotConfigured: () -> Unit = {},
    ) {
        if (!AiServerConfig.isConfigured()) {
            onNotConfigured()
            return
        }
        val appCtx = context.applicationContext
        val cleanIssue = issueText.trim()
        viewModelScope.launch {
            val conversation = LocalSupportRepository.createConversation(game.name, game.appId)
            val id = conversation.id
            open(id)
            val latestLog = withContext(Dispatchers.IO) {
                DebugReportUtils.findLatestRunLog(appCtx, game.appId)
            }
            val prepared = withContext(Dispatchers.IO) {
                DebugReportUtils.prepareReportForSubmission(
                    context = appCtx,
                    appId = game.appId,
                    latestLog = latestLog,
                    issueText = cleanIssue,
                )
            }
            if (cleanIssue.isNotBlank() || prepared.attachments.hasAny()) {
                val userAttachments = buildUserAttachments(prepared.latestLog)
                uploadProgress = 0f
                chat = chat.copy(sending = true, actionProblem = null)
                try {
                    var lastReported = 0
                    val result = LocalSupportRepository.submitReport(
                        report = prepared.header,
                        attachments = prepared.attachments,
                        existingConversationId = id,
                        textOverride = cleanIssue.ifEmpty { null },
                        userAttachments = userAttachments,
                    ) { progress ->
                        val percent = (progress * 100).toInt()
                        if (percent != lastReported) {
                            lastReported = percent
                            uploadProgress = progress
                        }
                    }
                    if (chat.conversationId != id) return@launch
                    chat = chat.copy(
                        sending = false,
                        actionProblem = if (result is ApiResult.Success) null else problemOf(result),
                    )
                    if (prepared.latestLog != null) {
                        activeChatLatestLog = prepared.latestLog
                        activeChatLogLoading = false
                    }
                    loadLocalChat(id)
                    if (result is ApiResult.Success) {
                        refreshActiveChatLatestLog()
                        result.data.conversation?.let { if (it.awaitingReply) onFollowUpPosted(it) }
                    }
                } finally {
                    uploadProgress = null
                }
            } else {
                refreshActiveChatLatestLog()
            }
        }
    }

    fun deleteConversation(conversationId: String, onDeleted: () -> Unit = {}) {
        viewModelScope.launch {
            LocalSupportRepository.deleteConversation(conversationId)
            if (openConversationId == conversationId) {
                activeLogJob?.cancel()
                openConversationId = null
                savedStateHandle.remove<String>(KEY_OPEN)
                chat = ChatState()
                activeChatLatestLog = null
                activeChatLogLoading = false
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
        val appIdChanged = chat.conversation?.appId != page.conversation?.appId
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
        if (appIdChanged || (activeChatLatestLog == null && !activeChatLogLoading)) {
            refreshActiveChatLatestLog()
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

    private fun buildUserAttachments(latestLog: DebugReportUtils.LatestRunLog?): List<SupportApi.Attachment> {
        val log = latestLog ?: return emptyList()
        return listOf(
            SupportApi.Attachment(
                filename = log.displayName,
                size = log.sizeBytes,
                url = null,
                localPath = log.primaryLogFile.absolutePath,
                timestampMs = log.timestampMs,
            ),
        )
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

    fun sendLogs(context: Context, overrideGame: InstalledGameOption? = null) {
        val id = chat.conversationId
        val currentAppId = chat.conversation?.appId?.takeIf { it.isNotBlank() }
        val targetAppId = currentAppId ?: overrideGame?.appId?.takeIf { it.isNotBlank() }
        if (id.isEmpty() || uploadProgress != null || chat.sending) return
        if (!AiServerConfig.isConfigured()) {
            chat = chat.copy(actionProblem = Problem.NOT_CONFIGURED)
            return
        }
        if (targetAppId.isNullOrEmpty()) {
            chat = chat.copy(actionProblem = Problem.NO_LOGS)
            return
        }
        val appCtx = context.applicationContext
        uploadProgress = 0f
        chat = chat.copy(actionProblem = null)
        viewModelScope.launch {
            try {
                if (overrideGame != null && currentAppId == null) {
                    val bound = LocalSupportRepository.bindConversationAppId(id, overrideGame.appId, overrideGame.name)
                    if (bound != null && chat.conversationId == id) {
                        chat = chat.copy(conversation = bound)
                        updateListEntry(bound)
                    }
                }
                val latestLog = withContext(Dispatchers.IO) {
                    DebugReportUtils.findLatestRunLog(appCtx, targetAppId)
                }
                if (latestLog == null) {
                    if (chat.conversationId == id) {
                        activeChatLatestLog = null
                        activeChatLogLoading = false
                        chat = chat.copy(actionProblem = Problem.NO_LOGS)
                    }
                    return@launch
                }
                val text = draft.trim().ifEmpty { null }
                val prepared = withContext(Dispatchers.IO) {
                    DebugReportUtils.prepareReportForSubmission(
                        context = appCtx,
                        appId = targetAppId,
                        latestLog = latestLog,
                        issueText = text.orEmpty(),
                    )
                }
                if (!prepared.attachments.hasAny()) {
                    if (chat.conversationId == id) {
                        chat = chat.copy(actionProblem = Problem.NO_LOGS)
                    }
                    return@launch
                }
                val userAttachments = buildUserAttachments(prepared.latestLog)
                var lastReported = 0
                val result = LocalSupportRepository.submitReport(
                    report = prepared.header,
                    attachments = prepared.attachments,
                    existingConversationId = id,
                    textOverride = text,
                    userAttachments = userAttachments,
                ) { progress ->
                    val percent = (progress * 100).toInt()
                    if (percent != lastReported) {
                        lastReported = percent
                        uploadProgress = progress
                    }
                }
                if (chat.conversationId != id) return@launch
                if (result is ApiResult.Success) {
                    if (text != null) updateDraft("")
                    refreshActiveChatLatestLog()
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
            refreshActiveChatLatestLog()
        }
    }

    fun refreshConversation() {
        val id = chat.conversationId
        if (id.isEmpty()) return
        viewModelScope.launch {
            loadLocalChat(id)
            refreshActiveChatLatestLog()
        }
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
