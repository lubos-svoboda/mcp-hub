package cz.lubos.mcphub.mcp

import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentSettings
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.http.HttpTargetRegistry
import org.springframework.stereotype.Component

@Component
class RemoteMcpRegistry(hubProperties: HubProperties) :
    HttpTargetRegistry<RemoteMcpServer>(hubProperties, EnvironmentType.MCP, "MCP server", "servers"),
    AutoCloseable {

    override fun create(environmentName: String, properties: EnvironmentProperties, settings: EnvironmentSettings): RemoteMcpServer {
        requireNoIgnoredSetting(environmentName, properties)
        val enabledTools = properties.tools.map(String::trim)
        require(enabledTools.none(String::isEmpty)) { "Environment $environmentName has an empty name among its tools." }
        return RemoteMcpServer(settings, properties.url, properties.headers, properties.caFile, EnabledTools(enabledTools))
    }

    /** A setting of another type would look like something the hub honours, such as a limit to one project. */
    private fun requireNoIgnoredSetting(environmentName: String, properties: EnvironmentProperties) {
        val ignored = buildList {
            if (properties.username != null) add("username")
            if (properties.password != null) add("password")
            if (properties.token != null) add("token")
            if (properties.schema != null) add("schema")
            if (properties.project != null) add("project")
            if (properties.projects.isNotEmpty()) add("projects")
            if (properties.readOnly != null) add("read-only")
        }
        require(ignored.isEmpty()) {
            "Environment $environmentName is an MCP server, which takes no ${ignored.joinToString()}; what it asks its " +
                "clients for goes into headers, and the tools to publish into tools."
        }
    }

    /** Ends the session at every server that keeps one. */
    override fun close() = all().forEach(RemoteMcpServer::close)
}
