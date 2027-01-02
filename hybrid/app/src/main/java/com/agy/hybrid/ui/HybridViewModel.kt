package com.agy.hybrid.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agy.hybrid.core.CoreConfig
import com.agy.hybrid.data.AntigravityRepository
import com.agy.hybrid.data.ChatStep
import com.agy.hybrid.data.ConnectClient
import com.agy.hybrid.data.ConversationSummary
import com.agy.hybrid.data.ModelOption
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
    val workspaces: List<WorkspaceItem> = emptyList(),
    val models: List<ModelOption> = emptyList(),
    val selectedConversationId: String? = null,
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
    val errorMessage: String? = null,
) {
    val activeTitle: String
        get() = conversations.firstOrNull { it.id == selectedConversationId }?.title
            ?: if (selectedConversationId == null) "New Conversation" else "Conversation"

    val isRunning: Boolean
        get() = runStatus.contains("RUNNING", ignoreCase = true) ||
            runStatus.contains("EXECUTING", ignoreCase = true)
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

    fun onComposerChanged(text: String) {
        _state.update { it.copy(composerText = text) }
    }

    fun selectWorkspace(uri: String?) {
        _state.update { it.copy(selectedWorkspaceUri = uri) }
    }

    fun selectModel(model: ModelOption) {
        _state.update { it.copy(selectedModel = model) }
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
                    _state.update { it.copy(selectedConversationId = created) }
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
