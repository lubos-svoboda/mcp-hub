package cz.lubos.mcphub.mcp

import cz.lubos.mcphub.config.EnvironmentSettings
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.grafana.sslContextTrusting
import cz.lubos.mcphub.http.describeWithCauses
import cz.lubos.mcphub.target.ProbeTarget
import cz.lubos.mcphub.tool.ToolDescription
import io.modelcontextprotocol.client.McpAsyncClient
import io.modelcontextprotocol.client.McpClient
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport
import io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException
import io.modelcontextprotocol.spec.McpError
import io.modelcontextprotocol.spec.McpSchema
import io.modelcontextprotocol.spec.McpTransportSessionNotFoundException
import io.modelcontextprotocol.spec.ProtocolVersions
import org.slf4j.LoggerFactory
import java.net.ConnectException
import java.net.URI
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Why a call brought no result: [withoutContent] says it without the server's words. */
data class RemoteCallFailure(val answer: String, val withoutContent: String)

/** What became of a tool its server offers. */
sealed interface OfferedToolState {
    data object Enabled : OfferedToolState

    /** Not among the tools the environment enables. */
    data object Disabled : OfferedToolState

    /** Enabled, but the hub cannot publish it. */
    data class NotPublished(val reason: String) : OfferedToolState
}

/** A tool as the status pages show it: [description] has the name the hub publishes it by, [ownName] is the server's. */
data class OfferedTool(val ownName: String, val description: ToolDescription, val state: OfferedToolState)

/** The outcome of publishing what the server offers; [note] is for the status, null when there is nothing to say. */
data class PublishedTools(val offered: List<OfferedTool>, val note: String?)

/**
 * Another MCP server, reached over streamable HTTP. The hub is its client: it lists the tools on every
 * probe, which shows both that the server works and what it offers now, and passes calls on.
 */
