package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.entra.EntraAccountRegistry
import cz.lubos.mcphub.entra.PgpassExport
import cz.lubos.mcphub.jira.JiraRegistry
import cz.lubos.mcphub.logging.RecentLog
import cz.lubos.mcphub.support.FakeEntraTokenClient
import cz.lubos.mcphub.support.FakeMcpServer
import cz.lubos.mcphub.support.MutableClock
import cz.lubos.mcphub.support.PublishedRemoteTools
import cz.lubos.mcphub.target.ConnectionProbe
import cz.lubos.mcphub.target.EnvironmentAvailability
import cz.lubos.mcphub.tool.ToolCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.time.Instant

class EnvironmentDetailControllerTest {

    private val jira = EnvironmentProperties(
        description = "Issues of the shop",
        type = EnvironmentType.JIRA,
        url = "https://example.atlassian.net/",
        username = "alex@example.com",
        token = "token",
    )
    private val hubProperties = HubProperties(
        environments = mapOf(
            "JIRA" to jira.copy(readOnly = false, projects = listOf("SHOP", "OPS")),
            "JIRA_READER" to jira,
        ),
    )
    private val clock = MutableClock()
    private val accounts = EntraAccountRegistry(hubProperties, { FakeEntraTokenClient(clock) }, clock)
    private val jiraRegistry = JiraRegistry(hubProperties)
    private val remoteTools = PublishedRemoteTools(hubProperties)
    private val probe = ConnectionProbe(listOf(jiraRegistry, remoteTools.registry), hubProperties, EnvironmentAvailability(hubProperties))
    private val reporter = EnvironmentStatusReporter(listOf(jiraRegistry, remoteTools.registry), probe, accounts, PgpassExport(hubProperties, accounts), hubProperties, EnvironmentAvailability(hubProperties))
    private val toolCatalog = ToolCatalog(
        AnnotationConfigApplicationContext().apply {
            ClassPathBeanDefinitionScanner(this).apply { beanDefinitionDefaults.isLazyInit = true }.scan("cz.lubos.mcphub.tool")
            refresh()
        },
    )
    private val recentLog = RecentLog(hubProperties.log)
    private val controller = EnvironmentDetailController(reporter, toolCatalog, remoteTools.registry, jiraRegistry, probe, recentLog, hubProperties)

    /** The tab counts the lines kept of its environment; the script fills the list from the stream of that environment. */
    @Test
    fun `the detail has the log of its environment alone`() {
        val time = Instant.parse("2026-12-10T08:00:00Z")
        recentLog.add(time, "WARN", "ConnectionProbe", "JIRA", "Unreachable: answered", null)
        recentLog.add(time, "INFO", "ToolCallAspect", "JIRA_READER", "#2 → get_jira_issue", null)
        recentLog.add(time, "INFO", "McpHubApplication", null, "Tomcat started on port 8080", null)

        val page = controller.environmentPage("JIRA")

        assertThat(page)
            .contains("""<button type="button" role="tab" id="tab-log" aria-controls="log-panel" aria-selected="false">Log <span class="muted" id="log-count">1 line</span></button>""")
            .contains("""<section id="log-panel" role="tabpanel" aria-labelledby="tab-log" hidden>""")
            .contains("""<div class="log" id="log" data-lines="5000" data-stream="/status/log/stream?run=$RUN_ID&amp;environment=JIRA">""")
            .contains("<span>Level</span><span>Message</span>")
            .doesNotContain("<span>Environment</span>")
    }

    /** The tick replaces the copy icon for a moment once the name is copied. */
    @Test
    fun `the name can be copied, with a tick to confirm it`() {
        assertThat(controller.environmentPage("JIRA"))
            .contains("""title="Copy the name" aria-label="Copy the name" hidden>$COPY_ICONS</button>""")
            .contains("copyConfirmed(copyName, copyName.dataset.name, 'Copied')")
    }

    @Test
    fun `a detail without log lines says so`() {
        assertThat(controller.environmentPage("JIRA"))
            .contains("0 lines</span>")
            .contains("""<p class="note" id="log-empty">Nothing has been logged for this environment since the hub started.</p>""")
            .contains("""<div class="log" id="log" data-lines="5000" data-stream="/status/log/stream?run=$RUN_ID&amp;environment=JIRA" hidden>""")
    }

