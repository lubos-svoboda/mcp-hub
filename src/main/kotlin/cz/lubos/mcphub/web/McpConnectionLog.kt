package cz.lubos.mcphub.web

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpMethod
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.util.ContentCachingRequestWrapper

/**
 * Logs every MCP client as it connects, with all it says about itself and the ID of its session. A tool call's
 * lines carry the session's ID shortened, so this line tells whose they are. Neither Spring AI nor the MCP SDK
 * says when a session starts, so the line comes from the initialize request and the session ID the server
 * answers it with. Reading them must never fail the request; a client that sends something unexpected is only
 * not logged.
 */
@Component
class McpConnectionLog(
    @Value("\${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") private val mcpEndpoint: String,
) : OncePerRequestFilter() {

    private val logger = LoggerFactory.getLogger(this.javaClass)

    /** Only an initialize request comes without a session; every later request names its session. */
    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        request.method != HttpMethod.POST.name() || request.requestURI != mcpEndpoint || request.getHeader(SESSION_HEADER) != null

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val cached = ContentCachingRequestWrapper(request, MAX_REQUEST_BYTES)
        chain.doFilter(cached, response)
        try {
            val session = response.getHeader(SESSION_HEADER) ?: return
            describeConnection(cached.contentAsByteArray)?.let { logger.info("MCP session {} connected: {}", session, it) }
        } catch (failure: Exception) {
            logger.debug("A connecting MCP client could not be described: {}", failure.toString())
        }
    }

    private companion object {
        const val SESSION_HEADER = "Mcp-Session-Id"

        /** An initialize request is a few hundred bytes; a tool call can be large and needs no copy beyond this. */
        const val MAX_REQUEST_BYTES = 64 * 1024
    }
}

private val JSON = ObjectMapper()

/**
 * What a client says about itself in its initialize request: "Claude Code 2.1.341 (claude-code), protocol 2025-11-25,
 * capabilities: roots, elicitation"; null for any other request.
 */
internal fun describeConnection(body: ByteArray): String? {
    if (body.isEmpty()) return null
    val request = JSON.readTree(body)
    if (request?.path("method")?.asText() != "initialize") return null
    val parameters = request.path("params")
    val client = parameters.path("clientInfo")
    val name = client.text("name")
    val title = client.text("title")
    val shownName = listOfNotNull(title ?: name, client.text("version")).joinToString(" ").ifEmpty { "a client that did not name itself" }
    val capabilities = parameters.path("capabilities").fieldNames().asSequence().toList()
    return buildString {
        append(shownName)
        if (title != null && name != null && name != title) append(" (").append(name).append(')')
        parameters.text("protocolVersion")?.let { append(", protocol ").append(it) }
        append(", capabilities: ").append(capabilities.joinToString(", ").ifEmpty { "none" })
    }
}

private fun JsonNode.text(field: String): String? = path(field).takeIf { it.isTextual }?.asText()?.takeIf(String::isNotBlank)
