package cz.lubos.mcphub.support

import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.mcp.RemoteMcpRegistry
import cz.lubos.mcphub.mcp.RemoteToolPublisher
import cz.lubos.mcphub.target.EnvironmentAvailability
import cz.lubos.mcphub.tool.ToolCallLog
import cz.lubos.mcphub.tool.ToolCallers
import io.modelcontextprotocol.server.McpServer
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.server.McpSyncServer
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider
import io.modelcontextprotocol.spec.McpSchema
import org.springframework.beans.factory.ObjectProvider

/** The publisher with a real MCP server of the hub that nobody is connected to. */
class PublishedRemoteTools(
    hubProperties: HubProperties,
    environmentAvailability: EnvironmentAvailability = EnvironmentAvailability(hubProperties),
) : AutoCloseable {

    private val hubServer: McpSyncServer = McpServer.sync(HttpServletStreamableServerTransportProvider.builder().build())
        .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
        .build()

    val registry = RemoteMcpRegistry(hubProperties)

    val publisher = RemoteToolPublisher(
        registry,
        object : ObjectProvider<McpSyncServer> {
            override fun getObject(): McpSyncServer = hubServer
        },
        ToolCallers(),
        ToolCallLog(hubProperties),
        environmentAvailability,
    )

    val names: List<String> get() = hubServer.listTools().map { it.name() }

    fun published(name: String): McpSchema.Tool = hubServer.listTools().single { it.name() == name }

    fun addHubTool(name: String) = hubServer.addTool(
        SyncToolSpecification(McpSchema.Tool.builder(name, mapOf("type" to "object")).description("The hub's own").build()) { _, _ ->
            McpSchema.CallToolResult.builder(emptyList()).build()
        },
    )

    /** What the scheduled check does; returns the note for the status. */
    fun check(environmentName: String): String? = registry.requireInstance(environmentName).checkReachable()

    override fun close() {
        registry.close()
        hubServer.close()
    }
}
