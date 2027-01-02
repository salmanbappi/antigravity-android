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
    fun parsesConversationSummariesNewestFirst() {
        val raw = """
            {
              "trajectorySummaries": {
                "old": {
                  "summary": "Older chat",
                  "stepCount": 4,
                  "status": "CASCADE_RUN_STATUS_IDLE",
                  "lastModifiedTime": "2027-01-01T10:00:00Z",
                  "workspaces": [{"workspaceFolderAbsoluteUri": "file:///work/Alpha"}]
                },
                "new": {
                  "summary": "Newer chat",
                  "step_count": 9,
                  "status": "CASCADE_RUN_STATUS_RUNNING",
                  "last_modified_time": "2027-01-02T12:00:00Z",
                  "workspaces": [{"workspace_folder_absolute_uri": "file:///work/Beta"}]
                }
              }
            }
        """.trimIndent()
        val parsed = parseConversationSummaries(json.parseToJsonElement(raw).jsonObject)
        assertEquals(2, parsed.size)
        assertEquals("new", parsed[0].id)
        assertEquals("Beta", parsed[0].projectLabel)
        assertTrue(parsed[0].isRunning)
        assertEquals("old", parsed[1].id)
        assertEquals("Alpha", parsed[1].projectLabel)
    }

    @Test
    fun parsesUserAndAgentSteps() {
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
    }
}
