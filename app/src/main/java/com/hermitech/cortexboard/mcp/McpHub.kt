package com.hermitech.cortexboard.mcp

import com.hermitech.cortexboard.data.Store
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

data class ServerStatus(val name: String, val toolCount: Int, val error: String? = null)

/**
 * Aggregates the in-process vault server with any remote MCP servers the user registers.
 * Remote tools are namespaced "<server>__<tool>" so the model can't collide them with vault tools.
 */
class McpHub(private val store: Store, val vault: VaultMcpServer) {
    @Volatile private var remotes: Map<String, RemoteMcpClient> = emptyMap()
    private val _status = MutableStateFlow<List<ServerStatus>>(emptyList())
    val status: StateFlow<List<ServerStatus>> = _status
    @Volatile private var tools: List<McpTool> = emptyList()
    @Volatile private var ledger: Pair<McpToolProvider, Set<String>>? = null
    @Volatile private var routes: Map<String, Pair<McpToolProvider, String>> = emptyMap()
    // Network reads can't be interrupted, so refreshes don't hold a lock across them. Each one
    // builds its own result and only the newest refresh to finish may publish it.
    private val generation = AtomicLong()

    suspend fun refresh(): List<McpTool> = coroutineScope {
        val gen = generation.incrementAndGet()
        // Namespaces are assigned over every saved server, enabled or not, in a fixed order, so
        // disabling one server never shifts another server's prefix.
        val all = store.mcpServersSync().sortedBy { it.id }
        val slugById = all.zip(McpNames.uniqueSlugs(all.map { it.name })).associate { (cfg, slug) -> cfg.id to slug }
        val configs = all.filter { it.enabled }
        val previous = remotes
        val newRemotes = configs.associate { cfg ->
            val slug = slugById.getValue(cfg.id)
            slug to (previous[slug]?.takeIf { it.config == cfg } ?: RemoteMcpClient(cfg))
        }
        val local = vault.listTools()
        val newRoutes = local.associate { it.name to (vault as McpToolProvider to it.name) }.toMutableMap()
        var newLedger: Pair<McpToolProvider, Set<String>>? = null
        val statuses = mutableListOf(ServerStatus("vault (local)", local.size))
        val remoteTools = newRemotes.map { (slug, client) ->
            async {
                val r = withTimeoutOrNull(20_000) { runCatching { client.listTools() } }
                Triple(slug, client, r)
            }
        }.awaitAll().flatMap { (slug, client, r) ->
            val list = r?.getOrNull()
            if (list == null) {
                statuses += ServerStatus(client.name, 0, r?.exceptionOrNull()?.message ?: "timeout")
                emptyList()
            } else {
                statuses += ServerStatus(client.name, list.size)
                val names = list.map { it.name }.toSet()
                if (ToolPolicy.LEDGER_MARKER in names && newLedger == null) newLedger = client to names
                list.filter { ToolPolicy.visibleToBrain(it.name, names) }.map { t ->
                    val nsName = "${slug}__${t.name}"
                    newRoutes[nsName] = client to t.name
                    t.copy(name = nsName)
                }
            }
        }
        val result = local + remoteTools
        synchronized(this@McpHub) {
            if (gen == generation.get()) {
                remotes = newRemotes
                routes = newRoutes
                ledger = newLedger
                tools = result
                _status.value = statuses
            }
        }
        result
    }

    suspend fun tools(): List<McpTool> = if (tools.isEmpty()) refresh() else tools

    suspend fun call(name: String, args: JSONObject): McpResult {
        if (routes.isEmpty()) refresh()
        val (provider, real) = routes[name] ?: return McpResult("unknown tool '$name'. Available: ${routes.keys.joinToString()}", true)
        return provider.callTool(real, args)
    }

    /**
     * Calls the C-suite ledger for the CEO's own screen. Kept apart from [call], which the brain
     * uses, so a model can't approve a decision. Null when no uplink offers the tool.
     */
    suspend fun callLedger(tool: String, args: JSONObject): McpResult? =
        ledger?.takeIf { tool in it.second }?.first?.callTool(tool, args)

    fun ledgerOffers(tool: String): Boolean = ledger?.second?.contains(tool) == true

    companion object {
        fun slug(s: String) = McpNames.slug(s)
    }
}
