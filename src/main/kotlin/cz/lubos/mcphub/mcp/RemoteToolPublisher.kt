package cz.lubos.mcphub.mcp

import com.fasterxml.jackson.databind.ObjectMapper
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.logging.taggedWithEnvironment
import cz.lubos.mcphub.target.EnvironmentAvailability
import cz.lubos.mcphub.tool.CallOutcome
import cz.lubos.mcphub.tool.ToolCall
import cz.lubos.mcphub.tool.ToolCallLog
import cz.lubos.mcphub.tool.ToolCallers
import cz.lubos.mcphub.tool.ToolDescription
import cz.lubos.mcphub.tool.ToolParameterDescription
import cz.lubos.mcphub.tool.withCaller
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.server.McpSyncServer
import io.modelcontextprotocol.spec.McpSchema
import io.modelcontextprotocol.util.ToolNameValidator
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Publishes the tools of every remote MCP server among the hub's own, each under its environment's name in lower
 * case, and passes their calls on. Only the tools the environment enables are published. What was published stays
 * while its server is unreachable, so clients keep a steady list; a call then fails with the reason. The tools
 * of a server the user made unavailable are withdrawn.
 */
@Component
class RemoteToolPublisher(
    remoteMcpRegistry: RemoteMcpRegistry,
    /** Asked for late: the server is built from the tool beans, which reach the registries this class works with. */
    private val mcpSyncServer: ObjectProvider<McpSyncServer>,
    private val toolCallers: ToolCallers,
    private val toolCallLog: ToolCallLog,
    private val environmentAvailability: EnvironmentAvailability,
) {

    private val logger = LoggerFactory.getLogger(this.javaClass)
    private val objectMapper = ObjectMapper()

    /** One environment at a time, because a name must not be taken between checking it and publishing under it. */
    private val publishingLock = ReentrantLock()

    /** What the hub publishes for each environment, by the published name. */
    private val publishedTools = mutableMapOf<String, Map<String, RemoteTool>>()

    init {
        remoteMcpRegistry.all().forEach { server -> server.onToolsListed { tools -> publish(server, tools) } }
        environmentAvailability.onChange(::withdrawUnavailable)
    }

    private fun publish(server: RemoteMcpServer, tools: List<McpSchema.Tool>): PublishedTools = publishingLock.withLock {
        val hubServer = mcpSyncServer.getObject()
        val offered = tools.distinct().map { tool -> RemoteTool("${server.name.lowercase()}_${tool.name()}", tool) }
        // A check may still be running when its server becomes unavailable.
        val wanted = if (environmentAvailability.isAvailable(server.name)) {
            offered.filter { server.enabledTools.enables(it.remote.name()) }
        } else {
            emptyList()
        }

        val before = publishedTools[server.name].orEmpty()
        val unchanged = before.filter { (publishedName, tool) -> wanted.any { it.publishedName == publishedName && it == tool } }
        (before.keys - unchanged.keys).forEach(hubServer::removeTool)

        val now = unchanged.toMutableMap()
        val refusals = mutableMapOf<RemoteTool, String>()
        wanted.filterNot { it == unchanged[it.publishedName] }.forEach { tool ->
            val refusal = add(hubServer, server, tool)
            if (refusal == null) now[tool.publishedName] = tool else refusals[tool] = refusal
        }

        publishedTools[server.name] = now
        logChange(before, now)
        PublishedTools(offered.map { OfferedTool(it.remote.name(), describe(it), stateOf(it, wanted, refusals)) }, note(refusals))
    }

    /** The next check of a server that is available again publishes its tools anew. */
    private fun withdrawUnavailable() = publishingLock.withLock {
        publishedTools.keys.filterNot(environmentAvailability::isAvailable).forEach { environmentName ->
            val withdrawn = publishedTools.remove(environmentName).orEmpty()
            withdrawn.keys.forEach(mcpSyncServer.getObject()::removeTool)
            taggedWithEnvironment(environmentName) { logChange(withdrawn, emptyMap()) }
        }
    }

    /** Returns why the tool cannot be published, or null once it is. Adding one would silently replace another of its name. */
    private fun add(hubServer: McpSyncServer, server: RemoteMcpServer, tool: RemoteTool): String? {
        if (hubServer.listTools().any { it.name() == tool.publishedName }) {
            return "another tool has that name"
        }
        return try {
            ToolNameValidator.validate(tool.publishedName, true)
            hubServer.addTool(specification(server, tool))
            null
        } catch (refusal: IllegalArgumentException) {
            refusal.message ?: "its definition is not valid"
        }
    }

    private fun logChange(before: Map<String, RemoteTool>, now: Map<String, RemoteTool>) {
        if (before != now) {
            val added = (now.keys - before.keys).size
            val removed = (before.keys - now.keys).size
            val changed = now.count { (publishedName, tool) -> publishedName in before && before[publishedName] != tool }
            logger.info("Publishes {} tools: {} added, {} removed, {} changed", now.size, added, removed, changed)
        }
    }

    private fun stateOf(tool: RemoteTool, wanted: List<RemoteTool>, refusals: Map<RemoteTool, String>): OfferedToolState {
        val refusal = refusals[tool]
        return when {
            refusal != null -> OfferedToolState.NotPublished(refusal)
            tool in wanted -> OfferedToolState.Enabled
            else -> OfferedToolState.Disabled
        }
    }

    private fun note(refusals: Map<RemoteTool, String>): String? =
        if (refusals.isEmpty()) null else refusals.entries.joinToString("; ", "Not published: ", ".") { (tool, reason) -> "${tool.publishedName} ($reason)" }

    private fun specification(server: RemoteMcpServer, tool: RemoteTool): SyncToolSpecification =
        withCaller(
            SyncToolSpecification(tool.published()) { _, request -> call(server, tool, request.arguments().orEmpty()) },
            toolCallers::callerOf,
        )

    private fun call(server: RemoteMcpServer, tool: RemoteTool, arguments: Map<String, Any?>): McpSchema.CallToolResult =
        taggedWithEnvironment(server.name) {
            toolCallLog.logged(ToolCall(tool.publishedName, server.name, arguments), RemoteAnswer::outcome) {
                answer(server, tool, arguments)
            }.result
        }

    private fun answer(server: RemoteMcpServer, tool: RemoteTool, arguments: Map<String, Any?>): RemoteAnswer {
        val result = try {
            server.call(tool.remote.name(), arguments)
        } catch (failure: RuntimeException) {
            val (answer, withoutContent) = server.describeCallFailure(failure)
            return RemoteAnswer(errorResult(answer), CallOutcome.Failed(answer, withoutContent))
        }
        val length = textOf(result).length
        val outcome = if (result.isError == true) {
            CallOutcome.Failed(textOf(result), "the server answered with an error of $length characters")
        } else {
            CallOutcome.Succeeded("$length characters")
        }
        return RemoteAnswer(limited(result, server.settings.maxResponseCharacters), outcome)
    }

    private fun errorResult(text: String): McpSchema.CallToolResult =
        McpSchema.CallToolResult.builder(listOf(McpSchema.TextContent.builder(text).build())).isError(true).build()

    private fun textOf(result: McpSchema.CallToolResult): String =
        contents(result).filterIsInstance<McpSchema.TextContent>().joinToString("") { it.text() }

    /** Structured content comes with the same answer as text; a server that sends it alone has it turned into text. */
    private fun contents(result: McpSchema.CallToolResult): List<McpSchema.Content> {
        val structured = result.structuredContent()
        return if (result.content().isNullOrEmpty() && structured != null) {
            listOf(McpSchema.TextContent.builder(objectMapper.writeValueAsString(structured)).build())
        } else {
            result.content().orEmpty()
        }
    }

    private fun limited(result: McpSchema.CallToolResult, maxCharacters: Int): McpSchema.CallToolResult {
        var remaining = maxCharacters
        val limited = contents(result).map { content ->
            if (content !is McpSchema.TextContent) return@map content
            val kept = content.text().take(remaining)
            remaining -= kept.length
            if (kept.length == content.text().length) {
                content
            } else {
                McpSchema.TextContent(
                    content.annotations(),
                    "$kept\n… cut at $maxCharacters characters; ask for less, if the tool allows it.",
                    content.meta(),
                )
            }
        }
        return McpSchema.CallToolResult.builder(limited).isError(result.isError == true).meta(result.meta()).build()
    }

    private fun describe(tool: RemoteTool): ToolDescription {
        val schema = tool.remote.inputSchema()
        val required = (schema["required"] as? Collection<*>).orEmpty()
        val properties = (schema["properties"] as? Map<*, *>).orEmpty()
        return ToolDescription(
            name = tool.publishedName,
            description = tool.remote.description().orEmpty(),
            readOnly = tool.remote.annotations()?.readOnlyHint(),
            environmentTypes = setOf(EnvironmentType.MCP),
            parameters = properties.map { (parameter, definition) ->
                ToolParameterDescription(
                    name = parameter.toString(),
                    required = parameter in required,
                    description = (definition as? Map<*, *>)?.get("description")?.toString().orEmpty(),
                )
            },
        )
    }

    private class RemoteAnswer(val result: McpSchema.CallToolResult, val outcome: CallOutcome)

    /** A tool as its server lists it, with the name the hub publishes it by. */
    private data class RemoteTool(val publishedName: String, val remote: McpSchema.Tool) {

        /** Without the output schema: only the text of an answer is passed on, and it may be cut. */
        fun published() = McpSchema.Tool(
            publishedName, remote.title(), remote.description(), remote.inputSchema(), null, remote.annotations(), remote.meta(), remote.icons(),
        )
    }
}
