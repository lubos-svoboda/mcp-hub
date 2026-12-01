package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.jira.JiraRegistry
import cz.lubos.mcphub.tool.ToolCatalog
import cz.lubos.mcphub.tool.ToolDescription
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/**
 * One environment and the tools a client can use on it, each with the description, mode and parameters
 * the client itself is offered, so that what an integration allows can be read without a client.
 */
@RestController
class EnvironmentDetailController(
    private val environmentStatusReporter: EnvironmentStatusReporter,
    private val toolCatalog: ToolCatalog,
    private val jiraRegistry: JiraRegistry,
) {

    @GetMapping("/status/environment/{environmentName}", produces = [MediaType.TEXT_HTML_VALUE])
    fun environmentPage(@PathVariable environmentName: String): String {
        val view = environmentStatusReporter.report().firstOrNull { it.name == environmentName }
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "No environment $environmentName")
        val tools = toolCatalog.toolsFor(view.type)
        val everywhere = toolCatalog.toolsForEveryEnvironment()
        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <title>${escape(view.name)} – MCP Hub</title>
              <style>$STATUS_PAGE_STYLE</style>
            </head>
            <body>
              <header>
                <a class="back" href="/status">← Status</a>
                <h1>${escape(view.name)}</h1>
                <span class="state ${view.state.name.lowercase()}">${view.state}</span>
              </header>
              <dl class="facts">
                <dt>Type</dt><dd>${view.type}</dd>
                <dt>Description</dt><dd>${escape(view.description)}</dd>
                <dt>Access</dt><dd>${access(view)}</dd>
                <dt>Since</dt><dd>${time(view.since)}</dd>
                ${view.lastError?.let { "<dt>Last error</dt><dd class=\"note error\">${escape(it)}</dd>" } ?: ""}
              </dl>
              <h2>Tools (${tools.size})</h2>
              ${tools.joinToString("\n") { tool(it, view.readOnly) }}
              ${if (everywhere.isEmpty()) "" else "<p class=\"note\">For every environment: ${everywhere.joinToString { "<code>${escape(it.name)}</code>" }}</p>"}
              <script>$RELATIVE_TIME_SCRIPT</script>
            </body>
            </html>
        """.trimIndent()
    }

    /** A Jira instance changes the issues of its projects only, which belongs to what it allows. */
    private fun access(view: EnvironmentView): String {
        if (view.readOnly) {
            return "read-only"
        }
        val projects = if (view.type == EnvironmentType.JIRA) {
            jiraRegistry.all().firstOrNull { it.name == view.name }?.writableProjects?.sorted()?.joinToString()
        } else {
            null
        }
        return "<strong>writable</strong>" + (projects?.let { " · projects ${escape(it)}" } ?: "")
    }

    /** Folded to one line; opening it shows the whole description and the parameters. */
    private fun tool(tool: ToolDescription, environmentReadOnly: Boolean): String {
        val unavailable = !tool.readOnly && environmentReadOnly
        val parameters = tool.parameters.joinToString("\n") { parameter ->
            "<tr><td><code>${escape(parameter.name)}</code></td><td>${if (parameter.required) "yes" else "no"}</td>" +
                "<td>${escape(parameter.description)}</td></tr>"
        }
        return """
            <details class="tool${if (unavailable) " unavailable" else ""}">
              <summary><code>${escape(tool.name)}</code><span class="mode${if (tool.readOnly) "" else " write"}">${if (tool.readOnly) "read" else "write"}</span><span class="summary">${escape(tool.description)}</span></summary>
              ${if (unavailable) "<p class=\"note warning\">Not available: the environment is read-only.</p>" else ""}
              <p class="text">${escape(tool.description)}</p>
              <table>
                <tr><th>Parameter</th><th>Required</th><th>Description</th></tr>
                $parameters
              </table>
            </details>
        """.trimIndent()
    }
}