    @Test
    fun `the detail lists the tools of the environment's kind with their mode, description and parameters`() {
        val page = controller.environmentPage("JIRA")

        assertThat(page)
            .contains("<h1>JIRA</h1>")
            .contains("""<div class="label">Access</div><div class="value"><span class="pill write">writable</span> projects OPS, SHOP</div>""")
            .contains("""<button type="button" role="tab" id="tab-tools" aria-controls="tools-panel" aria-selected="true">Tools <span class="muted" id="tool-count" data-live>6 read · 9 write</span></button>""")
            .contains("""<section id="tools-panel" role="tabpanel" aria-labelledby="tab-tools">""")
            .contains("""<summary><code>get_jira_issue</code><span class="mode">read</span>""")
            .contains("""<summary><code>create_jira_issue</code><span class="mode write">write</span>""")
            .contains("<tr><td><code>keys</code></td><td>yes</td><td>Keys of the issues")
            .contains("For every environment: <code>list_environments</code>")
            .doesNotContain("run_sql_query", "Not available: the environment is read-only")
    }

    @Test
    fun `on a read-only environment the writing tools are marked unavailable`() {
        val page = controller.environmentPage("JIRA_READER")

        assertThat(page).contains("""<div class="label">Access</div><div class="value"><span class="pill">read-only</span></div>""")
            .contains("""<details class="tool unavailable" """)
            .contains("Not available: the environment is read-only.")
        val writingTools = toolCatalog.toolsFor(EnvironmentType.JIRA).count { it.readOnly == false }
        assertThat(page.split("""<details class="tool unavailable" """)).hasSize(1 + writingTools)
        assertThat(writingTools).isEqualTo(9)
    }

    /** Each tool says whether it is enabled; a disabled one goes by the name to list in the configuration. */
    @Test
    fun `the detail of an MCP server says which of its tools are enabled`() {
        val notes = FakeMcpServer(FakeMcpServer.tool("create_note", onlyReads = false), FakeMcpServer.tool("move_note"), FakeMcpServer.tool("find_note", onlyReads = true), FakeMcpServer.tool("find note"))

        val page = detailOf(notes, enabledTools = listOf("find*"))

        assertThat(page)
            .contains("MCP server", "/logos/mcp.svg")
            .contains("""<div class="label">Tools</div><div class="value"><span class="pill">1 of 4 tools</span></div>""")
            .contains("""<span class="muted" id="tool-count" data-live>1 enabled · 2 disabled · 1 not published</span>""")
            .contains("""<summary><code>notes_find_note</code><span class="mode enabled">enabled</span><span class="mode">read</span>""")
            .contains("""<summary><code>create_note</code><span class="mode disabled">disabled</span><span class="mode write">write</span>""")
            .contains("""<input type="radio" name="tool-state" value="enabled">Enabled</label>""", """data-state="enabled"""", """data-state="disabled"""")
            .containsPattern("""<code>move_note</code><span class="mode disabled">disabled</span><span class="mode" title="[^"]+">read or write not stated</span>""")
            .contains("""<summary><code>notes_find note</code><span class="mode not-published">not published</span>""", "Enabled but not published: ")
            .contains("<tr><td><code>text</code></td><td>yes</td><td>Words of the note")
            .doesNotContain(FakeMcpServer.API_KEY, """<div class="label">Access</div>""", "read-only", "writable")
        assertThat(page.indexOf("notes_find_note")).isLessThan(page.indexOf("<code>create_note"))
    }

    @Test
    fun `the detail of an MCP server not reached yet knows no number of tools`() {
        val notes = FakeMcpServer().apply { stop() }

        assertThat(detailOf(notes, enabledTools = listOf("*")))
            .contains("""<div class="label">Tools</div><div class="value">—</div>""", "data-live>not read yet</span>")
    }

    private fun detailOf(notes: FakeMcpServer, enabledTools: List<String>): String = notes.use {
        val notesProperties = HubProperties(environments = mapOf("NOTES" to notes.environment(tools = enabledTools)))
        PublishedRemoteTools(notesProperties).use { remoteTools ->
            val notesProbe = ConnectionProbe(listOf(remoteTools.registry), notesProperties, EnvironmentAvailability(notesProperties)).apply { probeAll() }
            val notesReporter = EnvironmentStatusReporter(listOf(remoteTools.registry), notesProbe, accounts, PgpassExport(notesProperties, accounts), notesProperties, EnvironmentAvailability(notesProperties))
            EnvironmentDetailController(notesReporter, toolCatalog, remoteTools.registry, jiraRegistry, notesProbe, recentLog, notesProperties)
                .environmentPage("NOTES")
        }
    }

    /** Check now on the detail asks to come back to it instead of to the overview. */
    @Test
    fun `the check on the detail page returns to the detail`() {
        assertThat(controller.environmentPage("JIRA"))
            .contains("""<form id="check" class="check" data-live method="post" action="/status/check/JIRA"><input type="hidden" name="return" value="detail">""")
    }

    @Test
    fun `an unknown environment answers 404`() {
        val failure = assertThrows<ResponseStatusException> { controller.environmentPage("NOPE") }

        assertThat(failure.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
    }
}
