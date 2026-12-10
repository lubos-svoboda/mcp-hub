package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.entra.EntraAccountRegistry
import cz.lubos.mcphub.entra.PgpassExport
import cz.lubos.mcphub.jira.JiraRegistry
import cz.lubos.mcphub.logging.RecentLog
import cz.lubos.mcphub.support.FakeEntraTokenClient
import cz.lubos.mcphub.support.MutableClock
import cz.lubos.mcphub.target.ConnectionProbe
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
    private val probe = ConnectionProbe(listOf(jiraRegistry), hubProperties)
    private val reporter = EnvironmentStatusReporter(listOf(jiraRegistry), probe, accounts, PgpassExport(hubProperties, accounts))
    private val toolCatalog = ToolCatalog(
        AnnotationConfigApplicationContext().apply {
            ClassPathBeanDefinitionScanner(this).apply { beanDefinitionDefaults.isLazyInit = true }.scan("cz.lubos.mcphub.tool")
            refresh()
        },
    )
    private val recentLog = RecentLog(hubProperties.log)
    private val controller = EnvironmentDetailController(reporter, toolCatalog, jiraRegistry, probe, recentLog, hubProperties)

    @Test
    fun `the detail shows the log lines of its environment alone`() {
        val time = Instant.parse("2026-12-10T08:00:00Z")
        recentLog.add(time, "WARN", "ConnectionProbe", "JIRA", "Unreachable: <html> answered", null)
        recentLog.add(time, "INFO", "ToolCallAspect", "JIRA_READER", "#2 → get_jira_issue", null)
        recentLog.add(time, "INFO", "McpHubApplication", null, "Tomcat started on port 8080", null)

        val page = controller.environmentPage("JIRA")

        assertThat(page)
            .contains("""<button type="button" role="tab" id="tab-log" aria-controls="log-panel" aria-selected="false">Log <span class="muted" id="log-count">1 line</span></button>""")
            .contains("""<section id="log-panel" role="tabpanel" aria-labelledby="tab-log" hidden>""")
            .contains("""<tbody id="log-rows" data-live data-lines="5000"><tr class="entry" data-sequence="1" data-level="WARN" data-environment="JIRA">""")
            .contains("""<td><span class="level warn">WARN</span></td><td class="logger"><span title="ConnectionProbe">ConnectionProbe</span></td><td class="message">Unreachable: &lt;html&gt; answered</td>""")
            .doesNotContain("get_jira_issue</td>", "Tomcat started")
        assertThat(controller.environmentPage("JIRA_READER")).contains("#2 → get_jira_issue")
    }

    /** The page asks so on every update, instead of fetching the thousands of lines it already shows. */
    @Test
    fun `asked for the lines after one, the detail brings only the newer ones of its environment`() {
        val time = Instant.parse("2026-12-10T08:00:00Z")
        listOf("one", "two", "three").forEach { recentLog.add(time, "INFO", "ToolCallAspect", "JIRA", "line $it", null) }

        assertThat(controller.environmentPage("JIRA", after = 1)).contains("line three", "line two").doesNotContain("line one")
        assertThat(controller.environmentPage("JIRA", after = 3)).contains("""<tbody id="log-rows" data-live data-lines="5000"></tbody>""")
    }

    @Test
    fun `a detail without log lines says so`() {
        assertThat(controller.environmentPage("JIRA"))
            .contains("0 lines</span>")
            .contains("""<p class="note" id="log-empty">Nothing has been logged for this environment since the hub started.</p>""")
            .contains("""<table class="log" id="log-table" hidden>""")
    }

    @Test
    fun `the detail lists the tools of the environment's kind with their mode, description and parameters`() {
        val page = controller.environmentPage("JIRA")

        assertThat(page)
            .contains("<h1>JIRA</h1>")
            .contains("""<div class="label">Access</div><div class="value"><span class="pill write">writable</span> projects OPS, SHOP</div>""")
            .contains("""<button type="button" role="tab" id="tab-tools" aria-controls="tools-panel" aria-selected="true">Tools <span class="muted">6 read · 9 write</span></button>""")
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
        val writingTools = toolCatalog.toolsFor(EnvironmentType.JIRA).count { !it.readOnly }
        assertThat(page.split("""<details class="tool unavailable" """)).hasSize(1 + writingTools)
        assertThat(writingTools).isEqualTo(9)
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
