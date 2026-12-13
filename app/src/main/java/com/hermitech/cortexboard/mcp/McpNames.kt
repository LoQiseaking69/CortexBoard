package com.hermitech.cortexboard.mcp

import java.net.URI

object McpNames {
    fun slug(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "server" }

    /**
     * One distinct namespace per server. Two uplinks whose names slug the same ("My Server",
     * "my-server") used to overwrite each other silently; the later ones now get _2, _3 ...
     */
    fun uniqueSlugs(names: List<String>): List<String> {
        val used = mutableSetOf<String>()
        return names.map { n ->
            val base = slug(n)
            var s = base
            var i = 2
            while (!used.add(s)) s = "${base}_${i++}"
            s
        }
    }
}

/**
 * Uplink addresses. Matches res/xml/network_security.xml: HTTPS anywhere, plain HTTP only to
 * this device. Checked when adding an uplink and again before every request, so a bad URL
 * gives a clear message instead of a platform cleartext error.
 */
object UplinkUrl {
    /** Null when the URL is acceptable, otherwise a short reason. */
    fun problem(url: String): String? {
        val u = runCatching { URI(url.trim()) }.getOrNull() ?: return "not a valid URL"
        val scheme = u.scheme?.lowercase() ?: return "URL needs https://"
        val host = u.host?.lowercase() ?: return "URL has no host"
        if (u.userInfo != null) return "put credentials in the token field, not the URL"
        return when (scheme) {
            "https" -> null
            "http" -> if (host == "127.0.0.1" || host == "localhost") null else "use https:// (plain http only to 127.0.0.1)"
            else -> "URL needs https://"
        }
    }
}
