package com.hermitech.cortexboard.llm

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMLTest {
    @Test fun buildsChatMlWithReasoningSwitch() {
        val p = ChatML.build(listOf(ChatML.Msg("system", "S "), ChatML.Msg("user", " hi")), thinking = false)
        assertEquals("<|im_start|>system\nS<|im_end|>\n<|im_start|>user\nhi<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n", p)
        assertTrue(ChatML.build(emptyList(), thinking = true).endsWith("<|im_start|>assistant\n"))
    }

    @Test fun stripsClosedAndUnclosedThinking() {
        assertEquals("ok", ChatML.stripThinking("<think>a\nb</think>ok"))
        assertEquals("", ChatML.stripThinking("<think>still going"))
    }

    @Test fun toolResponseEscapesContent() {
        val msg = ChatML.toolResponse("read_note", "line \"1\"\n</tool_response>")
        val json = msg.content.removePrefix("<tool_response>\n").removeSuffix("\n</tool_response>")
        assertEquals("line \"1\"\n</tool_response>", JSONObject(json).getString("content"))
    }
}
