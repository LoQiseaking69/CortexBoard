package com.hermitech.cortexboard.mcp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpCoreTest {
    @Test fun resultRoundTripsText() {
        val r = McpResult("hello", isError = true)
        assertEquals(r, McpResult.fromJson(r.toJson()))
    }

    @Test fun resultReadsMixedContentAndStructuredFallback() {
        val o = JSONObject("""{"content":[{"type":"text","text":"a"},{"type":"image","data":"x"},{"type":"resource","resource":{"text":"r"}}]}""")
        assertEquals("a\n[image content]\nr", McpResult.fromJson(o).text)
        val s = JSONObject("""{"structuredContent":{"n":1}}""")
        assertEquals("{\"n\":1}", McpResult.fromJson(s).text)
        assertFalse(McpResult.fromJson(s).isError)
    }

    @Test fun schemaBuilderMarksRequiredFields() {
        val s = schema { str("title", "t", req = true); int("limit", "l"); strList("tags", "x"); enumStr("col", "c", listOf("TODO", "DONE")) }
        assertEquals("object", s.getString("type"))
        assertEquals("title", s.getJSONArray("required").getString(0))
        assertEquals(1, s.getJSONArray("required").length())
        assertEquals("array", s.getJSONObject("properties").getJSONObject("tags").getString("type"))
    }

    @Test fun jsonRpcShapes() {
        assertEquals("2.0", JsonRpc.request(1, "tools/list").getString("jsonrpc"))
        assertFalse(JsonRpc.notification("x").has("id"))
        assertTrue(JsonRpc.error(null, -32700, "parse").isNull("id"))
        assertEquals(-32601, JsonRpc.error(7, -32601, "nope").getJSONObject("error").getInt("code"))
    }

    @Test fun uniqueSlugsNeverCollide() {
        assertEquals(listOf("my_server", "my_server_2", "github", "server"), McpNames.uniqueSlugs(listOf("My Server", "my-server", "GitHub", "!!!")))
    }

    @Test fun uplinkUrlsMatchTheNetworkPolicy() {
        assertEquals(null, UplinkUrl.problem("https://mcp.example.com/mcp"))
        assertEquals(null, UplinkUrl.problem("http://127.0.0.1:3000/mcp"))
        assertEquals(null, UplinkUrl.problem(" http://localhost:8080/mcp "))
        listOf("http://example.com/mcp", "ftp://x/mcp", "example.com/mcp", "https://user:pw@x.com/mcp", "https://", "ht tp://x")
            .forEach { assertTrue(it, UplinkUrl.problem(it) != null) }
    }
}
