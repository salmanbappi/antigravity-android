package com.agy.hybrid.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

data class ConversationSummary(
    val id: String,
    val title: String,
    val stepCount: Int,
    val status: String,
    val lastModifiedTime: String,
    val workspaceUri: String?,
    val branchName: String?,
    val cloud: Boolean,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val starred: Boolean = false,
) {
    val isRunning: Boolean
        get() = status.contains("RUNNING", ignoreCase = true) ||
            status.contains("EXECUTING", ignoreCase = true)

    val projectLabel: String
        get() {
            val raw = workspaceUri?.trimEnd('/') ?: return if (cloud) "Cloud" else "General"
            val slash = raw.lastIndexOf('/')
            return if (slash >= 0 && slash < raw.length - 1) raw.substring(slash + 1) else raw
        }
}

data class WorkspaceItem(
    val uri: String,
    val gitRootUri: String?,
) {
    val name: String
        get() {
            val trimmed = uri.trimEnd('/')
            val slash = trimmed.lastIndexOf('/')
            return if (slash >= 0 && slash < trimmed.length - 1) trimmed.substring(slash + 1) else trimmed
        }
}

data class ModelOption(
    val label: String,
    val modelId: String,
    val isRecommended: Boolean,
    val disabled: Boolean,
    val rawModelOrAlias: JsonObject?,
)

enum class InteractionKind {
    PERMISSION,
    RUN_COMMAND,
    FILE_PERMISSION,
    MCP,
    APPROVAL,
}

data class PendingInteraction(
    val kind: InteractionKind,
    val stepIndex: Int,
    val title: String,
    val detail: String,
    val proposedCommand: String? = null,
    val fileUri: String? = null,
)

enum class StepKind {
    USER,
    AGENT,
    NOTIFY,
    TOOL,
    ERROR,
    OTHER,
}

data class ChatStep(
    val index: Int,
    val kind: StepKind,
    val text: String,
    val thinking: String = "",
    val label: String = "",
    val status: String = "",
    val pendingInteraction: PendingInteraction? = null,
)

internal fun JsonObject.str(camel: String, snake: String = camel): String? =
    (this[camel] ?: this[snake])?.asStringOrNull()

internal fun JsonObject.int(camel: String, snake: String = camel): Int? =
    (this[camel] ?: this[snake])?.asIntOrNull()

internal fun JsonObject.bool(camel: String, snake: String = camel): Boolean? =
    (this[camel] ?: this[snake])?.asBoolOrNull()

internal fun JsonObject.obj(camel: String, snake: String = camel): JsonObject? =
    (this[camel] ?: this[snake]) as? JsonObject

internal fun JsonObject.arr(camel: String, snake: String = camel): JsonArray? =
    (this[camel] ?: this[snake]) as? JsonArray

private fun JsonElement.asStringOrNull(): String? =
    (this as? JsonPrimitive)?.contentOrNull

