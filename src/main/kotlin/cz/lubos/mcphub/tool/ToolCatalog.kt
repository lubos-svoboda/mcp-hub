package cz.lubos.mcphub.tool

import cz.lubos.mcphub.config.EnvironmentType
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.McpToolParam
import org.springframework.context.ApplicationContext
import org.springframework.stereotype.Component
import org.springframework.util.ClassUtils
import kotlin.reflect.jvm.kotlinFunction

/** One tool as the status page describes it, taken from the same annotation its client reads. */
data class ToolDescription(
    val name: String,
    val description: String,
    /**
     * False for a tool that changes something, which only a writable environment accepts. Null for a tool of
     * another MCP server that does not say.
     */
    val readOnly: Boolean?,
    /** The kinds of environment the tool works on; empty for a tool that takes no environment. */
    val environmentTypes: Set<EnvironmentType>,
    val parameters: List<ToolParameterDescription>,
)

data class ToolParameterDescription(
    val name: String,
    val required: Boolean,
    val description: String,
)

/**
 * Every MCP tool of the hub, read from the @McpTool annotations of the beans that carry them, so the
 * status page lists exactly what a client is offered. A tool's kind of environment comes from the
 * description its environment parameter shares with every tool of that kind.
 */
@Component
class ToolCatalog(private val applicationContext: ApplicationContext) {

    /** Read on first use, once every tool bean exists. */
    val tools: List<ToolDescription> by lazy { readTools() }

    fun toolsFor(type: EnvironmentType): List<ToolDescription> = tools.filter { type in it.environmentTypes }

    fun toolsForEveryEnvironment(): List<ToolDescription> = tools.filter { it.environmentTypes.isEmpty() }

    private fun readTools(): List<ToolDescription> =
        applicationContext.beanDefinitionNames
            .mapNotNull { beanName -> applicationContext.getType(beanName)?.let(ClassUtils::getUserClass) }
            .distinct()
            .flatMap { beanClass -> beanClass.declaredMethods.toList() }
            .mapNotNull { method -> method.getAnnotation(McpTool::class.java)?.let { tool -> describe(method, tool) } }
            .sortedBy(ToolDescription::name)

    private fun describe(method: java.lang.reflect.Method, tool: McpTool): ToolDescription {
        // Kotlin's own reflection, because the class files need not keep parameter names for Java's.
        val names = method.kotlinFunction?.parameters?.drop(1)?.map { it.name }
        val parameters = method.parameters.mapIndexedNotNull { index, parameter ->
            parameter.getAnnotation(McpToolParam::class.java)?.let { annotation ->
                ToolParameterDescription(
                    name = names?.getOrNull(index) ?: parameter.name,
                    required = annotation.required,
                    description = annotation.description,
                )
            }
        }
        val environment = parameters.firstOrNull { it.name == ENVIRONMENT_PARAMETER }
        val types = environment?.let {
            checkNotNull(TYPES_BY_ENVIRONMENT_DESCRIPTION[it.description]) {
                "Tool ${tool.name} names its environment in a way the status page does not know; give it one of the " +
                    "environment descriptions in ToolParameters.kt."
            }
        }.orEmpty()
        return ToolDescription(
            name = tool.name,
            description = tool.description,
            readOnly = tool.annotations.readOnlyHint,
            environmentTypes = types,
            parameters = parameters,
        )
    }

    private companion object {
        const val ENVIRONMENT_PARAMETER = "environment"

        val TYPES_BY_ENVIRONMENT_DESCRIPTION = mapOf(
            DATABASE_ENVIRONMENT to setOf(EnvironmentType.ORACLE, EnvironmentType.POSTGRESQL, EnvironmentType.MSSQL),
            GRAFANA_ENVIRONMENT to setOf(EnvironmentType.GRAFANA),
            HARBOR_ENVIRONMENT to setOf(EnvironmentType.HARBOR),
            ARTIFACTORY_ENVIRONMENT to setOf(EnvironmentType.ARTIFACTORY),
            JIRA_ENVIRONMENT to setOf(EnvironmentType.JIRA),
        )
    }
}
