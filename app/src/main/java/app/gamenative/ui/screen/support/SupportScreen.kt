package app.gamenative.ui.screen.support

import android.os.SystemClock
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.api.AiServerConfig
import app.gamenative.api.SupportApi
import app.gamenative.ui.component.NoExtractOutlinedTextField
import app.gamenative.ui.component.OutcomePill
import app.gamenative.ui.component.focusOnNavigationKey
import app.gamenative.ui.component.focusRing
import app.gamenative.ui.component.requestFocusAfterLayout
import app.gamenative.ui.screen.settings.AiServerConfigDialog
import app.gamenative.ui.theme.PluviaTheme
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

@Composable
fun SupportScreen(
    onBack: () -> Unit,
    onStartDebugRun: (String) -> Unit,
    onReviewDebugReport: (String, String, String) -> Unit = { _, _, _ -> },
    viewModel: SupportViewModel = hiltViewModel(),
) {
    val pending by SupportSession.pendingConversationId
    val pendingNewChatAppId by SupportSession.pendingNewChatAppId
    val configuredUrl by PrefManager.aiServerBaseUrlState
    val useMock by PrefManager.aiUseBuiltInMockState
    var showServerConfig by rememberSaveable { mutableStateOf(false) }
    var showNewChat by rememberSaveable { mutableStateOf(false) }
    var newChatPreselectedAppId by rememberSaveable { mutableStateOf<String?>(null) }

    val isConfigured = remember(configuredUrl, useMock) { AiServerConfig.isConfigured() }
    val serverLabel = remember(configuredUrl, useMock) { AiServerConfig.displayLabel() }

    LaunchedEffect(pending) {
        pending?.let {
            viewModel.open(it)
            SupportSession.pendingConversationId.value = null
        }
    }

    val openId = viewModel.openConversationId
    var lastOpenedId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(openId) { if (openId != null) lastOpenedId = openId }
    val closeChat = {
        openId?.let { SupportRunFollowUp.dismiss(it) }
        viewModel.close()
    }

    LaunchedEffect(pendingNewChatAppId) {
        pendingNewChatAppId?.let { appId ->
            if (viewModel.openConversationId != null) {
                viewModel.openConversationId?.let { SupportRunFollowUp.dismiss(it) }
                viewModel.close()
            }
            newChatPreselectedAppId = appId
            showNewChat = true
            viewModel.loadInstalledGames(preferredAppId = appId)
            SupportSession.pendingNewChatAppId.value = null
        }
    }

    AiServerConfigDialog(
        visible = showServerConfig,
        onDismiss = { showServerConfig = false },
        onSaved = {
            viewModel.refreshList()
            viewModel.refreshConversation()
        },
    )

    if (showNewChat) {
        val context = LocalContext.current
        NewSupportChatDialog(
            viewModel = viewModel,
            preselectedAppId = newChatPreselectedAppId,
            onStartDebugRun = { appId ->
                showNewChat = false
                onStartDebugRun(appId)
            },
            onStartGameChat = { game, issueText ->
                viewModel.startGameChat(
                    context = context,
                    game = game,
                    issueText = issueText,
                    onNotConfigured = {
                        showNewChat = false
                        showServerConfig = true
                    },
                )
                if (AiServerConfig.isConfigured()) {
                    showNewChat = false
                }
            },
            onStartFallbackChat = { title ->
                showNewChat = false
                viewModel.createNewChat(title)
            },
            onDismiss = { showNewChat = false },
        )
    }

    BackHandler(enabled = openId != null) { closeChat() }
    val defaultFocus = remember { FocusRequester() }
    val backFocus = remember { FocusRequester() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        PluviaTheme.colors.surfacePanel,
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.background,
                    ),
                ),
            ),
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .focusOnNavigationKey(defaultFocus, fallback = backFocus),
            ) {
                when {
                    openId != null -> SupportChat(
                        viewModel = viewModel,
                        onBack = closeChat,
                        onStartDebugRun = onStartDebugRun,
                        onOpenServerConfig = { showServerConfig = true },
                        lastFocus = defaultFocus,
                        backFocus = backFocus,
                        onReviewDebugReport = onReviewDebugReport,
                    )
                    !isConfigured && viewModel.list.loaded && viewModel.list.conversations.isEmpty() -> SupportSetupNeeded(
                        onBack = onBack,
                        onConfigure = { showServerConfig = true },
                        onUseMock = {
                            PrefManager.aiUseBuiltInMock = true
                            viewModel.refreshList()
                        },
                        primaryFocus = defaultFocus,
                        backFocus = backFocus,
                    )
                    else -> SupportList(
                        viewModel = viewModel,
                        serverLabel = serverLabel,
                        onBack = onBack,
                        onOpenServerConfig = { showServerConfig = true },
                        onOpenNewChat = {
                            newChatPreselectedAppId = null
                            showNewChat = true
                            viewModel.loadInstalledGames()
                        },
                        returnToId = lastOpenedId,
                        firstFocus = defaultFocus,
                        backFocus = backFocus,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SupportHeader(
    title: String,
    subtitle: String?,
    onBack: () -> Unit,
    backFocus: FocusRequester? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val interaction = remember { MutableInteractionSource() }
        IconButton(
            onClick = onBack,
            interactionSource = interaction,
            modifier = Modifier
                .then(if (backFocus != null) Modifier.focusRequester(backFocus) else Modifier)
                .focusRing(interaction, CircleShape, width = 2.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = stringResource(R.string.back),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = PluviaTheme.colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        actions()
    }
}

@Composable
internal fun CenteredProgress(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = PluviaTheme.progressColor)
    }
}

@Composable
internal fun supportButtonColors(): ButtonColors =
    ButtonDefaults.buttonColors(
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
        disabledContentColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.6f),
    )

@Composable
internal fun FocusableButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(12.dp)
    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        shape = shape,
        colors = supportButtonColors(),
        modifier = modifier.focusRing(interaction, shape, width = 2.dp),
    ) {
        if (leading != null) {
            leading()
            Spacer(modifier = Modifier.size(8.dp))
        }
        Text(text = text, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun problemText(problem: SupportViewModel.Problem): String =
    stringResource(
        when (problem) {
            SupportViewModel.Problem.NETWORK -> R.string.support_problem_network
            SupportViewModel.Problem.UNAVAILABLE -> R.string.support_problem_unavailable
            SupportViewModel.Problem.UNAUTHORIZED -> R.string.support_problem_unauthorized
            SupportViewModel.Problem.RATE_LIMITED -> R.string.support_problem_rate_limited
            SupportViewModel.Problem.NOT_FOUND -> R.string.support_problem_not_found
            SupportViewModel.Problem.SERVER -> R.string.support_problem_server
            SupportViewModel.Problem.TOO_LONG -> R.string.support_problem_too_long
            SupportViewModel.Problem.TOO_LARGE -> R.string.support_problem_too_large
            SupportViewModel.Problem.NO_LOGS -> R.string.support_problem_no_logs
            SupportViewModel.Problem.LOCKED -> R.string.support_problem_locked
            SupportViewModel.Problem.ALREADY_ANSWERED -> R.string.support_problem_already_answered
            SupportViewModel.Problem.NOT_CONFIGURED -> if (AiServerConfig.devOptionsAllowed()) {
                R.string.support_problem_not_configured
            } else {
                R.string.support_problem_not_configured_release
            }
        },
    )

@Composable
internal fun stateLabel(state: String, outcome: Boolean? = null): String =
    stringResource(
        when (state) {
            SupportApi.STATE_SOLVED -> R.string.support_state_solved
            SupportApi.STATE_ANSWERED -> if (outcome == false) R.string.support_state_not_solved else R.string.support_state_answered
            else -> R.string.support_state_waiting
        },
    )

@Composable
internal fun rememberSupportClock(active: Boolean): Pair<Long, Long> {
    var clock by remember { mutableStateOf(SystemClock.elapsedRealtime() to System.currentTimeMillis()) }
    LaunchedEffect(active) {
        clock = SystemClock.elapsedRealtime() to System.currentTimeMillis()
        while (active) {
            delay(CLOCK_TICK_MS)
            clock = SystemClock.elapsedRealtime() to System.currentTimeMillis()
        }
    }
    return clock
}

private const val CLOCK_TICK_MS = 10_000L

@Composable
internal fun conversationLabel(conversation: SupportApi.Conversation, clock: Pair<Long, Long>): String =
    SupportProgressText.shortLabel(LocalContext.current.resources, conversation, clock.first, clock.second)
        ?: stateLabel(conversation.state, conversation.outcome)

@Composable
internal fun stateColor(state: String, outcome: Boolean? = null): Color =
    when (state) {
        SupportApi.STATE_SOLVED -> PluviaTheme.colors.accentSuccess
        SupportApi.STATE_ANSWERED -> if (outcome == false) PluviaTheme.colors.accentDanger else PluviaTheme.colors.accentCyan
        else -> PluviaTheme.colors.accentWarning
    }

@Composable
private fun CenteredMessage(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = PluviaTheme.colors.accentPurple,
            modifier = Modifier.size(48.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = PluviaTheme.colors.textMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 520.dp),
        )
        Spacer(modifier = Modifier.height(20.dp))
        content()
    }
}

