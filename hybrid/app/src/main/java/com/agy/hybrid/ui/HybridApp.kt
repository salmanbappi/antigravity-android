package com.agy.hybrid.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agy.hybrid.core.CoreConfig
import com.agy.hybrid.data.ChatStep
import com.agy.hybrid.data.ConversationSummary
import com.agy.hybrid.data.ModelOption
import com.agy.hybrid.data.StepKind
import com.agy.hybrid.data.WorkspaceItem
import com.agy.hybrid.ui.theme.AgyColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HybridApp(
    viewModel: HybridViewModel,
    onPersistConfig: (CoreConfig) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            SidebarDrawer(
                conversations = state.conversations,
                selectedId = state.selectedConversationId,
                isConnected = state.isConnected,
                isLoading = state.isLoading,
                onNewConversation = {
                    viewModel.startNewConversation()
                    scope.launch { drawerState.close() }
                },
                onSelectConversation = { id ->
                    viewModel.selectConversation(id)
                    scope.launch { drawerState.close() }
                },
                onRefresh = viewModel::refreshAll,
                onOpenConnection = {
                    scope.launch { drawerState.close() }
                    viewModel.setShowConnectionDialog(true)
                },
            )
        },
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Rounded.Menu, contentDescription = "Conversations")
                        }
                    },
                    title = {
                        Text(
                            text = if (state.showWebFallback) "Web UI" else state.activeTitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    },
                    actions = {
                        IconButton(onClick = { viewModel.setShowWebFallback(!state.showWebFallback) }) {
                            Icon(
                                imageVector = if (state.showWebFallback) Icons.Rounded.Close else Icons.Rounded.OpenInBrowser,
                                contentDescription = if (state.showWebFallback) "Back to native chat" else "Open Web UI",
                            )
                        }
                        IconButton(onClick = { viewModel.setShowConnectionDialog(true) }) {
                            Icon(Icons.Rounded.Settings, contentDescription = "Connection settings")
                        }
                    },
                )
            },
            bottomBar = {
                if (!state.showWebFallback) {
                    ComposerBar(
                        text = state.composerText,
                        models = state.models,
                        selectedModel = state.selectedModel,
                        workspaces = state.workspaces,
                        selectedWorkspaceUri = state.selectedWorkspaceUri,
                        isRunning = state.isRunning,
                        isSending = state.isSending,
                        onTextChange = viewModel::onComposerChanged,
                        onSelectModel = viewModel::selectModel,
                        onSelectWorkspace = viewModel::selectWorkspace,
                        onSend = viewModel::sendMessage,
                        onCancel = viewModel::cancelActiveRun,
                    )
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (state.showWebFallback) {
                    WebFallbackSheet(config = state.config)
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        state.errorMessage?.let { msg ->
                            ErrorBanner(message = msg, onDismiss = viewModel::clearError)
                        }
                        if (state.steps.isEmpty()) {
                            EmptyState(
                                isConnected = state.isConnected,
                                isLoading = state.isLoading,
                                hasSelectedConversation = state.selectedConversationId != null,
                                onOpenConnection = { viewModel.setShowConnectionDialog(true) },
                            )
                        } else {
                            ChatFeed(steps = state.steps, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }

    if (state.showConnectionDialog) {
        ConnectionDialog(
            initial = state.config,
            onDismiss = { viewModel.setShowConnectionDialog(false) },
            onSave = { updated ->
                onPersistConfig(updated)
                viewModel.updateConfig(updated)
            },
        )
    }
}

@Composable
private fun SidebarDrawer(
    conversations: List<ConversationSummary>,
    selectedId: String?,
    isConnected: Boolean,
    isLoading: Boolean,
    onNewConversation: () -> Unit,
    onSelectConversation: (String) -> Unit,
    onRefresh: () -> Unit,
    onOpenConnection: () -> Unit,
) {
    ModalDrawerSheet(
        drawerContainerColor = MaterialTheme.colorScheme.surface,
        drawerContentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.width(300.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (isConnected) AgyColors.Success else AgyColors.Warning),
                )
                Spacer(Modifier.width(8.dp))
                Text("Antigravity", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Row {
                IconButton(onClick = onRefresh, modifier = Modifier.size(36.dp)) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", modifier = Modifier.size(18.dp))
                    }
                }
                IconButton(onClick = onOpenConnection, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Rounded.Settings, contentDescription = "Core settings", modifier = Modifier.size(18.dp))
                }
            }
        }

        NavigationDrawerItem(
            label = { Text("New Conversation") },
            icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
            selected = selectedId == null,
            onClick = onNewConversation,
            modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
        )

        Spacer(Modifier.height(8.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        val grouped = remember(conversations) { conversations.groupBy { it.projectLabel } }
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            grouped.forEach { (project, items) ->
                item(key = "header_$project") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.Folder,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = project,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(items, key = { it.id }) { item ->
                    NavigationDrawerItem(
                        label = {
                            Text(
                                text = item.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        },
                        badge = if (item.isRunning) {
                            {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(AgyColors.Info),
                                )
                            }
                        } else null,
                        selected = item.id == selectedId,
                        onClick = { onSelectConversation(item.id) },
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatFeed(
    steps: List<ChatStep>,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(steps.size) {
        if (steps.isNotEmpty()) {
            listState.animateScrollToItem(steps.lastIndex)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(steps, key = { "${it.index}_${it.kind}" }) { step ->
            StepCard(step = step)
        }
    }
}

@Composable
private fun StepCard(step: ChatStep) {
    var showThinking by remember(step.index) { mutableStateOf(false) }

    when (step.kind) {
        StepKind.USER -> {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                ) {
                    Text(
                        text = step.text,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
        }

        StepKind.AGENT, StepKind.NOTIFY -> {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (step.thinking.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showThinking = !showThinking }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (showThinking) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (showThinking) "Hide thinking" else "Show thinking",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    AnimatedVisibility(visible = showThinking) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        ) {
                            Text(
                                text = step.thinking,
                                modifier = Modifier.padding(10.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (step.text.isNotBlank()) {
                    Text(
                        text = step.text,
                        style = MaterialTheme.typography.bodyMedium,
                        lineHeight = 21.sp,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
                if (step.label.isNotBlank()) {
                    Text(
                        text = step.label,
                        modifier = Modifier.padding(top = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        StepKind.TOOL -> {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (step.label == "run_command") Icons.Rounded.Terminal else Icons.Rounded.Code,
                        contentDescription = null,
                        tint = AgyColors.Info,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = step.text,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        StepKind.ERROR -> {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = AgyColors.Error.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, AgyColors.Error.copy(alpha = 0.45f)),
            ) {
                Text(
                    text = step.text,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = AgyColors.Error,
                )
            }
        }

        StepKind.OTHER -> {
            Text(
                text = step.text,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ComposerBar(
    text: String,
    models: List<ModelOption>,
    selectedModel: ModelOption?,
    workspaces: List<WorkspaceItem>,
    selectedWorkspaceUri: String?,
    isRunning: Boolean,
    isSending: Boolean,
    onTextChange: (String) -> Unit,
    onSelectModel: (ModelOption) -> Unit,
    onSelectWorkspace: (String?) -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
) {
    var modelMenuOpen by remember { mutableStateOf(false) }
    var workspaceMenuOpen by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box {
                    ChipButton(
                        label = selectedModel?.label ?: "Model",
                        onClick = { modelMenuOpen = true },
                    )
                    DropdownMenu(
                        expanded = modelMenuOpen,
                        onDismissRequest = { modelMenuOpen = false },
                    ) {
                        models.filter { !it.disabled }.forEach { model ->
                            DropdownMenuItem(
                                text = { Text(model.label) },
                                onClick = {
                                    onSelectModel(model)
                                    modelMenuOpen = false
                                },
                            )
                        }
                    }
                }
                Box {
                    val wsLabel = workspaces.firstOrNull { it.uri == selectedWorkspaceUri }?.name ?: "Workspace"
                    ChipButton(
                        label = wsLabel,
                        onClick = { workspaceMenuOpen = true },
                    )
                    DropdownMenu(
                        expanded = workspaceMenuOpen,
                        onDismissRequest = { workspaceMenuOpen = false },
                    ) {
                        workspaces.forEach { ws ->
                            DropdownMenuItem(
                                text = { Text(ws.name) },
                                onClick = {
                                    onSelectWorkspace(ws.uri)
                                    workspaceMenuOpen = false
                                },
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = onTextChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Ask anything...") },
                    maxLines = 5,
                    shape = RoundedCornerShape(14.dp),
                )
                if (isRunning) {
                    IconButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(AgyColors.Error.copy(alpha = 0.2f)),
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = "Stop", tint = AgyColors.Error)
                    }
                } else {
                    IconButton(
                        onClick = onSend,
                        enabled = text.isNotBlank() && !isSending,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(
                                if (text.isNotBlank() && !isSending) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.secondary,
                            ),
                    ) {
                        if (isSending) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Icon(
                                Icons.Rounded.Send,
                                contentDescription = "Send",
                                tint = MaterialTheme.colorScheme.onPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChipButton(label: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.secondary,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    Surface(
        color = AgyColors.Error.copy(alpha = 0.14f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = message,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = AgyColors.Error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Dismiss", tint = AgyColors.Error, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun EmptyState(
    isConnected: Boolean,
    isLoading: Boolean,
    hasSelectedConversation: Boolean,
    onOpenConnection: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (isLoading) {
            CircularProgressIndicator()
            Spacer(Modifier.height(12.dp))
            Text("Connecting to local core...", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (!isConnected) {
            Text("Not connected to language_server", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "Set the local port, CSRF token, and certificate pin to talk to a running core.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = onOpenConnection) {
                Text("Configure Connection")
            }
        } else if (hasSelectedConversation) {
            Text("No messages yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text("Native Compose Chat Slice", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "Pick a conversation from the drawer or send a message below. Use the browser icon for unported WebView screens.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ConnectionDialog(
    initial: CoreConfig,
    onDismiss: () -> Unit,
    onSave: (CoreConfig) -> Unit,
) {
    var portText by remember(initial) { mutableStateOf(initial.port.toString()) }
    var csrfText by remember(initial) { mutableStateOf(initial.csrfToken) }
    var pinText by remember(initial) { mutableStateOf(initial.pinnedCertSha256Hex) }
    var trustSelfSigned by remember(initial) { mutableStateOf(initial.trustLoopbackSelfSigned) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Core Connection") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter(Char::isDigit) },
                    label = { Text("Loopback port") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = csrfText,
                    onValueChange = { csrfText = it },
                    label = { Text("CSRF token") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = pinText,
                    onValueChange = { pinText = it },
                    label = { Text("Cert SHA-256 pin (hex, optional)") },
                    singleLine = true,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable { trustSelfSigned = !trustSelfSigned },
                ) {
                    Checkbox(checked = trustSelfSigned, onCheckedChange = { trustSelfSigned = it })
                    Text(
                        "Trust localhost self-signed cert (dev only)",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val port = portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: CoreConfig.DEFAULT_PORT
                    onSave(
                        CoreConfig(
                            host = CoreConfig.DEFAULT_HOST,
                            port = port,
                            csrfToken = csrfText.trim(),
                            pinnedCertSha256Hex = pinText.trim().lowercase().replace(":", ""),
                            trustLoopbackSelfSigned = trustSelfSigned,
                        ),
                    )
                },
            ) {
                Text("Connect")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}
