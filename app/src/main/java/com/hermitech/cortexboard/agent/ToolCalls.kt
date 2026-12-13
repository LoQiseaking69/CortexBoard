package com.hermitech.cortexboard.agent

import com.hermitech.cortexboard.llm.ChatML
import org.json.JSONObject

/**
 * Parses the model's Hermes-style `<tool_call>` output. Kept free of Android and engine
 * types so it can be unit tested on the JVM.
 */
object ToolCalls {
    // NB: Android's ICU regex engine requires literal braces/brackets to be escaped.
    private val CALL = Regex("<tool_call>\\s*(.*?)\\s*(</tool_call>|$)", RegexOption.DOT_MATCHES_ALL)
    private val CALL_BLOCK = Regex("<tool_call>.*?(</tool_call>|$)", RegexOption.DOT_MATCHES_ALL)
    private val FENCE = Regex("```(?:json)?\\s*(\\{.*?\\})\\s*```", RegexOption.DOT_MATCHES_ALL)
    private val TRAILING_COMMA = Regex(",\\s*([\\}\\]])")

    /** Text to show the user: reasoning and tool-call blocks removed. */
    fun visible(raw: String): String = ChatML.stripThinking(raw).replace(CALL_BLOCK, "")
        .replace(FENCE) { m -> if (m.groupValues[1].contains("\"name\"")) "" else m.value }.trim()

    /** Parses a JSON object, tolerating trailing commas, single quotes and surrounding junk. */
    fun lenientJson(text: String): JSONObject? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        var body = text.substring(start, end + 1)
        runCatching { return JSONObject(body) }
        body = body.replace(TRAILING_COMMA, "$1")
        runCatching { return JSONObject(body) }
        if (!body.contains('"')) runCatching { return JSONObject(body.replace('\'', '"')) }
        return null
    }

    fun parse(text: String): List<Pair<String, JSONObject>> {
        val clean = ChatML.stripThinking(text)
        val blocks = CALL.findAll(clean).map { it.groupValues[1] }.toMutableList()
        // some small-model outputs drop the tags and emit a fenced json call instead
        if (blocks.isEmpty()) FENCE.findAll(clean).forEach { blocks += it.groupValues[1] }
        return blocks.mapNotNull { b ->
            val o = lenientJson(b) ?: return@mapNotNull null
            val name = o.optString("name").ifBlank { o.optJSONObject("function")?.optString("name").orEmpty() }.trim()
            // Any non-blank name goes on to the hub: an unknown one comes back as a tool error the
            // model can read and correct, rather than silently ending the turn.
            if (name.isEmpty()) return@mapNotNull null
            val rawArgs = o.opt("arguments") ?: o.opt("parameters") ?: o.optJSONObject("function")?.opt("arguments")
            val args = when (rawArgs) {
                is JSONObject -> rawArgs
                is String -> lenientJson(rawArgs) ?: JSONObject()
                else -> JSONObject()
            }
            name to args
        }
    }
}
