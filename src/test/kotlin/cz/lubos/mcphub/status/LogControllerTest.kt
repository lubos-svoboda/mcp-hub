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
import cz.lubos.mcphub.target.EnvironmentAvailability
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
        log = LogProperties(lines = 2_500),
    )
    private val clock = MutableClock()
    private val accounts = EntraAccountRegistry(hubProperties, { FakeEntraTokenClient(clock) }, clock)
    private val jiraRegistry = JiraRegistry(hubProperties)
    private val probe = ConnectionProbe(listOf(jiraRegistry), hubProperties, EnvironmentAvailability(hubProperties))
    private val reporter = EnvironmentStatusReporter(listOf(jiraRegistry), probe, accounts, PgpassExport(hubProperties, accounts), hubProperties, EnvironmentAvailability(hubProperties))
    private val recentLog = RecentLog(hubProperties.log)
    private val controller = LogController(reporter, probe, recentLog, hubProperties)
    private val time = Instant.parse("2026-12-10T08:00:00Z")

    /** The script fills the list from the stream, which starts with every line the hub keeps. */
    @Test
    fun `the log page is the place for the whole log, filled from its stream`() {
        recentLog.add(time, "WARN", "ConnectionProbe", "JIRA", "Unreachable: Connection refused", null)

        val page = controller.logPage()

        assertThat(page)
            .contains("The hub keeps the latest 2500 lines since it started")
            .contains("""<p class="note" id="log-empty" hidden>""")
            .contains("""<div class="log with-environment with-client" id="log" data-lines="2500" data-stream="/status/log/stream?run=$RUN_ID">""")
            .contains("""<span aria-sort="descending"><button type="button" class="sort log-sort" title="Newest first">Time """)
            .contains("<span>Environment</span><span>Client</span><span>Message</span>")
            .contains("""<details class="multiselect" id="log-client"><summary class="button">Client: <span class="choice">All</span>""")
            .contains("""<p class="none">No MCP session has called a tool yet.</p>""")
            .contains("""<button type="button" class="log-new" id="log-new" hidden></button>""")
            .contains("""<div class="log-peek" id="log-peek" hidden></div>""")
            .contains("""<div class="log-viewport" id="log-viewport" tabindex="0"><div class="log-rows" id="log-rows"></div></div>""")
            .contains("keepLogUpdated();")
            .doesNotContain("Unreachable: Connection refused")
    }

    @Test
    fun `the log can be switched to the lines as the console writes them, and copied`() {
        assertThat(controller.logPage())
            .contains("""<label class="switch"><input type="checkbox" id="log-raw-switch"> Raw</label>""")
            .contains("""<body class="wide">""")
            .contains("""<button type="button" id="log-copy" hidden>$COPY_ICONS<span class="label">Copy</span></button>""")
            .contains("function copyConfirmed(")
            .contains("""<pre class="log-detail" id="log-detail" hidden></pre>""")
    }

    @Test
    fun `the environments to filter by are the configured ones`() {
        assertThat(controller.logPage())
            .contains("""<details class="multiselect" id="log-environment"><summary class="button">Environment: <span class="choice">All</span> """)
            .contains("""<div class="panel"><label><input type="checkbox" value="JIRA"> JIRA</label><label><input type="checkbox" value="JIRA_ARCHIVE"> JIRA_ARCHIVE</label></div></details>""")
            .contains("""<label><input type="checkbox" value="ERROR"> ERROR</label><label><input type="checkbox" value="WARN"> WARN</label>""")
    }

    @Test
    fun `an empty log says so`() {
        assertThat(controller.logPage())
            .contains("""<p class="note" id="log-empty">Nothing has been logged since the hub started.</p>""")
            .contains("""<div class="log with-environment with-client" id="log" data-lines="2500" data-stream="/status/log/stream?run=$RUN_ID" hidden>""")
    }
}
