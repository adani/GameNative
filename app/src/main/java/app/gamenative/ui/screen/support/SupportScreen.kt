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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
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
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

@Composable
fun SupportScreen(
    onBack: () -> Unit,
    onStartDebugRun: (String) -> Unit,
    viewModel: SupportViewModel = hiltViewModel(),
) {
    val pending by SupportSession.pendingConversationId
    val configuredUrl by PrefManager.aiServerBaseUrlState
    val useMock by PrefManager.aiUseBuiltInMockState
    var showServerConfig by rememberSaveable { mutableStateOf(false) }

    val isConfigured = remember(configuredUrl, useMock) { AiServerConfig.isConfigured() }
    val serverLabel = remember(configuredUrl, useMock) { AiServerConfig.displayLabel() }

    LaunchedEffect(pending) {
        pending?.let {
            viewModel.open(it)
            SupportSession.pendingConversationId.value = null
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

    val openId = viewModel.openConversationId
    var lastOpenedId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(openId) { if (openId != null) lastOpenedId = openId }
    val closeChat = {
        openId?.let { SupportRunFollowUp.dismiss(it) }
        viewModel.close()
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
            SupportViewModel.Problem.NOT_CONFIGURED -> R.string.support_problem_not_configured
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

    SupportHeader(title = stringResource(R.string.support_title), subtitle = null, onBack = onBack, backFocus = backFocus)
    CenteredMessage(
        icon = Icons.Filled.SmartToy,
        title = stringResource(R.string.support_setup_title),
        body = stringResource(R.string.support_setup_body),
    ) {
        FocusableButton(
            text = stringResource(R.string.support_setup_configure),
            onClick = onConfigure,
            modifier = Modifier.focusRequester(primaryFocus),
        )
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

@Composable
private fun SupportList(
    viewModel: SupportViewModel,
    serverLabel: String?,
    onBack: () -> Unit,
    onOpenServerConfig: () -> Unit,
    returnToId: String?,
    firstFocus: FocusRequester,
    backFocus: FocusRequester,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = viewModel.list
    var focused by remember { mutableStateOf(false) }
    var showNewChat by rememberSaveable { mutableStateOf(false) }
    var newChatTitle by rememberSaveable { mutableStateOf("") }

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

    if (showNewChat) {
        AlertDialog(
            onDismissRequest = { showNewChat = false },
            title = { Text(stringResource(R.string.support_new_chat_title)) },
            text = {
                NoExtractOutlinedTextField(
                    value = newChatTitle,
                    onValueChange = { newChatTitle = it },
                    placeholder = { Text(stringResource(R.string.support_new_chat_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val title = newChatTitle
                        newChatTitle = ""
                        showNewChat = false
                        viewModel.createNewChat(title)
                    },
                ) {
                    Text(stringResource(R.string.support_new_chat))
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewChat = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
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
            onClick = { showNewChat = true },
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
                onClick = { showNewChat = true },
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