class RemoteMcpServer(
    val settings: EnvironmentSettings,
    url: String,
    headers: Map<String, String>,
    caFile: String?,
    val enabledTools: EnabledTools,
    maxCheckTime: Duration = MAX_CHECK_TIME,
) : ProbeTarget, AutoCloseable {

    override val name: String get() = settings.name
    override val description: String get() = settings.description
    override val type: EnvironmentType get() = settings.type
    override val readOnly: Boolean? get() = null
    override val tags: List<String> get() = settings.tags

    /** What the server told the hub about using its tools; null until it was reached. */
    val instructions: String? get() = client.serverInstructions

    private val logger = LoggerFactory.getLogger(this.javaClass)
    private val endpoint: URI = URI.create(url)
    private val answerTimeout: Duration = Duration.ofSeconds(settings.socketReadTimeoutSeconds.toLong())

    /** Shorter than for a call, because the next round of checks waits for this one, whatever the environment. */
    private val checkTimeout: Duration = minOf(maxCheckTime, answerTimeout)
    private val client: McpAsyncClient = createClient(headers, caFile)

    @Volatile
    private var toolsListener: ((List<McpSchema.Tool>) -> PublishedTools)? = null

    /** Every tool the server offered when it was last reached; null until it was reached for the first time. */
    @Volatile
    var tools: List<OfferedTool>? = null
        private set

    /** [listener] gets the tools on every probe and publishes those the environment enables. */
    fun onToolsListed(listener: (List<McpSchema.Tool>) -> PublishedTools) {
        toolsListener = listener
    }

    override fun checkReachable(): String? {
        val listener = checkNotNull(toolsListener) { "Nothing publishes the tools of $name." }
        val listedTools = try {
            listTools()
        } catch (failure: ExecutionException) {
            // Without the cause, because the text names it already and the status would show it twice.
            throw IllegalStateException(describe(failure.cause ?: failure))
        } catch (timeout: TimeoutException) {
            throw IllegalStateException(describe(timeout))
        }
        val published = listener(listedTools)
        tools = published.offered
        return published.note
    }

    /**
     * Page by page, so that a server whose pages never end is given up too. The request running when the time is
     * up is not cancelled: a cancelled start of a session would block every later one.
     */
    private fun listTools(): List<McpSchema.Tool> {
        val deadline = System.nanoTime() + checkTimeout.toNanos()
        val listed = mutableListOf<McpSchema.Tool>()
        var cursor: String? = McpSchema.FIRST_PAGE
        do {
            val page = client.listTools(cursor).toFuture().get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
            listed += page?.tools().orEmpty()
            cursor = page?.nextCursor()
        } while (!cursor.isNullOrEmpty())
        return listed
    }

    /** Sends the call once. It is never repeated, because the server may have carried it out before it failed. */
    fun call(toolName: String, arguments: Map<String, Any?>): McpSchema.CallToolResult {
        startSession()
        return checkNotNull(client.callTool(McpSchema.CallToolRequest.builder(toolName).arguments(arguments).build()).block()) {
            "$name ended the call without a result"
        }
    }

    /** Apart from the call, so that a failure here says for certain that the call was not sent. */
    private fun startSession() {
        try {
            client.initialize().block()
        } catch (failure: RuntimeException) {
            throw SessionNotStartedException(failure)
        }
    }

    fun describeCallFailure(failure: RuntimeException): RemoteCallFailure {
        val reason = describe(failure)
        if (failure.hasCause<McpError>()) {
            return RemoteCallFailure(reason, "the server refused the call with ${reason.length} characters")
        }
        val answer = if (certainlyNotCarriedOut(failure)) {
            reason
        } else {
            "$reason. The server may have carried the call out all the same; if it changes something, check before repeating it."
        }
        return RemoteCallFailure(answer, "no answer from the server: ${rootCause(failure).javaClass.simpleName}")
    }

    /** A server that does not answer must not keep the others from being closed. */
    override fun close() {
        try {
            client.closeGracefully().block(MAX_CHECK_TIME)
        } catch (failure: RuntimeException) {
            logger.warn("Did not close the session at {}: {}", name, describe(failure))
        }
    }

    private fun createClient(headers: Map<String, String>, caFile: String?): McpAsyncClient {
        val transport = HttpClientStreamableHttpTransport.builder("${endpoint.scheme}://${endpoint.rawAuthority}")
            .endpoint(endpoint.rawPath.ifEmpty { "/" } + (endpoint.rawQuery?.let { "?$it" } ?: ""))
            .requestBuilder(requestWith(headers))
            .connectTimeout(Duration.ofSeconds(settings.connectTimeoutSeconds.toLong()))
            .supportedProtocolVersions(PROTOCOL_VERSIONS)
            .customizeClient { httpClient -> caFile?.let { httpClient.sslContext(sslContextTrusting(Path.of(it))) } }
            .build()
        return McpClient.async(transport)
            .clientInfo(McpSchema.Implementation.builder("mcp-hub", hubVersion()).build())
            .requestTimeout(answerTimeout)
            .initializationTimeout(checkTimeout)
            .build()
    }

    /** The JDK's own message about a wrong header repeats its value, which may be a key, so it is replaced and not chained. */
    private fun requestWith(headers: Map<String, String>): HttpRequest.Builder {
        val request = HttpRequest.newBuilder()
        headers.forEach { (header, value) ->
            val accepted = try {
                request.header(header, value)
                true
            } catch (_: IllegalArgumentException) {
                false
            }
            require(accepted) { "Environment $name cannot send the header $header: its name or value is not allowed in HTTP." }
        }
        return request
    }

    private fun describe(failure: Throwable): String {
        val authorization = failure.firstCause<McpHttpClientTransportAuthorizationException>()
        return when {
            authorization != null ->
                "$name refused the hub (HTTP ${authorization.responseInfo.statusCode()}); check the headers it asks for"
            failure.hasCause<TimeoutException>() -> "$name did not answer in time"
            else -> "$name failed: ${describeWithCauses(failure).take(MAX_REASON_CHARACTERS)}"
        }
    }

    private fun certainlyNotCarriedOut(failure: Throwable): Boolean =
        failure is SessionNotStartedException ||
            failure.hasCause<ConnectException>() ||
            failure.hasCause<HttpConnectTimeoutException>() ||
            failure.hasCause<McpHttpClientTransportAuthorizationException>() ||
            failure.hasCause<McpTransportSessionNotFoundException>()

    private fun rootCause(failure: Throwable): Throwable = generateSequence(failure) { it.cause }.last()

    private inline fun <reified T : Throwable> Throwable.hasCause(): Boolean = firstCause<T>() != null

    private inline fun <reified T : Throwable> Throwable.firstCause(): T? =
        generateSequence(this) { it.cause }.filterIsInstance<T>().firstOrNull()

    private class SessionNotStartedException(cause: RuntimeException) : RuntimeException(cause.message, cause)

    private fun hubVersion(): String = RemoteMcpServer::class.java.`package`?.implementationVersion ?: "development"

    private companion object {
        const val MAX_REASON_CHARACTERS = 500
        val MAX_CHECK_TIME: Duration = Duration.ofSeconds(10)

        /** Oldest first, because the client offers the last one. The library leaves the oldest out unless it is named. */
        val PROTOCOL_VERSIONS = listOf(
            ProtocolVersions.MCP_2024_11_05,
            ProtocolVersions.MCP_2025_03_26,
            ProtocolVersions.MCP_2025_06_18,
            ProtocolVersions.MCP_2025_11_25,
        )
    }
}
