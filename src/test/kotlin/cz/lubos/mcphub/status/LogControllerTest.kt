package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.config.LogProperties
import cz.lubos.mcphub.entra.EntraAccountRegistry
import cz.lubos.mcphub.entra.PgpassExport
import cz.lubos.mcphub.jira.JiraRegistry
import cz.lubos.mcphub.logging.RecentLog
import cz.lubos.mcphub.support.FakeEntraTokenClient
import cz.lubos.mcphub.support.MutableClock
import cz.lubos.mcphub.target.ConnectionProbe
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class LogControllerTest {

    private val jira = EnvironmentProperties(
        description = "Issues of the shop",
        type = EnvironmentType.JIRA,
        url = "https://example.atlassian.net/",
        username = "alex@example.com",
        token = "token",
    )
    private val hubProperties = HubProperties(
        environments = mapOf("JIRA" to jira, "JIRA_ARCHIVE" to jira),
        log = LogProperties(lines = 1_200),
    )
    private val clock = MutableClock()
    private val accounts = EntraAccountRegistry(hubProperties, { FakeEntraTokenClient(clock) }, clock)
    private val jiraRegistry = JiraRegistry(hubProperties)
    private val probe = ConnectionProbe(listOf(jiraRegistry), hubProperties)
    private val reporter = EnvironmentStatusReporter(listOf(jiraRegistry), probe, accounts, PgpassExport(hubProperties, accounts))
    private val recentLog = RecentLog(hubProperties.log)
    private val controller = LogController(reporter, probe, recentLog, hubProperties)
    private val time = Instant.parse("2026-12-10T08:00:00Z")

    @Test
    fun `the log page shows every line newest first, with its environment when it has one`() {
        recentLog.add(time, "INFO", "McpHubApplication", null, "Tomcat started on port 8080", null)
        recentLog.add(time, "WARN", "ConnectionProbe", "JIRA", "Unreachable: Connection refused", null)

        val page = controller.logPage()

        assertThat(page)
            .contains("The hub keeps the latest 1200 lines since it started")
            .contains("""<th aria-sort="descending"><button type="button" class="sort log-sort" title="Newest first">Time <span class="order descending"><svg""")
            .contains("""<tbody id="log-rows" data-live data-lines="1200"><tr class="entry" data-sequence="2" data-level="WARN" data-environment="JIRA"><td class="time"><time class="moment" datetime="2026-12-10T08:00:00Z">""")
            .contains("""<td><span class="level warn">WARN</span></td><td class="environment">JIRA</td><td class="logger"><span title="ConnectionProbe">ConnectionProbe</span></td><td class="message">Unreachable: Connection refused</td>""")
            .contains("""<td class="environment"></td><td class="logger"><span title="McpHubApplication">McpHubApplication</span></td>""")
            .contains("""<p class="note" id="log-empty" hidden>""", """<table class="log" id="log-table">""")
        assertThat(page.indexOf("Unreachable: Connection refused")).isLessThan(page.indexOf("Tomcat started on port 8080"))
    }

    /** The page asks so on every update, instead of fetching thousands of lines it already shows. */
    @Test
    fun `asked for the lines after one, the page brings only the newer ones`() {
        listOf("one", "two", "three").forEach { recentLog.add(time, "INFO", "ToolCallAspect", "JIRA", "line $it", null) }

        val page = controller.logPage(after = 1)

        assertThat(page).contains("line three", "line two").doesNotContain("line one")
        assertThat(controller.logPage(after = 3)).contains("""<tbody id="log-rows" data-live data-lines="1200"></tbody>""")
    }

    /** The script fills the raw view from the rows; the page only has to offer the switch and the place. */
    @Test
    fun `the log can be switched to the lines as the console writes them`() {
        assertThat(controller.logPage())
            .contains("""<label class="switch"><input type="checkbox" id="log-raw-switch"> Raw</label>""")
            .contains("""<pre class="log-raw" id="log-raw"></pre>""")
    }

    @Test
    fun `the environments to filter by are the configured ones`() {
        assertThat(controller.logPage())
            .contains("""<details class="multiselect" id="log-environment"><summary class="button">Environment: <span class="choice">All</span> """)
            .contains("""<div class="panel"><label><input type="checkbox" value="JIRA"> JIRA</label><label><input type="checkbox" value="JIRA_ARCHIVE"> JIRA_ARCHIVE</label></div></details>""")
            .contains("""<label><input type="checkbox" value="ERROR"> ERROR</label><label><input type="checkbox" value="WARN"> WARN</label>""")
    }

    /** A message can carry SQL or an answer from the environment; neither may turn into markup. */
    @Test
    fun `a stack trace is folded under its message and both are escaped`() {
        recentLog.add(time, "ERROR", "ToolCallAspect", "JIRA", "<b>failed</b>", "java.lang.IllegalStateException: <script>\n\tat Example.run")

        assertThat(controller.logPage())
            .contains("""<details class="trace" id="trace-1"><summary>&lt;b&gt;failed&lt;/b&gt;</summary><pre>java.lang.IllegalStateException: &lt;script&gt;""")
            .contains("""<span class="level error">ERROR</span>""")
    }

    @Test
    fun `an empty log says so`() {
        assertThat(controller.logPage())
            .contains("""<p class="note" id="log-empty">Nothing has been logged since the hub started.</p>""")
            .contains("""<table class="log" id="log-table" hidden>""")
    }
}
