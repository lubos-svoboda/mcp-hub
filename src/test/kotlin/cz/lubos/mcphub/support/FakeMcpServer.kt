package cz.lubos.mcphub.support

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentType
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * An MCP server without sessions: every POST is answered with plain JSON and there is no event stream, which the
 * specification allows. It can be stopped and started again on the same port.
 */
class FakeMcpServer(vararg tools: Map<String, Any?>) : AutoCloseable {

    data class Call(val tool: String, val arguments: JsonNode)

    @Volatile
    var tools: List<Map<String, Any?>> = tools.toList()

    /** Answers every request with this status instead of handling it. */
    @Volatile
    var refusal: Int? = null

    /** What a called tool returns, as the result object of the protocol. */
    @Volatile
    var onCall: (Call) -> Map<String, Any?> = { textResult("done") }

    /** Refuses every called tool with an error of the protocol that says this. */
    @Volatile
    var protocolError: String? = null

    /** Sent with every page of the tools; not null makes the list endless. */
    @Volatile
    var nextCursor: String? = null

    /** The only version of the protocol the server speaks; null accepts the one it is offered. */
    @Volatile
    var protocolVersion: String? = null

    /** Gets the method of every request before it is answered, so a test can hold the answer back. */
    @Volatile
    var beforeAnswer: (method: String) -> Unit = {}

    val calls = CopyOnWriteArrayList<Call>()
    val apiKeys = CopyOnWriteArrayList<String?>()

    private val json = ObjectMapper()
    private var server = listen(0)
    private val port = server.address.port

    val url: String get() = "http://127.0.0.1:$port/mcp"

    fun stop() = server.stop(0)

    fun start() {
        server = listen(port)
    }

    override fun close() = stop()

    fun environment(tools: List<String> = listOf("*"), headers: Map<String, String> = mapOf("X-Api-Key" to API_KEY)) = EnvironmentProperties(
        description = "Team notes",
        type = EnvironmentType.MCP,
        url = url,
        headers = headers,
        tools = tools,
        socketReadTimeoutSeconds = 1,
    )

    private fun listen(port: Int): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0).apply {
        createContext("/mcp", ::handle)
        executor = Executors.newVirtualThreadPerTaskExecutor()
        start()
    }

    private fun handle(exchange: HttpExchange) {
        apiKeys += exchange.requestHeaders.getFirst("X-Api-Key")
        val status = refusal
        when {
            status != null -> respond(exchange, status, null)
            exchange.requestMethod != "POST" -> respond(exchange, 405, null)
            else -> {
                val message = json.readTree(exchange.requestBody.readAllBytes())
                if (message.has("id")) respond(exchange, 200, reply(message)) else respond(exchange, 202, null)
            }
        }
    }

    private fun reply(message: JsonNode): Map<String, Any?> {
        val method = message.path("method").asText()
        beforeAnswer(method)
        val result = when (method) {
            "initialize" -> mapOf(
                "protocolVersion" to (protocolVersion ?: message.path("params").path("protocolVersion").asText()),
                "capabilities" to mapOf("tools" to mapOf("listChanged" to false)),
                "serverInfo" to mapOf("name" to "notes", "version" to "1.0"),
                "instructions" to INSTRUCTIONS,
            )
            "tools/list" -> mapOf("tools" to tools, "nextCursor" to nextCursor)
            "tools/call" -> {
                val call = Call(message.path("params").path("name").asText(), message.path("params").path("arguments"))
                calls += call
                protocolError?.let { return error(message, code = -32602, text = it) }
                onCall(call)
            }
            else -> return error(message, code = -32601, text = "Method not found")
        }
        return mapOf("jsonrpc" to "2.0", "id" to message["id"], "result" to result)
    }

    private fun error(message: JsonNode, code: Int, text: String): Map<String, Any?> =
        mapOf("jsonrpc" to "2.0", "id" to message["id"], "error" to mapOf("code" to code, "message" to text))

    private fun respond(exchange: HttpExchange, status: Int, body: Map<String, Any?>?) {
        if (body == null) {
            exchange.sendResponseHeaders(status, -1)
        } else {
            val bytes = json.writeValueAsBytes(body)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.write(bytes)
        }
        exchange.close()
    }

    companion object {
        const val API_KEY = "notes-secret-key"
        const val INSTRUCTIONS = "Find a note before changing it."

        /** [onlyReads] null leaves the annotations out, as a server that says nothing about its tools does. */
        fun tool(name: String, onlyReads: Boolean? = null, description: String = "The tool $name"): Map<String, Any?> = buildMap {
            put("name", name)
            put("description", description)
            put(
                "inputSchema",
                mapOf(
                    "type" to "object",
                    "properties" to mapOf("text" to mapOf("type" to "string", "description" to "Words of the note")),
                    "required" to listOf("text"),
                ),
            )
            if (onlyReads != null) put("annotations", mapOf("readOnlyHint" to onlyReads))
        }

        fun textResult(text: String, isError: Boolean = false): Map<String, Any?> =
            mapOf("content" to listOf(mapOf("type" to "text", "text" to text)), "isError" to isError)
    }
}
