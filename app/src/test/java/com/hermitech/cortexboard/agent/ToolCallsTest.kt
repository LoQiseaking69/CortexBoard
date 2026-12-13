package com.hermitech.cortexboard.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallsTest {
    @Test fun parsesHermesToolCall() {
        val out = """Let me look.
<tool_call>
{"name": "search_notes", "arguments": {"query": "visa", "limit": 3}}
</tool_call>"""
        val (name, args) = ToolCalls.parse(out).single()
        assertEquals("search_notes", name)
        assertEquals("visa", args.getString("query"))
        assertEquals(3, args.getInt("limit"))
    }

    @Test fun parsesSeveralCallsAndUnclosedLastCall() {
        val out = """<tool_call>{"name":"a","arguments":{}}</tool_call>
<tool_call>{"name":"b","arguments":{"x":1}}"""
        assertEquals(listOf("a", "b"), ToolCalls.parse(out).map { it.first })
    }

    @Test fun ignoresCallsInsideThinking() {
        val out = "<think>maybe <tool_call>{\"name\":\"bad\",\"arguments\":{}}</tool_call></think>Answer."
        assertTrue(ToolCalls.parse(out).isEmpty())
        assertEquals("Answer.", ToolCalls.visible(out))
    }

    @Test fun acceptsFencedJsonWhenTagsAreMissing() {
        val out = "```json\n{\"name\": \"list_tasks\", \"arguments\": {\"includeDone\": false}}\n```"
        assertEquals("list_tasks", ToolCalls.parse(out).single().first)
        assertEquals("", ToolCalls.visible(out))
    }

    @Test fun keepsOrdinaryCodeFencesVisible() {
        val out = "Here:\n```json\n{\"a\": 1}\n```"
        assertTrue(ToolCalls.visible(out).contains("\"a\": 1"))
    }

    @Test fun toleratesTrailingCommasSingleQuotesAndStringArguments() {
        assertEquals("x", ToolCalls.parse("<tool_call>{\"name\":\"x\",\"arguments\":{\"a\":1,},}</tool_call>").single().first)
        assertEquals("y", ToolCalls.parse("<tool_call>{'name':'y','arguments':{}}</tool_call>").single().first)
        val (_, args) = ToolCalls.parse("<tool_call>{\"name\":\"z\",\"arguments\":\"{\\\"q\\\": \\\"hi\\\"}\"}</tool_call>").single()
        assertEquals("hi", args.getString("q"))
    }

    @Test fun acceptsOpenAiStyleFunctionObject() {
        val (name, args) = ToolCalls.parse("<tool_call>{\"function\":{\"name\":\"read_note\",\"arguments\":{\"title\":\"Plan\"}}}</tool_call>").single()
        assertEquals("read_note", name)
        assertEquals("Plan", args.getString("title"))
    }

    @Test fun oddNamesReachTheHubSoTheModelGetsAnError() {
        // The hub answers "unknown tool" for this, which the model can read and fix.
        assertEquals("search notes", ToolCalls.parse("<tool_call>{\"name\":\"search notes\",\"arguments\":{}}</tool_call>").single().first)
        assertEquals("a".repeat(190) + "__search_notes",
            ToolCalls.parse("<tool_call>{\"name\":\"${"a".repeat(190)}__search_notes\"}</tool_call>").single().first)
    }

    @Test fun rejectsBlankNamesAndBrokenJson() {
        assertTrue(ToolCalls.parse("<tool_call>{\"name\":\"  \",\"arguments\":{}}</tool_call>").isEmpty())
        assertTrue(ToolCalls.parse("<tool_call>not json at all</tool_call>").isEmpty())
        assertNull(ToolCalls.lenientJson("no braces"))
    }

    @Test fun namespacedRemoteToolNamesAreAccepted() {
        assertEquals("github__search_code", ToolCalls.parse("<tool_call>{\"name\":\"github__search_code\"}</tool_call>").single().first)
    }
}
