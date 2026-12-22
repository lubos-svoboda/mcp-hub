package cz.lubos.mcphub.tool

import cz.lubos.mcphub.config.EnvironmentType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.McpToolParam
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner

class ToolCatalogTest {

    @Test
    fun `every tool of the hub is listed with its kind of environment, mode and parameters`() {
        val catalog = ToolCatalog(toolBeansOnly())

        val getIssue = catalog.tools.single { it.name == "get_jira_issue" }
        assertThat(getIssue.environmentTypes).containsExactly(EnvironmentType.JIRA)
        assertThat(getIssue.readOnly).isTrue()
        assertThat(getIssue.parameters.map { "${it.name}:${it.required}" }).containsExactly("environment:true", "keys:true", "changelog:false")
        assertThat(catalog.tools.single { it.name == "create_jira_issue" }.readOnly).isFalse()
        assertThat(catalog.tools.single { it.name == "run_sql_query" }.environmentTypes)
            .containsExactlyInAnyOrder(EnvironmentType.ORACLE, EnvironmentType.POSTGRESQL, EnvironmentType.MSSQL)
        assertThat(catalog.toolsForEveryEnvironment().map { it.name }).containsExactly("list_environments")
        assertThat(catalog.toolsFor(EnvironmentType.JIRA)).hasSize(15)
        // Every kind of environment has tools, so no detail page is left empty; an MCP server brings its own.
        (EnvironmentType.entries - EnvironmentType.MCP).forEach { type -> assertThat(catalog.toolsFor(type)).describedAs(type.name).isNotEmpty() }
    }

    @Test
    fun `a tool naming its environment in an unknown way stops the catalog`() {
        val context = AnnotationConfigApplicationContext().apply {
            registerBeanDefinition("oddTool", RootBeanDefinition(UnknownEnvironmentTool::class.java))
            refresh()
        }

        val failure = assertThrows<IllegalStateException> { ToolCatalog(context).tools }

        assertThat(failure.message).startsWith("Tool odd_tool names its environment in a way the status page does not know")
    }

    /** The tool classes as bean definitions only, so their dependencies need not exist. */
    private fun toolBeansOnly() = AnnotationConfigApplicationContext().apply {
        ClassPathBeanDefinitionScanner(this).apply { beanDefinitionDefaults.isLazyInit = true }.scan("cz.lubos.mcphub.tool")
        refresh()
    }

    class UnknownEnvironmentTool {
        @McpTool(name = "odd_tool", description = "Odd")
        fun odd(@McpToolParam(required = true, description = "Some environment") environment: String) = environment
    }
}
