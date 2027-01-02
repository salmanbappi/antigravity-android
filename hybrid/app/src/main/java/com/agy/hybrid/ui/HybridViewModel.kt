package com.agy.hybrid.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agy.hybrid.core.CoreConfig
import com.agy.hybrid.data.AntigravityRepository
import com.agy.hybrid.data.ChatStep
import com.agy.hybrid.data.ConnectClient
import com.agy.hybrid.data.ConversationSummary
import com.agy.hybrid.data.ModelOption
import com.agy.hybrid.data.PendingInteraction
import com.agy.hybrid.data.WorkspaceItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.TreeMap

data class HybridUiState(
    val config: CoreConfig = CoreConfig(),
    val conversations: List<ConversationSummary> = emptyList(),
    val searchQuery: String = "",
    val workspaces: List<WorkspaceItem> = emptyList(),
    val models: List<ModelOption> = emptyList(),
    val selectedConversationId: String? = null,
    val activeTrajectoryId: String = "",
    val selectedWorkspaceUri: String? = null,
    val selectedModel: ModelOption? = null,
    val steps: List<ChatStep> = emptyList(),
    val composerText: String = "",
    val runStatus: String = "",
    val isLoading: Boolean = false,
    val isSending: Boolean = false,
    val isConnected: Boolean = false,
    val showWebFallback: Boolean = false,
    val showConnectionDialog: Boolean = false,
    val pendingDelete: ConversationSummary? = null,
    val errorMessage: String? = null,
) {
    val activeTitle: String
        get() = conversations.firstOrNull { it.id == selectedConversationId }?.title
            ?: if (selectedConversationId == null) "New Conversation" else "Conversation"

    val isRunning: Boolean
        get() = runStatus.contains("RUNNING", ignoreCase = true) ||
            runStatus.contains("EXECUTING", ignoreCase = true)

    val visibleConversations: List<ConversationSummary>
        get() {
            val q = searchQuery.trim()
            return conversations.filter { convo ->
                if (convo.archived && q.isEmpty()) return@filter false
                q.isEmpty() ||
                    convo.title.contains(q, ignoreCase = true) ||
                    convo.projectLabel.contains(q, ignoreCase = true)
            }
        }
}

