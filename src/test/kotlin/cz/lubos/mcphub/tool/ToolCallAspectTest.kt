package cz.lubos.mcphub.tool

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.logging.ENVIRONMENT_MDC_KEY
import cz.lubos.mcphub.target.EnvironmentAvailability
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest
import org.junit.jupiter.api.Test
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.method.tool.ReturnMode
import org.springframework.ai.mcp.annotation.method.tool.SyncMcpToolMethodCallback
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory
import java.sql.SQLException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tools that only fail. Whatever they throw has to reach the client as a failed tool call, never
 * as a broken response stream.
 */
open class FailingTools {

    @McpTool(name = "checked_failure", description = "Throws a checked exception.")
    open fun checkedFailure(): String =
        throw SQLException("ERROR: value too long for type character varying(10)")

    @McpTool(name = "silent_failure", description = "Throws an exception carrying no message.")
    open fun silentFailure(): String = throw InterruptedException()
}

/** Tools that answer with the environment their log lines would carry. */
open class EnvironmentTools {

    @McpTool(name = "environment_tool", description = "Works on one environment.")
    open fun environmentTool(statement: String, environment: String): String? = MDC.get(ENVIRONMENT_MDC_KEY)

    @McpTool(name = "failing_environment_tool", description = "Fails on one environment.")
    open fun failingEnvironmentTool(environment: String): String = throw IllegalStateException("refused")

    @McpTool(name = "hub_tool", description = "Works on no environment.")
    open fun hubTool(statement: String): String? = MDC.get(ENVIRONMENT_MDC_KEY)
}

class ToolCallAspectTest {

    private val tools = AspectJProxyFactory(FailingTools())
        .apply { addAspect(ToolCallAspect(ToolCallLog(HubProperties()), EnvironmentAvailability(HubProperties()))) }
        .getProxy<FailingTools>()

    @Test
    fun `a checked failure leaves as a runtime exception keeping the original message`() {
        val failure = assertFailsWith<RuntimeException> { tools.checkedFailure() }

        assertEquals("ERROR: value too long for type character varying(10)", failure.message)
        assertTrue(failure.cause is SQLException)
    }

    @Test
    fun `a failure without a message still leaves with one`() {
        val failure = assertFailsWith<RuntimeException> { tools.silentFailure() }

        assertEquals("InterruptedException with no message", failure.message)
    }

    private val environmentTools = AspectJProxyFactory(EnvironmentTools())
        .apply { addAspect(ToolCallAspect(ToolCallLog(HubProperties()), EnvironmentAvailability(HubProperties()))) }
        .getProxy<EnvironmentTools>()

    /** The log pattern shows it as [ORACLE_SALES_DB], so the lines of one call say where it went. */
    @Test
    fun `the log lines of a call carry the environment it works on, and only those`() {
        assertEquals("ORACLE_SALES_DB", environmentTools.environmentTool("select 1 from dual", "ORACLE_SALES_DB"))
        assertNull(MDC.get(ENVIRONMENT_MDC_KEY))

        assertFailsWith<IllegalStateException> { environmentTools.failingEnvironmentTool("ORACLE_SALES_DB") }
        assertNull(MDC.get(ENVIRONMENT_MDC_KEY))
    }

    /** The environment tags the line already, so the arguments leave it out. */
    @Test
    fun `a call is logged with its arguments by name`() {
        val callLogger = LoggerFactory.getLogger(ToolCallLog::class.java) as Logger
        val lines = ListAppender<ILoggingEvent>().apply { start() }
        callLogger.addAppender(lines)
        try {
            environmentTools.environmentTool("select 1 from dual", "ORACLE_SALES_DB")
        } finally {
            callLogger.detachAppender(lines)
        }

        assertTrue(lines.list.first().formattedMessage.endsWith(" → environment_tool(statement=select 1 from dual)"))
    }

    /** The status pages show the parts of a call's lines from these, not from the message. */
    @Test
    fun `the log lines of a call carry its parts as key-value pairs`() {
        val callLogger = LoggerFactory.getLogger(ToolCallLog::class.java) as Logger
        val lines = ListAppender<ILoggingEvent>().apply { start() }
        callLogger.addAppender(lines)
        try {
            environmentTools.environmentTool("select  1\nfrom dual", "ORACLE_SALES_DB")
            assertFailsWith<IllegalStateException> { environmentTools.failingEnvironmentTool("ORACLE_SALES_DB") }
        } finally {
            callLogger.detachAppender(lines)
        }

        val fields = lines.list.map { event -> event.keyValuePairs.associate { it.key to it.value.toString() } - "milliseconds" }
        val call = fields.first().getValue("call")
        val failedCall = fields[2].getValue("call")
        assertEquals(
            listOf(
                mapOf("kind" to "call", "call" to call, "tool" to "environment_tool", "arguments" to """{"statement":"select 1 from dual"}"""),
                mapOf("kind" to "result", "call" to call, "tool" to "environment_tool", "result" to "15 characters"),
                mapOf("kind" to "call", "call" to failedCall, "tool" to "failing_environment_tool", "arguments" to "{}"),
                mapOf("kind" to "failure", "call" to failedCall, "tool" to "failing_environment_tool", "error" to "refused"),
            ),
            fields,
        )
        assertTrue(lines.list.filter { it.formattedMessage.contains(" in ") }.all { event -> event.keyValuePairs.any { it.key == "milliseconds" } })
    }

    /** The session and folder are in the MDC already; a call's lines add the client's name, when it gave one. */
    @Test
    fun `the log lines of a call name the client, and the console line stays as it was`() {
        val callLogger = LoggerFactory.getLogger(ToolCallLog::class.java) as Logger
        val lines = ListAppender<ILoggingEvent>().apply { start() }
        callLogger.addAppender(lines)
        val caller = ToolCaller("a3f9c2e1-7c4d-4f0e", "Claude Code 2.1.341", "D:/work/shop")
        try {
            CurrentToolCaller.with(caller) { environmentTools.environmentTool("select 1 from dual", "ORACLE_SALES_DB") }
            CurrentToolCaller.with(ToolCaller("b7d0e4aa-0000", null, null)) { environmentTools.hubTool("select 2 from dual") }
        } finally {
            callLogger.detachAppender(lines)
        }

        assertTrue(lines.list[0].formattedMessage.endsWith(" → environment_tool(statement=select 1 from dual)"))
        val clients = lines.list.map { event -> event.keyValuePairs.firstOrNull { it.key == "client" }?.value }
        assertEquals(listOf("Claude Code 2.1.341", "Claude Code 2.1.341", null, null), clients)
    }

    @Test
    fun `a tool without an environment leaves the log lines without one`() {
        assertNull(environmentTools.hubTool("ORACLE_SALES_DB"))
    }

    /**
     * The reason the aspect translates at all: without it the MCP layer hands the transport an
     * exception with no message, which it answers with HTTP 500 instead of a tool result.
     */
    @Test
    fun `the mcp layer turns a checked failure into an error result`() {
        val method = FailingTools::class.java.getMethod("checkedFailure")
        val callback = SyncMcpToolMethodCallback(ReturnMode.TEXT, method, tools)

        val result = callback.apply(null, CallToolRequest("checked_failure", emptyMap(), null))

        assertEquals(true, result.isError)
        assertTrue(result.content().toString().contains("value too long"))
    }
}
