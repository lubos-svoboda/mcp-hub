package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.jira.JiraRegistry
import cz.lubos.mcphub.logging.RecentLog
import cz.lubos.mcphub.mcp.OfferedTool
import cz.lubos.mcphub.mcp.OfferedToolState
import cz.lubos.mcphub.mcp.RemoteMcpRegistry
import cz.lubos.mcphub.target.ConnectionProbe
import cz.lubos.mcphub.tool.ToolCatalog
import cz.lubos.mcphub.tool.ToolDescription
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/** What one environment is, how it is doing, which tools a client can use on it and what it logged. */
@RestController
class EnvironmentDetailController(
    private val environmentStatusReporter: EnvironmentStatusReporter,
    private val toolCatalog: ToolCatalog,
    private val remoteMcpRegistry: RemoteMcpRegistry,
    private val jiraRegistry: JiraRegistry,
    private val connectionProbe: ConnectionProbe,
    private val recentLog: RecentLog,
    private val hubProperties: HubProperties,
) {

    @GetMapping("/status/environment/{environmentName}", produces = [MediaType.TEXT_HTML_VALUE])
    fun environmentPage(@PathVariable environmentName: String): String {
        val view = environmentStatusReporter.report().firstOrNull { it.name == environmentName }
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "No environment $environmentName")
        val tools = if (view.type == EnvironmentType.MCP) offeredTools(view) else toolsOfType(view)
        val everywhere = toolCatalog.toolsForEveryEnvironment()
        val reloadSeconds = reloadSeconds(connectionProbe)
        val logLines = recentLog.count(view.name)
        return """
            <!doctype html>
            <html lang="en">
            <head>
              ${pageHead(pageTitle(view.name, hubProperties), view.state, reloadSeconds)}
            </head>
            <body>
              <header>
                <a class="button" href="/status">$ARROW_LEFT_ICON Status</a>
                ${logo(view.type)}
                <h1>${escape(view.name)}</h1>
                <button type="button" id="copy-name" class="icon" data-name="${escape(view.name)}" title="Copy the name" aria-label="Copy the name" hidden>$COPY_ICONS</button>
                <span id="state" data-live>${stateBadge(view.state)}</span>
                $OFFLINE_NOTICE
                <form id="check" class="check" data-live method="post" action="${checkPath(view.name)}"><input type="hidden" name="return" value="${StatusController.RETURN_TO_DETAIL}"><button type="submit">$REFRESH_ICON ${if (view.credentialRefusal == null) "Check now" else "Try once"}</button></form>
              </header>
              <p class="lead">${escape(view.description)}</p>
              <section id="summary" data-live data-reload-seconds="$reloadSeconds">
                ${view.lastError?.let { """<div class="banner refused">${escape(it)}</div>""" } ?: ""}
                ${view.note?.let { """<div class="banner">${escape(it)}</div>""" } ?: ""}
                <div class="facts">${facts(view).joinToString("") { (label, value) -> """<div class="fact"><div class="label">$label</div><div class="value">$value</div></div>""" }}</div>
              </section>
              <div class="tabs" role="tablist" aria-label="Sections">
                <button type="button" role="tab" id="tab-tools" aria-controls="tools-panel" aria-selected="true">Tools <span class="muted" id="tool-count" data-live>${tools.summary}</span></button>
                <button type="button" role="tab" id="tab-log" aria-controls="log-panel" aria-selected="false">Log <span class="muted" id="log-count">$logLines ${if (logLines == 1) "line" else "lines"}</span></button>
              </div>
              <section id="tools-panel" role="tabpanel" aria-labelledby="tab-tools">
                <div class="toolbar">${if (view.type == EnvironmentType.MCP) TOOL_STATE_SWITCH else ""}<input type="search" id="tool-filter" placeholder="Filter tools" aria-label="Filter tools"></div>
                <div id="tools" data-live data-version="${tools.html.hashCode()}">
                ${tools.html}
                </div>
                ${if (everywhere.isEmpty()) "" else "<p class=\"note\">For every environment: ${everywhere.joinToString { "<code>${escape(it.name)}</code>" }}</p>"}
              </section>
              <section id="log-panel" role="tabpanel" aria-labelledby="tab-log" hidden>
                <div class="toolbar">
                  <span class="muted">The latest ${hubProperties.log.environmentLines} lines since the hub started; a click on one shows it whole.</span>
                  $LOG_RAW_SWITCH
                  $LOG_COPY_BUTTON
                  <input type="search" id="log-filter" placeholder="Filter the log" aria-label="Filter the log">
                </div>
                ${environmentLog(view.name, hubProperties.log.environmentLines, logLines)}
              </section>
              <script>$RELATIVE_TIME_SCRIPT $LIVE_UPDATE_SCRIPT $COPY_SCRIPT $LOG_SCRIPT $DETAIL_PAGE_SCRIPT</script>
            </body>
            </html>
        """.trimIndent()
    }

    /** The list of tools and what its tab says about it. */
    private class ToolList(val summary: String, val html: String)

    private fun toolsOfType(view: EnvironmentView): ToolList {
        val tools = toolCatalog.toolsFor(view.type)
        val (reading, writing) = tools.partition { it.readOnly == true }
        return ToolList("${reading.size} read · ${writing.size} write", tools.joinToString("\n") { toolOfType(it, view) })
    }

    private fun toolOfType(tool: ToolDescription, view: EnvironmentView): String {
        val unavailable = tool.readOnly == false && view.readOnly != false
        val notice = if (unavailable) """<p class="note warning">Not available: the environment is read-only.</p>""" else ""
        return toolDetails(tool, tool.name, ToolMarks(modePill(tool), unavailable, notice))
    }

    /** The tools of an MCP server are its own; the enabled ones come first, as those a client can use. */
    private fun offeredTools(view: EnvironmentView): ToolList {
        val tools = remoteMcpRegistry.requireInstance(view.name).tools ?: return ToolList("not read yet", "")
        val (enabled, others) = tools.partition { it.state == OfferedToolState.Enabled }
        val (disabled, notPublished) = others.partition { it.state == OfferedToolState.Disabled }
        val summary = listOfNotNull(
            "${enabled.size} enabled",
            "${disabled.size} disabled",
            if (notPublished.isEmpty()) null else "${notPublished.size} not published",
        ).joinToString(" · ")
        return ToolList(summary, (enabled + notPublished + disabled).joinToString("\n", transform = ::offeredTool))
    }

    /** A disabled tool goes by its server's own name, the one to list in the configuration. */
    private fun offeredTool(tool: OfferedTool): String {
        val description = tool.description
        val mode = modePill(description)
        return when (val state = tool.state) {
            OfferedToolState.Enabled ->
                toolDetails(description, description.name, ToolMarks(statePill("enabled", "enabled") + mode, state = "enabled"))
            OfferedToolState.Disabled ->
                toolDetails(description, tool.ownName, ToolMarks(statePill("disabled", "disabled") + mode, unavailable = true, state = "disabled"))
            is OfferedToolState.NotPublished -> {
                val notice = """<p class="note error">Enabled but not published: ${escape(state.reason)}.</p>"""
                toolDetails(description, description.name, ToolMarks(statePill("not-published", "not published") + mode, unavailable = true, notice))
            }
        }
    }

    private fun statePill(cssClass: String, label: String) = """<span class="mode $cssClass">$label</span>"""

    private fun modePill(tool: ToolDescription): String = when (tool.readOnly) {
        true -> """<span class="mode">read</span>"""
        false -> """<span class="mode write">write</span>"""
        null -> """<span class="mode" title="The server does not say whether the tool changes anything">read or write not stated</span>"""
    }

    private fun facts(view: EnvironmentView): List<Pair<String, String>> = listOfNotNull(
        "Type" to "${logo(view.type)}${typeLabel(view.type)}",
        if (view.type == EnvironmentType.MCP) "Tools" to toolCountPill(view.tools) else "Access" to access(view),
        if (view.tags.isEmpty()) null else "Tags" to tagPills(view.tags),
        "Since" to time(view.since),
        view.pool?.let { "Pool" to "${it.active} active / ${it.idle} idle / ${it.total} total" },
        view.entra?.let { "Entra account" to "${escape(it.account)} ${stateBadge(it.state)}" },
    )

    /** A Jira instance changes the issues of its projects only, which belongs to what it allows. */
    private fun access(view: EnvironmentView): String {
        if (view.readOnly != false) {
            return accessPill(readOnly = true)
        }
        val projects = if (view.type == EnvironmentType.JIRA) {
            jiraRegistry.all().firstOrNull { it.name == view.name }?.writableProjects?.sorted()?.joinToString()
        } else {
            null
        }
        return accessPill(readOnly = false) + (projects?.let { " projects ${escape(it)}" } ?: "")
    }

    /** What a tool's row says besides its name and description; [state] is what the switch above the list filters by. */
    private class ToolMarks(val pills: String, val unavailable: Boolean = false, val notice: String = "", val state: String = "")

    /** Folded to one line; opening it shows the whole description and the parameters. */
    private fun toolDetails(tool: ToolDescription, name: String, marks: ToolMarks): String {
        val parameters = tool.parameters.joinToString("\n") { parameter ->
            "<tr><td><code>${escape(parameter.name)}</code></td><td>${if (parameter.required) "yes" else "no"}</td>" +
                "<td>${escape(parameter.description)}</td></tr>"
        }
        return """
            <details class="tool${if (marks.unavailable) " unavailable" else ""}" data-state="${marks.state}" data-search="${escape("${tool.name} ${tool.description}".lowercase())}">
              <summary><code>${escape(name)}</code>${marks.pills}<span class="summary">${escape(tool.description)}</span></summary>
              ${marks.notice}
              <p class="text">${escape(tool.description)}</p>
              <table>
                <tr><th>Parameter</th><th>Required</th><th>Description</th></tr>
                $parameters
              </table>
            </details>
        """.trimIndent()
    }
}

