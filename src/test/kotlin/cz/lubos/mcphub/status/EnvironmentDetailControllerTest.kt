package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.entra.EntraAccountRegistry
import cz.lubos.mcphub.entra.PgpassExport
import cz.lubos.mcphub.jira.JiraRegistry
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
    private val controller = EnvironmentDetailController(reporter, toolCatalog, jiraRegistry)

    @Test
    fun `the detail lists the tools of the environment's kind with their mode, description and parameters`() {
        val page = controller.environmentPage("JIRA")

        assertThat(page)
            .contains("<h1>JIRA</h1>")
            .contains("<dt>Access</dt><dd><strong>writable</strong> · projects OPS, SHOP</dd>")
            .contains("<h2>Tools (15)</h2>")
            .contains("""<summary><code>get_jira_issue</code><span class="mode">read</span>""")
            .contains("""<summary><code>create_jira_issue</code><span class="mode write">write</span>""")
            .contains("<tr><td><code>keys</code></td><td>yes</td><td>Keys of the issues")
            .contains("For every environment: <code>list_environments</code>")
            .doesNotContain("run_sql_query", "Not available: the environment is read-only")
    }

    @Test
    fun `on a read-only environment the writing tools are marked unavailable`() {
        val page = controller.environmentPage("JIRA_READER")

        assertThat(page).contains("<dt>Access</dt><dd>read-only</dd>")
            .contains("""<details class="tool unavailable">""")
            .contains("Not available: the environment is read-only.")
        val writingTools = toolCatalog.toolsFor(EnvironmentType.JIRA).count { !it.readOnly }
        assertThat(page.split("""<details class="tool unavailable">""")).hasSize(1 + writingTools)
        assertThat(writingTools).isEqualTo(9)
    }

    @Test
    fun `an unknown environment answers 404`() {
        val failure = assertThrows<ResponseStatusException> { controller.environmentPage("NOPE") }

        assertThat(failure.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
    }
}