@Composable
private fun SupportSetupNeeded(
    onBack: () -> Unit,
    onConfigure: () -> Unit,
    onUseMock: () -> Unit,
    primaryFocus: FocusRequester,
    backFocus: FocusRequester,
) {
    LaunchedEffect(Unit) { primaryFocus.requestFocusAfterLayout() }
    val devOptionsAllowed = AiServerConfig.devOptionsAllowed()

    SupportHeader(title = stringResource(R.string.support_title), subtitle = null, onBack = onBack, backFocus = backFocus)
    CenteredMessage(
        icon = Icons.Filled.SmartToy,
        title = stringResource(R.string.support_setup_title),
        body = stringResource(if (devOptionsAllowed) R.string.support_setup_body else R.string.support_setup_body_release),
    ) {
        FocusableButton(
            text = stringResource(R.string.support_setup_configure),
            onClick = onConfigure,
            modifier = Modifier.focusRequester(primaryFocus),
        )
        if (devOptionsAllowed) {
            Spacer(modifier = Modifier.height(12.dp))
            val mockInteraction = remember { MutableInteractionSource() }
            TextButton(
                onClick = onUseMock,
                interactionSource = mockInteraction,
                modifier = Modifier.focusRing(mockInteraction, RoundedCornerShape(12.dp), width = 2.dp),
            ) {
                Text(text = stringResource(R.string.support_setup_use_mock), textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun SupportList(
    viewModel: SupportViewModel,
    serverLabel: String?,
    onBack: () -> Unit,
    onOpenServerConfig: () -> Unit,
    onOpenNewChat: () -> Unit,
    returnToId: String?,
    firstFocus: FocusRequester,
    backFocus: FocusRequester,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = viewModel.list
    var focused by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { viewModel.refreshList() }

    DisposableEffect(lifecycleOwner) {
        var paused = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) paused = true
            if (event == Lifecycle.Event.ON_RESUME && paused) {
                paused = false
                viewModel.refreshList()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val hasItems = state.conversations.isNotEmpty()
    val listState = rememberLazyListState()
    val focusRowId = state.conversations.firstOrNull { it.id == returnToId }?.id ?: state.conversations.firstOrNull()?.id
    LaunchedEffect(state.loaded, state.problem, hasItems) {
        if (focused) return@LaunchedEffect
        if (state.loaded || state.problem != null) {
            focused = true
            val row = state.conversations.indexOfFirst { it.id == focusRowId }
            if (state.loaded && row > 0) listState.scrollToItem(row + if (state.problem != null) 1 else 0)
            if (hasItems || state.problem != null) firstFocus.requestFocusAfterLayout() else backFocus.requestFocusAfterLayout()
        }
    }

    SupportHeader(
        title = stringResource(R.string.support_title),
        subtitle = serverLabel ?: stringResource(R.string.support_subtitle),
        onBack = onBack,
        backFocus = backFocus,
    ) {
        val newInteraction = remember { MutableInteractionSource() }
        IconButton(
            onClick = onOpenNewChat,
            interactionSource = newInteraction,
            modifier = Modifier.focusRing(newInteraction, CircleShape, width = 2.dp),
        ) {
            Icon(imageVector = Icons.Filled.AddComment, contentDescription = stringResource(R.string.support_new_chat))
        }
        val settingsInteraction = remember { MutableInteractionSource() }
        IconButton(
            onClick = onOpenServerConfig,
            interactionSource = settingsInteraction,
            modifier = Modifier.focusRing(settingsInteraction, CircleShape, width = 2.dp),
        ) {
            Icon(imageVector = Icons.Filled.Settings, contentDescription = stringResource(R.string.settings_ai_server_title))
        }
        val interaction = remember { MutableInteractionSource() }
        IconButton(
            onClick = { viewModel.refreshList() },
            enabled = !state.loading,
            interactionSource = interaction,
            modifier = Modifier.focusRing(interaction, CircleShape, width = 2.dp),
        ) {
            Icon(imageVector = Icons.Filled.Refresh, contentDescription = stringResource(R.string.support_refresh))
        }
    }

    when {
        !state.loaded && state.problem != null -> CenteredMessage(
            icon = Icons.Filled.SupportAgent,
            title = stringResource(R.string.support_title),
            body = problemText(state.problem),
        ) {
            FocusableButton(
                text = stringResource(R.string.debug_report_retry),
                onClick = { viewModel.refreshList() },
                enabled = !state.loading,
                modifier = Modifier.focusRequester(firstFocus),
            )
        }
        !state.loaded -> CenteredProgress()
        !hasItems -> CenteredMessage(
            icon = Icons.Filled.Forum,
            title = stringResource(R.string.support_empty_title),
            body = stringResource(R.string.support_empty_body),
        ) {
            FocusableButton(
                text = stringResource(R.string.support_new_chat),
                onClick = onOpenNewChat,
                modifier = Modifier.focusRequester(firstFocus),
            )
        }
        else -> LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (state.problem != null) {
                item(key = "problem") {
                    Text(
                        text = problemText(state.problem),
                        style = MaterialTheme.typography.bodySmall,
                        color = PluviaTheme.colors.accentDanger,
                    )
                }
            }
            items(state.conversations, key = { it.id }) { conversation ->
                ConversationRow(
                    conversation = conversation,
                    onClick = { viewModel.open(conversation.id) },
                    modifier = if (conversation.id == focusRowId) Modifier.focusRequester(firstFocus) else Modifier,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewSupportChatDialog(
    viewModel: SupportViewModel,
    preselectedAppId: String?,
    onStartDebugRun: (String) -> Unit,
    onStartGameChat: (SupportViewModel.InstalledGameOption, String) -> Unit,
    onStartFallbackChat: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val games = viewModel.installedGames
    val gamesLoading = viewModel.installedGamesLoading
    var expanded by remember { mutableStateOf(false) }
    var selectedAppId by rememberSaveable(preselectedAppId) { mutableStateOf(preselectedAppId) }
    var issueText by rememberSaveable(preselectedAppId) { mutableStateOf("") }
    var fallbackTopic by rememberSaveable { mutableStateOf("") }
    var viewingLog by remember { mutableStateOf<Pair<String, File>?>(null) }

    val selectedGame = remember(games, selectedAppId, preselectedAppId) {
        games.firstOrNull { it.appId == selectedAppId }
            ?: preselectedAppId?.let { pre -> games.firstOrNull { it.appId == pre } }
            ?: games.firstOrNull()
    }

    LaunchedEffect(selectedGame?.appId) {
        selectedGame?.let {
            selectedAppId = it.appId
            viewModel.loadGameContextPreview(it.appId, it.name)
        }
    }

    viewingLog?.let { (title, file) ->
        SupportLogViewerDialog(
            file = file,
            title = title,
            onDismiss = { viewingLog = null },
        )
    }

    val contextPreview = viewModel.newChatContext?.takeIf { it.appId == selectedGame?.appId }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.support_new_chat_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when {
                    gamesLoading && games.isEmpty() -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = PluviaTheme.progressColor,
                        )
                        Text(
                            text = stringResource(R.string.support_loading_games),
                            style = MaterialTheme.typography.bodyMedium,
                            color = PluviaTheme.colors.textMuted,
                        )
                    }
                    games.isEmpty() -> {
                        Text(
                            text = stringResource(R.string.support_no_installed_games),
                            style = MaterialTheme.typography.bodySmall,
                            color = PluviaTheme.colors.textMuted,
                        )
                        NoExtractOutlinedTextField(
                            value = fallbackTopic,
                            onValueChange = { fallbackTopic = it },
                            placeholder = { Text(stringResource(R.string.support_new_chat_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    else -> {
                        ExposedDropdownMenuBox(
                            expanded = expanded,
                            onExpandedChange = { expanded = !expanded },
                        ) {
                            OutlinedTextField(
                                value = selectedGame?.let { "${it.name} (${gameSourceLabel(it.source)})" }.orEmpty(),
                                onValueChange = {},
                                readOnly = true,
                                singleLine = true,
                                label = { Text(stringResource(R.string.support_select_game_label)) },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                                modifier = Modifier
                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                    .fillMaxWidth(),
                            )
                            ExposedDropdownMenu(
                                expanded = expanded,
                                onDismissRequest = { expanded = false },
                            ) {
                                games.forEach { game ->
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(
                                                    text = game.name,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = gameSourceLabel(game.source),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = PluviaTheme.colors.textMuted,
                                                )
                                            }
                                        },
                                        onClick = {
                                            selectedAppId = game.appId
                                            expanded = false
                                        },
                                    )
                                }
                            }
                        }

                        if (selectedGame != null) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = PluviaTheme.colors.surfaceElevated,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.support_context_title),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    if (contextPreview == null || contextPreview.loading) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(14.dp),
                                                strokeWidth = 2.dp,
                                                color = PluviaTheme.progressColor,
                                            )
                                            Text(
                                                text = stringResource(R.string.support_context_checking_log),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = PluviaTheme.colors.textMuted,
                                            )
                                        }
                                    } else {
                                        if (contextPreview.deviceSummary.isNotBlank()) {
                                            Text(
                                                text = stringResource(R.string.support_context_device, contextPreview.deviceSummary),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = PluviaTheme.colors.textMuted,
                                            )
                                        }
                                        contextPreview.containerSummary?.let { summary ->
                                            Text(
                                                text = stringResource(R.string.support_context_container, summary),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = PluviaTheme.colors.textMuted,
                                            )
                                        }
                                        val latestLog = contextPreview.latestLog
                                        if (latestLog != null) {
                                            Spacer(modifier = Modifier.height(2.dp))
                                            val sourceLabel = runLogSourceLabel(context, latestLog.source)
                                            val timestamp = formatLogTimestamp(context, latestLog.timestampMs)
                                            val sizeLabel = formatLogSize(context, latestLog.sizeBytes)
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Description,
                                                    contentDescription = null,
                                                    tint = PluviaTheme.colors.accentCyan,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Text(
                                                    text = stringResource(
                                                        R.string.support_latest_log_title,
                                                        "$sourceLabel · ${latestLog.displayName}",
                                                    ),
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Text(
                                                text = stringResource(R.string.support_latest_log_meta, timestamp, sizeLabel),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = PluviaTheme.colors.textMuted,
                                            )
                                            if (latestLog.attachedParts.isNotEmpty()) {
                                                val partLabels = latestLog.attachedParts
                                                    .mapNotNull { part ->
                                                        app.gamenative.ui.component.dialog.diagnosticPartLabelRes(part)
                                                            ?.let { stringResource(it) }
                                                            ?: part.takeIf { it.isNotBlank() }
                                                    }
                                                    .distinct()
                                                if (partLabels.isNotEmpty()) {
                                                    Text(
                                                        text = stringResource(
                                                            R.string.debug_report_attached_summary,
                                                            partLabels.joinToString(", "),
                                                        ),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = PluviaTheme.colors.textMuted,
                                                    )
                                                }
                                            }
                                            OutlinedButton(
                                                onClick = { viewingLog = latestLog.displayName to latestLog.primaryLogFile },
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Description,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Spacer(modifier = Modifier.size(6.dp))
                                                Text(stringResource(R.string.support_view_log))
                                            }
                                        } else {
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = stringResource(R.string.support_context_no_log),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = PluviaTheme.colors.textMuted,
                                            )
                                            TextButton(
                                                onClick = { onStartDebugRun(selectedGame.appId) },
                                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.BugReport,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Spacer(modifier = Modifier.size(6.dp))
                                                Text(stringResource(R.string.support_new_debug_run))
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        NoExtractOutlinedTextField(
                            value = issueText,
                            onValueChange = { issueText = it.take(SupportApi.TEXT_MAX) },
                            label = { Text(stringResource(R.string.support_issue_label)) },
                            placeholder = { Text(stringResource(R.string.support_issue_hint)) },
                            minLines = 3,
                            maxLines = 5,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val game = selectedGame
                    if (game != null) {
                        onStartGameChat(game, issueText)
                    } else if (games.isEmpty()) {
                        onStartFallbackChat(fallbackTopic)
                    }
                },
                enabled = !gamesLoading && (selectedGame != null || games.isEmpty()),
            ) {
                Text(stringResource(R.string.support_start_chat))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun ConversationRow(
    conversation: SupportApi.Conversation,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(16.dp)
    val now = System.currentTimeMillis()
    val clock = rememberSupportClock(conversation.progress?.active == true)
    Surface(
        onClick = onClick,
        shape = shape,
        color = PluviaTheme.colors.surfaceElevated,
        contentColor = MaterialTheme.colorScheme.onSurface,
        interactionSource = interaction,
        modifier = modifier
            .fillMaxWidth()
            .focusRing(interaction, shape, width = 2.dp),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = conversation.game.ifEmpty { stringResource(R.string.support_title) },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (conversation.createdAt > 0) {
                    Text(
                        text = stringResource(
                            R.string.support_started,
                            DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(conversation.createdAt)),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = PluviaTheme.colors.textMuted,
                    )
                }
                if (conversation.lastMessageAt > 0) {
                    Text(
                        text = stringResource(
                            R.string.support_last_activity,
                            DateUtils.getRelativeTimeSpanString(
                                conversation.lastMessageAt,
                                now,
                                DateUtils.MINUTE_IN_MILLIS,
                            ).toString(),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = PluviaTheme.colors.textMuted,
                    )
                }
            }
            StateChip(
                state = conversation.state,
                outcome = conversation.outcome,
                label = conversationLabel(conversation, clock),
            )
        }
    }
}

@Composable
internal fun StateChip(state: String, outcome: Boolean? = null, label: String? = null) {
    OutcomePill(text = label ?: stateLabel(state, outcome), color = stateColor(state, outcome))
}