/** Only an MCP server has tools that are enabled one by one. */
private const val TOOL_STATE_SWITCH =
    """<div class="switch" role="radiogroup" aria-label="Tools to show">""" +
        """<label><input type="radio" name="tool-state" value="" checked>All</label>""" +
        """<label><input type="radio" name="tool-state" value="enabled">Enabled</label>""" +
        """<label><input type="radio" name="tool-state" value="disabled">Disabled</label></div>"""

/**
 * The clipboard is there only on a secure origin such as localhost, so the copy button shows only then.
 * The open tab is kept in the address as #log, so a reload, a link and the back button keep it.
 */
private const val DETAIL_PAGE_SCRIPT = """
    const tabs = [...document.querySelectorAll('[role=tab]')];
    function showTab(shown) {
      for (const tab of tabs) {
        tab.setAttribute('aria-selected', tab === shown);
        document.getElementById(tab.getAttribute('aria-controls')).hidden = tab !== shown;
      }
    }
    for (const tab of tabs) {
      tab.addEventListener('click', () => {
        showTab(tab);
        history.replaceState(null, '', tab.id === 'tab-log' ? '#log' : location.pathname + location.search);
      });
    }
    if (location.hash === '#log') showTab(document.getElementById('tab-log'));
    const toolFilter = document.getElementById('tool-filter');
    const toolStates = document.querySelectorAll('input[name=tool-state]');
    function filterTools() {
      const text = toolFilter.value.trim().toLowerCase();
      const state = [...toolStates].find(choice => choice.checked)?.value ?? '';
      for (const tool of document.querySelectorAll('details.tool')) {
        tool.hidden = !tool.dataset.search.includes(text) || (state !== '' && tool.dataset.state !== state);
      }
    }
    toolFilter.addEventListener('input', filterTools);
    for (const choice of toolStates) choice.addEventListener('change', filterTools);
    // The browser may bring back what was chosen before a reload.
    filterTools();
    // The tools of an MCP server may change while the page is open, which swaps the whole list.
    new MutationObserver(filterTools).observe(document.getElementById('tools-panel'), { childList: true });
    const copyName = document.getElementById('copy-name');
    if (navigator.clipboard) {
      copyName.hidden = false;
      copyName.addEventListener('click', () => copyConfirmed(copyName, copyName.dataset.name, 'Copied'));
    }
    keepLogUpdated();
"""
