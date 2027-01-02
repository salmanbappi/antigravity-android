package com.agy.hybrid.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

data class AgentStreamEvent(
    val trajectoryId: String,
    val status: String,
    val fullyIdle: Boolean,
    val totalLength: Int,
    val indexedSteps: List<Pair<Int, ChatStep?>>,
)

/**
 * High-level API over `exa.language_server_pb.LanguageServerService`.
 *
 * Every method name and payload field comes directly from the decoded
 * descriptors in `hybrid/docs/rpc-inventory.json`.
 */
class AntigravityRepository(
    private val client: ConnectClient,
) {
    private val service = ConnectClient.LANGUAGE_SERVER_SERVICE

    suspend fun listConversations(): List<ConversationSummary> {
        val body = buildJsonObject { put("excludeSubtrajectories", true) }.toString()
        val resp = client.unary(service, "GetAllCascadeTrajectories", body)
        return parseConversationSummaries(resp)
    }

    suspend fun listWorkspaces(): List<WorkspaceItem> {
        val resp = client.unary(service, "GetWorkspaceInfos", "{}")
        return parseWorkspaces(resp)
    }

    suspend fun listModels(): List<ModelOption> {
        val resp = client.unary(service, "GetCascadeModelConfigData", "{}")
        return parseModels(resp)
    }

    suspend fun startConversation(
        workspaceUri: String?,
        model: ModelOption?,
    ): String {
        val body = buildJsonObject {
            if (!workspaceUri.isNullOrBlank()) {
                putJsonArray("workspaceUris") { add(JsonPrimitive(workspaceUri)) }
            }
            val modelEnum = model?.rawModelOrAlias?.get("model")
            if (modelEnum != null) {
                put("requestedModel", modelEnum)
            }
        }.toString()
        val resp = client.unary(service, "StartCascade", body)
        return resp.str("cascadeId", "cascade_id")
            ?: throw ConnectException("invalid_response", "StartCascade returned no cascadeId")
    }

    suspend fun sendMessage(
        cascadeId: String,
        text: String,
        model: ModelOption?,
    ) {
        val body = buildJsonObject {
            put("cascadeId", cascadeId)
            putJsonArray("items") {
                add(buildJsonObject { put("text", text) })
            }
            val modelOrAlias = model?.rawModelOrAlias
            if (modelOrAlias != null) {
                putJsonObject("cascadeConfig") {
                    putJsonObject("plannerConfig") {
                        put("requestedModel", modelOrAlias)
                    }
                }
            }
        }.toString()
        client.unary(service, "SendUserCascadeMessage", body)
    }

    suspend fun cancelConversation(cascadeId: String) {
        val body = buildJsonObject {
            put("cascadeId", cascadeId)
            put("killBackgroundTasks", false)
        }.toString()
        client.unary(service, "CancelCascadeInvocation", body)
    }

    suspend fun deleteConversation(cascadeId: String) {
        val body = buildJsonObject { put("cascadeId", cascadeId) }.toString()
        client.unary(service, "DeleteCascadeTrajectory", body)
    }

    suspend fun updateAnnotations(
        cascadeId: String,
        pinned: Boolean? = null,
        archived: Boolean? = null,
        title: String? = null,
    ) {
        val body = buildJsonObject {
            put("cascadeId", cascadeId)
            put("mergeAnnotations", true)
            putJsonObject("annotations") {
                if (pinned != null) put("pinned", pinned)
                if (archived != null) put("archived", archived)
                if (title != null) put("title", title)
            }
        }.toString()
        client.unary(service, "UpdateConversationAnnotations", body)
    }

    suspend fun respondToInteraction(
        cascadeId: String,
        trajectoryId: String,
        interaction: PendingInteraction,
        allow: Boolean,
    ) {
        val body = buildJsonObject {
            put("cascadeId", cascadeId)
            putJsonObject("interaction") {
                put("trajectoryId", trajectoryId)
                put("stepIndex", interaction.stepIndex)
                when (interaction.kind) {
                    InteractionKind.PERMISSION -> putJsonObject("permission") {
                        put("allow", allow)
                    }
                    InteractionKind.RUN_COMMAND -> putJsonObject("runCommand") {
                        put("confirm", allow)
                        interaction.proposedCommand?.let {
                            put("proposedCommandLine", it)
                            put("submittedCommandLine", it)
                        }
                    }
                    InteractionKind.FILE_PERMISSION -> putJsonObject("filePermission") {
                        put("allow", allow)
                        interaction.fileUri?.let { put("absolutePathUri", it) }
                    }
                    InteractionKind.MCP -> putJsonObject("mcp") {
                        put("confirm", allow)
                    }
                    InteractionKind.APPROVAL -> putJsonObject("approvalInteraction") {
                        put("confirm", allow)
                    }
                }
            }
        }.toString()
        client.unary(service, "HandleCascadeUserInteraction", body)
    }

    fun streamAgentState(conversationId: String): Flow<AgentStreamEvent> {
        val body = buildJsonObject {
            put("conversationId", conversationId)
            put("subscriberId", UUID.randomUUID().toString())
        }.toString()
        return client.serverStream(service, "StreamAgentStateUpdates", body).map { envelope ->
            val update = envelope.obj("update") ?: JsonObject(emptyMap())
            val trajectoryId = update.str("trajectoryId", "trajectory_id").orEmpty()
            val status = update.str("status").orEmpty()
            val fullyIdle = update.bool("fullyIdle", "fully_idle") ?: false
            val stepsUpdate = update
                .obj("mainTrajectoryUpdate", "main_trajectory_update")
                ?.obj("stepsUpdate", "steps_update")
            val totalLength = stepsUpdate?.int("totalLength", "total_length") ?: 0
            val indices = stepsUpdate?.arr("indices")
            val rawSteps = stepsUpdate?.arr("steps")

            val pairs = mutableListOf<Pair<Int, ChatStep?>>()
            if (rawSteps != null) {
                for (i in 0 until rawSteps.size) {
                    val stepObj = rawSteps[i] as? JsonObject ?: continue
                    val idx = (indices?.getOrNull(i) as? JsonPrimitive)?.intOrNull ?: i
                    pairs.add(idx to parseChatStep(idx, stepObj))
                }
            }

            AgentStreamEvent(
                trajectoryId = trajectoryId,
                status = status,
                fullyIdle = fullyIdle,
                totalLength = totalLength,
                indexedSteps = pairs,
            )
        }
    }
}
