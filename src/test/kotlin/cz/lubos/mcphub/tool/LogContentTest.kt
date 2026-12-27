package cz.lubos.mcphub.tool

import cz.lubos.mcphub.config.EnvironmentDefaults
import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.config.JiraProperties
import cz.lubos.mcphub.grafana.GrafanaRegistry
import cz.lubos.mcphub.grafana.LokiReader
import cz.lubos.mcphub.jira.AttachmentDirectory
import cz.lubos.mcphub.jira.JiraRegistry
import cz.lubos.mcphub.support.FakeJira
import cz.lubos.mcphub.support.loggedDuring
import cz.lubos.mcphub.target.EnvironmentAvailability
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock

/** A tool of the hub that fails with words of its argument, as a database does. */
open class RepeatingTools {

    @McpTool(name = "repeating_tool", description = "Repeats its argument in an error.")
    open fun repeat(environment: String, text: String, limit: Int): String =
        throw IllegalStateException("cannot take '$text'")
}

/** What `log-content` lets into the log; [cz.lubos.mcphub.mcp.RemoteToolCallTest] has the same for another MCP server. */
class LogContentTest {

    @TempDir
    lateinit var folder: Path

    @ParameterizedTest
    @EnumSource(EnvironmentType::class)
    fun `every type of environment logs the arguments and the error unless told not to`(type: EnvironmentType) {
        val environments = mapOf("OPEN" to environment(type), "CLOSED" to environment(type).copy(logContent = false))
        val tools = toolsLoggedWith(HubProperties(environments = environments))

        val open = loggedDuring { assertThrows<IllegalStateException> { tools.repeat("OPEN", SECRET, 5) } }
        val closed = loggedDuring { assertThrows<IllegalStateException> { tools.repeat("CLOSED", SECRET, 5) } }

        assertThat(open[0]).contains("→ repeating_tool(text=$SECRET, limit=5)")
        assertThat(open[1]).contains("ms: cannot take '$SECRET'")
        assertThat(closed[0]).contains("→ repeating_tool(text=<${SECRET.length} characters>, limit=<integer>)")
        assertThat(closed[1]).contains("ms: IllegalStateException <${"cannot take '$SECRET'".length} characters>")
        assertThat(closed).noneMatch { SECRET in it }
    }

    /** The arguments are logged before the call is refused, so the setting has to hold for a disabled environment too. */
    @Test
    fun `a call on an environment clients cannot use is refused before the tool runs and keeps its content out`() {
        val closed = environment(EnvironmentType.JIRA).copy(logContent = false, enabled = false)
        val tools = toolsLoggedWith(HubProperties(environments = mapOf("OPEN" to environment(EnvironmentType.JIRA), "CLOSED" to closed)))
        lateinit var refusal: IllegalStateException

        val lines = loggedDuring { refusal = assertThrows<IllegalStateException> { tools.repeat("CLOSED", SECRET, 5) } }

        assertThat(refusal).hasMessageContaining("disabled in the configuration")
        assertThat(lines).hasSize(2).noneMatch { SECRET in it }
    }

    @Test
    fun `an environment overrides the default`() {
        val environments = mapOf("OPEN" to environment(EnvironmentType.JIRA).copy(logContent = true), "CLOSED" to environment(EnvironmentType.JIRA))
        val tools = toolsLoggedWith(HubProperties(defaults = EnvironmentDefaults(logContent = false), environments = environments))

        assertThat(loggedDuring { runCatching { tools.repeat("OPEN", SECRET, 5) } }).allMatch { SECRET in it }
        assertThat(loggedDuring { runCatching { tools.repeat("CLOSED", SECRET, 5) } }).noneMatch { SECRET in it }
    }

    @Test
    fun `the content sent to a mistyped environment is not logged when one keeps its content out`() {
        val environments = mapOf("OPEN" to environment(EnvironmentType.JIRA), "CLOSED" to environment(EnvironmentType.JIRA).copy(logContent = false))

        val mixed = toolsLoggedWith(HubProperties(environments = environments))
        val open = toolsLoggedWith(HubProperties(environments = environments - "CLOSED"))

        assertThat(loggedDuring { runCatching { mixed.repeat("CLOSD", SECRET, 5) } }).isNotEmpty().noneMatch { SECRET in it }
        assertThat(loggedDuring { runCatching { open.repeat("OPNE", SECRET, 5) } }).allMatch { SECRET in it }
    }

    @Test
    fun `a change in Jira is logged with what it changed or its size`() = FakeJira().use { jira ->
        jira.answer("POST", "/rest/api/2/issue/SHOP-1/comment", 201, """{"id":"93001"}""")
        jira.answer("POST", "/rest/api/2/issue/SHOP-1/attachments", 200, """[{"id":"50001","filename":"plan.txt","size":5}]""")
        val open = jira.properties(readOnly = false, projects = listOf("SHOP"))
        val registry = JiraRegistry(HubProperties(environments = mapOf("OPEN" to open, "CLOSED" to open.copy(logContent = false))))
        val tools = JiraWriteTools(registry, AttachmentDirectory(JiraProperties(attachmentDir = folder.toString()), Clock.systemUTC()))
        fun changes(environment: String) = loggedDuring {
            tools.commentJiraIssue(environment, "SHOP-1", "add", "Hi", null)
            Files.writeString(folder.resolve("plan.txt"), "hello")
            tools.uploadJiraAttachment(environment, "SHOP-1", "plan.txt")
        }

        assertThat(changes("OPEN")).satisfiesExactly(
            { line -> assertThat(line).startsWith("Changed OPEN: POST /rest/api/2/issue/SHOP-1/comment") },
            { line -> assertThat(line).startsWith("Changed OPEN: attached plan.txt to SHOP-1") },
        )
        assertThat(changes("CLOSED")).satisfiesExactly(
            { line -> assertThat(line).startsWith("Changed CLOSED: POST <33 characters>") },
            { line -> assertThat(line).startsWith("Changed CLOSED: attached <8 characters> to <6 characters>") },
        ).noneMatch { "SHOP" in it || "plan" in it }
    }

    @Test
    fun `a change in Grafana is logged with its endpoint or its size`() = FakeJira().use { grafana ->
        grafana.answer("DELETE", "/api/dashboards/uid/orders", 200, "{}")
        val open = environment(EnvironmentType.GRAFANA).copy(url = grafana.url, token = "token", readOnly = false)
        val registry = GrafanaRegistry(HubProperties(environments = mapOf("OPEN" to open, "CLOSED" to open.copy(logContent = false))))
        val tools = GrafanaTools(registry, LokiReader())

        val openLines = loggedDuring { tools.grafanaApiWrite("OPEN", "DELETE", "/api/dashboards/uid/orders", null) }
        val closedLines = loggedDuring { tools.grafanaApiWrite("CLOSED", "DELETE", "/api/dashboards/uid/orders", null) }

        assertThat(openLines.single()).startsWith("Changed OPEN: DELETE /api/dashboards/uid/orders")
        assertThat(closedLines.single()).startsWith("Changed CLOSED: DELETE <26 characters>").doesNotContain("orders")
    }

    private fun environment(type: EnvironmentType) =
        EnvironmentProperties(description = "Test environment", type = type, url = "https://environment.example.internal")

    private fun toolsLoggedWith(hubProperties: HubProperties): RepeatingTools =
        AspectJProxyFactory(RepeatingTools()).apply { addAspect(ToolCallAspect(ToolCallLog(hubProperties), EnvironmentAvailability(hubProperties))) }.getProxy()

    private companion object {
        const val SECRET = "the-words-of-the-note"
    }
}
