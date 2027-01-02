package com.agy.hybrid.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesConversationSummariesWithPinAndArchiveOrdering() {
        val raw = """
            {
              "trajectorySummaries": {
                "old": {
                  "summary": "Older chat",
                  "stepCount": 4,
                  "status": "CASCADE_RUN_STATUS_IDLE",
                  "lastModifiedTime": "2027-01-01T10:00:00Z",
                  "workspaces": [{"workspaceFolderAbsoluteUri": "file:///work/Alpha"}],
                  "annotations": {"pinned": true, "title": "Pinned Alpha"}
                },
                "new": {
                  "summary": "Newer chat",
                  "step_count": 9,
                  "status": "CASCADE_RUN_STATUS_RUNNING",
                  "last_modified_time": "2027-01-02T12:00:00Z",
                  "workspaces": [{"workspace_folder_absolute_uri": "file:///work/Beta"}],
                  "annotations": {"archived": true}
                }
              }
            }
        """.trimIndent()
        val parsed = parseConversationSummaries(json.parseToJsonElement(raw).jsonObject)
        assertEquals(2, parsed.size)
        assertEquals("old", parsed[0].id)
        assertEquals("Pinned Alpha", parsed[0].title)
        assertTrue(parsed[0].pinned)
        assertEquals("new", parsed[1].id)
        assertTrue(parsed[1].isRunning)
        assertTrue(parsed[1].archived)
    }

    @Test
    fun parsesUserAgentToolAndInteractionSteps() {
        val userObj = json.parseToJsonElement(
            """{"userInput":{"items":[{"text":"Fix desktop mode"}]}}""",
        ).jsonObject
        val userStep = parseChatStep(0, userObj)
        assertNotNull(userStep)
        assertEquals(StepKind.USER, userStep!!.kind)
        assertEquals("Fix desktop mode", userStep.text)

        val agentObj = json.parseToJsonElement(
            """{"plannerResponse":{"response":"Done","thinking":"Checked viewport"}}""",
        ).jsonObject
        val agentStep = parseChatStep(1, agentObj)
        assertNotNull(agentStep)
        assertEquals(StepKind.AGENT, agentStep!!.kind)
        assertEquals("Done", agentStep.text)
        assertEquals("Checked viewport", agentStep.thinking)

        val cmdApproval = json.parseToJsonElement(
            """{"runCommand":{"commandLine":"rm -rf build"},"requestedInteraction":{"runCommand":{}}}""",
        ).jsonObject
        val cmdStep = parseChatStep(2, cmdApproval)
        assertNotNull(cmdStep)
        assertEquals(StepKind.TOOL, cmdStep!!.kind)
        assertEquals(InteractionKind.RUN_COMMAND, cmdStep.pendingInteraction?.kind)
        assertEquals("rm -rf build", cmdStep.pendingInteraction?.proposedCommand)

        val mcpObj = json.parseToJsonElement(
            """{"mcpTool":{"serverName":"github","toolCall":{"name":"list_prs"}}}""",
        ).jsonObject
        val mcpStep = parseChatStep(3, mcpObj)
        assertEquals("github.list_prs", mcpStep?.text)
    }
}