class HybridViewModel(
    initialConfig: CoreConfig,
) : ViewModel() {
    @Volatile
    private var currentConfig: CoreConfig = initialConfig
    private val client = ConnectClient { currentConfig }
    private val repository = AntigravityRepository(client)

    private val _state = MutableStateFlow(HybridUiState(config = initialConfig))
    val state: StateFlow<HybridUiState> = _state.asStateFlow()

    private val stepMap = TreeMap<Int, ChatStep>()
    private var streamJob: Job? = null

    init {
        refreshAll()
    }

    fun updateConfig(newConfig: CoreConfig) {
        currentConfig = newConfig
        _state.update { it.copy(config = newConfig, showConnectionDialog = false, errorMessage = null) }
        refreshAll()
    }

    fun setShowConnectionDialog(show: Boolean) {
        _state.update { it.copy(showConnectionDialog = show) }
    }

    fun setShowWebFallback(show: Boolean) {
        _state.update { it.copy(showWebFallback = show) }
    }

    fun onSearchQueryChanged(query: String) {
        _state.update { it.copy(searchQuery = query) }
    }

    fun onComposerChanged(text: String) {
        _state.update { it.copy(composerText = text) }
    }

    fun selectWorkspace(uri: String?) {
        _state.update { it.copy(selectedWorkspaceUri = uri) }
    }

    fun selectModel(model: ModelOption) {
        _state.update { it.copy(selectedModel = model) }
    }

    fun requestDeleteConversation(convo: ConversationSummary?) {
        _state.update { it.copy(pendingDelete = convo) }
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    fun startNewConversation() {
        streamJob?.cancel()
        stepMap.clear()
        _state.update {
            it.copy(
                selectedConversationId = null,
                activeTrajectoryId = "",
                steps = emptyList(),
                runStatus = "",
                errorMessage = null,
            )
        }
    }

    fun refreshAll() {
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val conversations = repository.listConversations()
                val workspaces = runCatching { repository.listWorkspaces() }.getOrDefault(emptyList())
                val models = runCatching { repository.listModels() }.getOrDefault(emptyList())
                _state.update { prev ->
                    val defaultWorkspace = prev.selectedWorkspaceUri
                        ?: workspaces.firstOrNull()?.uri
                    val defaultModel = prev.selectedModel
                        ?: models.firstOrNull { it.isRecommended && !it.disabled }
                        ?: models.firstOrNull { !it.disabled }
                    prev.copy(
                        conversations = conversations,
                        workspaces = workspaces,
                        models = models,
                        selectedWorkspaceUri = defaultWorkspace,
                        selectedModel = defaultModel,
                        isLoading = false,
                        isConnected = true,
                        errorMessage = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        isConnected = false,
                        errorMessage = e.message ?: "Could not connect to language_server",
                    )
                }
            }
        }
    }

    fun selectConversation(conversationId: String) {
        if (_state.value.selectedConversationId == conversationId && streamJob?.isActive == true) {
            return
        }
        stepMap.clear()
        _state.update {
            it.copy(
                selectedConversationId = conversationId,
                activeTrajectoryId = conversationId,
                steps = emptyList(),
                runStatus = "",
                showWebFallback = false,
                errorMessage = null,
            )
        }
        subscribeToConversation(conversationId)
    }

    private fun subscribeToConversation(conversationId: String) {
        streamJob?.cancel()
        streamJob = viewModelScope.launch {
            var attempt = 0
            while (true) {
                try {
                    repository.streamAgentState(conversationId).collect { event ->
                        attempt = 0
                        for ((idx, step) in event.indexedSteps) {
                            if (step != null) {
                                stepMap[idx] = step
                            }
                        }
                        _state.update {
                            it.copy(
                                activeTrajectoryId = event.trajectoryId.ifBlank { it.activeTrajectoryId },
                                steps = stepMap.values.toList(),
                                runStatus = if (event.status.isNotBlank()) event.status else it.runStatus,
                                isConnected = true,
                            )
                        }
                    }
                    break
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    attempt += 1
                    _state.update {
                        it.copy(errorMessage = e.message ?: "Stream interrupted")
                    }
                    if (attempt >= 3) break
                    delay(1000L * attempt)
                }
            }
        }
    }

    fun sendMessage() {
        val snapshot = _state.value
        val prompt = snapshot.composerText.trim()
        if (prompt.isEmpty() || snapshot.isSending) return

        viewModelScope.launch {
            _state.update { it.copy(isSending = true, composerText = "", errorMessage = null) }
            try {
                val activeId = snapshot.selectedConversationId ?: run {
                    val created = repository.startConversation(
                        workspaceUri = snapshot.selectedWorkspaceUri,
                        model = snapshot.selectedModel,
                    )
                    _state.update { it.copy(selectedConversationId = created, activeTrajectoryId = created) }
                    subscribeToConversation(created)
                    created
                }
                repository.sendMessage(activeId, prompt, snapshot.selectedModel)
                _state.update { it.copy(isSending = false) }
                refreshConversationsQuietly()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isSending = false,
                        composerText = prompt,
                        errorMessage = e.message ?: "Failed to send message",
                    )
                }
            }
        }
    }

    fun respondToInteraction(interaction: PendingInteraction, allow: Boolean) {
        val snapshot = _state.value
        val cascadeId = snapshot.selectedConversationId ?: return
        val trajectoryId = snapshot.activeTrajectoryId.ifBlank { cascadeId }
        viewModelScope.launch {
            runCatching {
                repository.respondToInteraction(cascadeId, trajectoryId, interaction, allow)
            }.onSuccess {
                stepMap[interaction.stepIndex]?.let { existing ->
                    stepMap[interaction.stepIndex] = existing.copy(pendingInteraction = null)
                    _state.update { it.copy(steps = stepMap.values.toList()) }
                }
            }.onFailure { err ->
                _state.update { it.copy(errorMessage = err.message ?: "Failed to respond to approval") }
            }
        }
    }

    fun togglePinned(convo: ConversationSummary) {
        viewModelScope.launch {
            runCatching {
                repository.updateAnnotations(convo.id, pinned = !convo.pinned)
            }.onSuccess { refreshConversationsQuietly() }
                .onFailure { err -> _state.update { it.copy(errorMessage = err.message ?: "Failed to update pin") } }
        }
    }

    fun archiveConversation(convo: ConversationSummary) {
        viewModelScope.launch {
            runCatching {
                repository.updateAnnotations(convo.id, archived = !convo.archived)
            }.onSuccess {
                if (!convo.archived && _state.value.selectedConversationId == convo.id) {
                    startNewConversation()
                }
                refreshConversationsQuietly()
            }.onFailure { err -> _state.update { it.copy(errorMessage = err.message ?: "Failed to archive") } }
        }
    }

    fun confirmDeleteConversation() {
        val target = _state.value.pendingDelete ?: return
        _state.update { it.copy(pendingDelete = null) }
        viewModelScope.launch {
            runCatching {
                repository.deleteConversation(target.id)
            }.onSuccess {
                if (_state.value.selectedConversationId == target.id) {
                    startNewConversation()
                }
                refreshConversationsQuietly()
            }.onFailure { err -> _state.update { it.copy(errorMessage = err.message ?: "Failed to delete") } }
        }
    }

    fun cancelActiveRun() {
        val id = _state.value.selectedConversationId ?: return
        viewModelScope.launch {
            runCatching { repository.cancelConversation(id) }
                .onFailure { err ->
                    _state.update { it.copy(errorMessage = err.message ?: "Failed to cancel") }
                }
        }
    }

    private fun refreshConversationsQuietly() {
        viewModelScope.launch {
            runCatching { repository.listConversations() }
                .onSuccess { list -> _state.update { it.copy(conversations = list) } }
        }
    }

    override fun onCleared() {
        streamJob?.cancel()
        super.onCleared()
    }
}