private fun JsonElement.asIntOrNull(): Int? =
    (this as? JsonPrimitive)?.intOrNull ?: (this as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

private fun JsonElement.asBoolOrNull(): Boolean? =
    (this as? JsonPrimitive)?.booleanOrNull ?: (this as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

private fun parsePendingInteraction(index: Int, stepObj: JsonObject, fallbackDetail: String): PendingInteraction? {
    val req = stepObj.obj("requestedInteraction", "requested_interaction") ?: return null
    req.obj("permission")?.let { perm ->
        val action = perm.str("actionDescription", "action_description") ?: "Permission requested"
        val reason = perm.str("reason").orEmpty().ifBlank { fallbackDetail }
        return PendingInteraction(
            kind = InteractionKind.PERMISSION,
            stepIndex = index,
            title = action,
            detail = reason,
        )
    }
    req.obj("runCommand", "run_command")?.let {
        return PendingInteraction(
            kind = InteractionKind.RUN_COMMAND,
            stepIndex = index,
            title = "Approve command",
            detail = fallbackDetail,
            proposedCommand = fallbackDetail.ifBlank { null },
        )
    }
    req.obj("filePermission", "file_permission")?.let { fp ->
        val uri = fp.str("absolutePathUri", "absolute_path_uri")
        return PendingInteraction(
            kind = InteractionKind.FILE_PERMISSION,
            stepIndex = index,
            title = "File access requested",
            detail = uri ?: fallbackDetail,
            fileUri = uri,
        )
    }
    req.obj("mcp")?.let {
        return PendingInteraction(
            kind = InteractionKind.MCP,
            stepIndex = index,
            title = "Approve MCP call",
            detail = fallbackDetail,
        )
    }
    req.obj("approvalInteraction", "approval_interaction")?.let {
        return PendingInteraction(
            kind = InteractionKind.APPROVAL,
            stepIndex = index,
            title = "Approval required",
            detail = fallbackDetail,
        )
    }
    return null
}

/** Maps a decoded `gemini_coder.Step` JSON object into a UI-ready [ChatStep]. */
fun parseChatStep(index: Int, stepObj: JsonObject): ChatStep? {
    val type = stepObj.str("type").orEmpty()
    val status = stepObj.str("status").orEmpty()

    stepObj.obj("userInput", "user_input")?.let { input ->
        val itemText = input.arr("items")
            ?.mapNotNull { el -> (el as? JsonObject)?.str("text") }
            ?.filter { it.isNotBlank() }
            ?.joinToString("\n")
            .orEmpty()
        val text = input.str("userResponse", "user_response")
            ?.takeIf { it.isNotBlank() }
            ?: input.str("query")?.takeIf { it.isNotBlank() }
            ?: itemText
        if (text.isBlank()) return null
        return ChatStep(index = index, kind = StepKind.USER, text = text, status = status)
    }

    stepObj.obj("plannerResponse", "planner_response")?.let { reply ->
        val text = reply.str("modifiedResponse", "modified_response")
            ?.takeIf { it.isNotBlank() }
            ?: reply.str("response").orEmpty()
        val thinking = reply.str("thinking").orEmpty()
        val toolCount = reply.arr("toolCalls", "tool_calls")?.size ?: 0
        if (text.isBlank() && thinking.isBlank() && toolCount == 0) return null
        val label = if (toolCount > 0) "$toolCount tool call(s)" else ""
        return ChatStep(
            index = index,
            kind = StepKind.AGENT,
            text = text,
            thinking = thinking,
            label = label,
            status = status,
        )
    }

    stepObj.obj("notifyUser", "notify_user")?.let { notify ->
        val text = notify.str("notificationContent", "notification_content").orEmpty()
        val interaction = parsePendingInteraction(index, stepObj, text)
        if (text.isBlank() && interaction == null) return null
        return ChatStep(
            index = index,
            kind = StepKind.NOTIFY,
            text = text,
            status = status,
            pendingInteraction = interaction,
        )
    }

    stepObj.obj("errorMessage", "error_message")?.let { err ->
        val msg = err.str("userMessage", "user_message")
            ?: err.obj("error")?.str("shortError", "short_error")
            ?: err.obj("error")?.str("userErrorMessage", "user_error_message")
            ?: err.toString()
        return ChatStep(index = index, kind = StepKind.ERROR, text = msg, status = status)
    }

    stepObj.obj("runCommand", "run_command")?.let { cmd ->
        val summary = cmd.str("commandLine", "command_line") ?: cmd.str("command") ?: "Command"
        return ChatStep(
            index = index,
            kind = StepKind.TOOL,
            text = summary,
            label = "run_command",
            status = status,
            pendingInteraction = parsePendingInteraction(index, stepObj, summary),
        )
    }

    stepObj.obj("codeAction", "code_action")?.let { action ->
        val target = action.str("description")
            ?: action.obj("actionSpec", "action_spec")?.str("description")
            ?: "Code edit"
        return ChatStep(
            index = index,
            kind = StepKind.TOOL,
            text = target,
            label = "code_action",
            status = status,
            pendingInteraction = parsePendingInteraction(index, stepObj, target),
        )
    }

    stepObj.obj("viewFile", "view_file")?.let { vf ->
        val uri = vf.str("absolutePathUri", "absolute_path_uri") ?: "file"
        val start = vf.int("startLine", "start_line")
        val end = vf.int("endLine", "end_line")
        val range = if (start != null && end != null && end > 0) " ($start-$end)" else ""
        return ChatStep(
            index = index,
            kind = StepKind.TOOL,
            text = "$uri$range",
            label = "view_file",
            status = status,
            pendingInteraction = parsePendingInteraction(index, stepObj, uri),
        )
    }

    stepObj.obj("writeToFile", "write_to_file")?.let { wf ->
        val uri = wf.str("targetFileUri", "target_file_uri") ?: "file"
        return ChatStep(
            index = index,
            kind = StepKind.TOOL,
            text = uri,
            label = "write_to_file",
            status = status,
            pendingInteraction = parsePendingInteraction(index, stepObj, uri),
        )
    }

    stepObj.obj("listDirectory", "list_directory")?.let { ld ->
        val uri = ld.str("directoryPathUri", "directory_path_uri") ?: "directory"
        return ChatStep(
            index = index,
            kind = StepKind.TOOL,
            text = uri,
            label = "list_directory",
            status = status,
            pendingInteraction = parsePendingInteraction(index, stepObj, uri),
        )
    }

    stepObj.obj("grepSearch", "grep_search")?.let { gs ->
        val q = gs.str("query") ?: "search"
        return ChatStep(
            index = index,
            kind = StepKind.TOOL,
            text = "grep: $q",
            label = "grep_search",
            status = status,
            pendingInteraction = parsePendingInteraction(index, stepObj, q),
        )
    }

    stepObj.obj("find")?.let { f ->
        val pattern = f.str("pattern") ?: "*"
        return ChatStep(
            index = index,
            kind = StepKind.TOOL,
            text = "find: $pattern",
            label = "find",
            status = status,
            pendingInteraction = parsePendingInteraction(index, stepObj, pattern),
        )
    }

    stepObj.obj("searchWeb", "search_web")?.let { sw ->
        val q = sw.str("query") ?: "web search"
        return ChatStep(index = index, kind = StepKind.TOOL, text = "web: $q", label = "search_web", status = status)
    }

    stepObj.obj("readUrlContent", "read_url_content")?.let { ru ->
        val url = ru.str("url") ?: "url"
        return ChatStep(index = index, kind = StepKind.TOOL, text = url, label = "read_url", status = status)
    }

    stepObj.obj("mcpTool", "mcp_tool")?.let { mcp ->
        val server = mcp.str("serverName", "server_name") ?: "mcp"
        val tool = mcp.obj("toolCall", "tool_call")?.str("name") ?: "tool"
        val summary = "$server.$tool"
        return ChatStep(
            index = index,
            kind = StepKind.TOOL,
            text = summary,
            label = "mcp_tool",
            status = status,
            pendingInteraction = parsePendingInteraction(index, stepObj, summary),
        )
    }

    val genericInteraction = parsePendingInteraction(index, stepObj, type)
    if (genericInteraction != null) {
        return ChatStep(
            index = index,
            kind = StepKind.TOOL,
            text = genericInteraction.detail.ifBlank { genericInteraction.title },
            label = "approval",
            status = status,
            pendingInteraction = genericInteraction,
        )
    }

    if (type.isNotBlank()) {
        val compact = type.removePrefix("CORTEX_STEP_TYPE_").lowercase().replace('_', ' ')
        return ChatStep(index = index, kind = StepKind.OTHER, text = compact, status = status)
    }
    return null
}

fun parseConversationSummaries(root: JsonObject): List<ConversationSummary> {
    val map = root.obj("trajectorySummaries", "trajectory_summaries") ?: return emptyList()
    return map.entries.mapNotNull { (id, element) ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val ws = obj.arr("workspaces")?.firstOrNull() as? JsonObject
        val ann = obj.obj("annotations")
        val title = ann?.str("title")?.takeIf { it.isNotBlank() }
            ?: obj.str("summary")?.takeIf { it.isNotBlank() }
            ?: "Untitled"
        ConversationSummary(
            id = id,
            title = title,
            stepCount = obj.int("stepCount", "step_count") ?: 0,
            status = obj.str("status").orEmpty(),
            lastModifiedTime = obj.str("lastModifiedTime", "last_modified_time").orEmpty(),
            workspaceUri = ws?.str("workspaceFolderAbsoluteUri", "workspace_folder_absolute_uri"),
            branchName = ws?.str("branchName", "branch_name"),
            cloud = obj.bool("cloud") ?: false,
            pinned = ann?.bool("pinned") ?: false,
            archived = ann?.bool("archived") ?: false,
            starred = ann?.bool("starred") ?: false,
        )
    }.sortedWith(
        compareByDescending<ConversationSummary> { it.pinned }
            .thenByDescending { it.lastModifiedTime },
    )
}

fun parseWorkspaces(root: JsonObject): List<WorkspaceItem> {
    val arr = root.arr("workspaceInfos", "workspace_infos") ?: return emptyList()
    return arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val uri = obj.str("workspaceUri", "workspace_uri") ?: return@mapNotNull null
        WorkspaceItem(
            uri = uri,
            gitRootUri = obj.str("gitRootUri", "git_root_uri"),
        )
    }
}

fun parseModels(root: JsonObject): List<ModelOption> {
    val arr = root.arr("clientModelConfigs", "client_model_configs") ?: return emptyList()
    return arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val label = obj.str("label") ?: return@mapNotNull null
        ModelOption(
            label = label,
            modelId = obj.str("modelId", "model_id").orEmpty(),
            isRecommended = obj.bool("isRecommended", "is_recommended") ?: false,
            disabled = obj.bool("disabled") ?: false,
            rawModelOrAlias = obj.obj("modelOrAlias", "model_or_alias"),
        )
    }
}
