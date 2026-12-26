package com.vector.agent

import java.net.URI
import java.net.URISyntaxException

enum class ApiFormat { OPENAI, ANTHROPIC }

/** The exact address requests go to, worked out from whatever base URL the user pasted. */
data class Endpoint(val url: String, val host: String, val format: ApiFormat, val exposed: Boolean) {

    companion object {
        /** @param forced overrides the format guessed from the address. */
        fun resolve(input: String, forced: ApiFormat? = null): Endpoint? {
            var raw = input.trim()
            if (raw.isEmpty()) return null
            if ("://" !in raw) {
                val host = raw.substringBefore('/').substringBefore(':')
                raw = (if (isPrivateHost(host)) "http://" else "https://") + raw
            }
            val uri = try {
                URI(raw)
            } catch (_: URISyntaxException) {
                return null
            }
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            if (uri.port > 65_535) return null
            if (uri.rawUserInfo != null) return null // They wouldn't be sent, and it is better to say so than to drop them.

            val path = uri.rawPath.orEmpty().trimEnd('/')
            val format = forced
                ?: if (host == "api.anthropic.com" || path.endsWith("/messages")) ApiFormat.ANTHROPIC else ApiFormat.OPENAI
            val suffix = if (format == ApiFormat.ANTHROPIC) "/messages" else "/chat/completions"
            val fullPath = when {
                path.endsWith(suffix) -> path
                path.isEmpty() -> "/v1$suffix"
                format == ApiFormat.ANTHROPIC && !path.endsWith("/v1") -> "$path/v1$suffix"
                else -> path + suffix
            }
            val port = if (uri.port == -1) "" else ":${uri.port}"
            val query = uri.rawQuery?.let { "?$it" }.orEmpty()
            return Endpoint(
                url = "$scheme://$host$port$fullPath$query",
                host = host,
                format = format,
                exposed = scheme == "http" && !isPrivateHost(host),
            )
        }

        fun isPrivateHost(host: String): Boolean {
            val h = host.lowercase().trim('[', ']')
            if (':' in h) return h == "::1" || h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe80")
            val octets = h.split('.').map { it.toIntOrNull() }
            if (octets.size == 4 && octets.all { it != null && it in 0..255 }) {
                val a = octets[0]!!
                val b = octets[1]!!
                return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) ||
                    (a == 169 && b == 254) || (a == 100 && b in 64..127)
            }
            return '.' !in h || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".localhost")
        }
    }
}
