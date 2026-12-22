package cz.lubos.mcphub.mcp

import cz.lubos.mcphub.config.EnvironmentSettings
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.grafana.sslContextTrusting
import cz.lubos.mcphub.http.describeWithCauses
import cz.lubos.mcphub.target.ProbeTarget
import io.modelcontextprotocol.client.McpClient
import io.modelcontextprotocol.client.McpSyncClient
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport
import io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException
import io.modelcontextprotocol.spec.McpError
import io.modelcontextprotocol.spec.McpSchema
import io.modelcontextprotocol.spec.McpTransportSessionNotFoundException
import java.net.ConnectException
import java.net.URI
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeoutException

/** Why a call brought no result: [answer] is for the caller, [logged] for the log, which must not repeat the server's words. */
data class RemoteCallFailure(val answer: String, val logged: String)

/**
 * Another MCP server, reached over streamable HTTP. The hub is its client: it lists the tools on every
 * probe, which shows both that the server works and what it offers now, and passes calls on.
 */
class RemoteMcpServer(
    val settings: EnvironmentSettings,
    url: String,
    headers: Map<String, String>,
    caFile: String?,
) : ProbeTarget, AutoCloseable {

    override val name: String get() = settings.name
    override val description: String get() = settings.description
    override val type: EnvironmentType get() = settings.type
    override val readOnly: Boolean get() = settings.readOnly

    /** What the server told the hub about using its tools; null until it was reached. */
    val instructions: String? get() = client.serverInstructions

    private val endpoint: URI = URI.create(url)
    private val client: McpSyncClient = createClient(headers, caFile)

    @Volatile
    private var toolsListener: ((List<McpSchema.Tool>) -> String?)? = null

    /** [listener] gets the tools on every probe and returns a note for the status, or null. */
    fun onToolsListed(listener: (List<McpSchema.Tool>) -> String?) {
        toolsListener = listener
    }

    override fun checkReachable(): String? {
        val listener = checkNotNull(toolsListener) { "Nothing publishes the tools of $name." }
        val tools = try {
            client.listTools().tools()
        } catch (failure: RuntimeException) {
            // Without the cause, because the text names it already and the status would show it twice.
            throw IllegalStateException(describe(failure))
        }
        return listener(tools)
    }

    /** Sends the call once. It is never repeated, because the server may have carried it out before it failed. */
    fun call(toolName: String, arguments: Map<String, Any?>): McpSchema.CallToolResult =
        client.callTool(McpSchema.CallToolRequest.builder(toolName).arguments(arguments).build())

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

    override fun close() {
        client.closeGracefully()
    }

    private fun createClient(headers: Map<String, String>, caFile: String?): McpSyncClient {
        val transport = HttpClientStreamableHttpTransport.builder("${endpoint.scheme}://${endpoint.rawAuthority}")
            .endpoint(endpoint.rawPath.ifEmpty { "/" } + (endpoint.rawQuery?.let { "?$it" } ?: ""))
            .requestBuilder(requestWith(headers))
            .connectTimeout(Duration.ofSeconds(settings.connectTimeoutSeconds.toLong()))
            .customizeClient { httpClient -> caFile?.let { httpClient.sslContext(sslContextTrusting(Path.of(it))) } }
            .build()
        val answerTimeout = Duration.ofSeconds(settings.socketReadTimeoutSeconds.toLong())
        return McpClient.sync(transport)
            .clientInfo(McpSchema.Implementation.builder("mcp-hub", hubVersion()).build())
            .requestTimeout(answerTimeout)
            .initializationTimeout(answerTimeout)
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

    private fun describe(failure: RuntimeException): String {
        val authorization = failure.firstCause<McpHttpClientTransportAuthorizationException>()
        return when {
            authorization != null ->
                "$name refused the hub (HTTP ${authorization.responseInfo.statusCode()}); check the headers it asks for"
            failure.hasCause<TimeoutException>() -> "$name did not answer within ${settings.socketReadTimeoutSeconds} seconds"
            else -> "$name failed: ${describeWithCauses(failure).take(MAX_REASON_CHARACTERS)}"
        }
    }

    private fun certainlyNotCarriedOut(failure: Throwable): Boolean =
        failure.hasCause<ConnectException>() ||
            failure.hasCause<HttpConnectTimeoutException>() ||
            failure.hasCause<McpHttpClientTransportAuthorizationException>() ||
            failure.hasCause<McpTransportSessionNotFoundException>()

    private fun rootCause(failure: Throwable): Throwable = generateSequence(failure) { it.cause }.last()

    private inline fun <reified T : Throwable> Throwable.hasCause(): Boolean = firstCause<T>() != null

    private inline fun <reified T : Throwable> Throwable.firstCause(): T? =
        generateSequence(this) { it.cause }.filterIsInstance<T>().firstOrNull()

    private fun hubVersion(): String = RemoteMcpServer::class.java.`package`?.implementationVersion ?: "development"

    private companion object {
        const val MAX_REASON_CHARACTERS = 500
    }
}
