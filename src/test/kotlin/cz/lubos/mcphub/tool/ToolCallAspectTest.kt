package cz.lubos.mcphub.tool

import cz.lubos.mcphub.logging.ENVIRONMENT_MDC_KEY
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest
import org.junit.jupiter.api.Test
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.method.tool.ReturnMode
import org.springframework.ai.mcp.annotation.method.tool.SyncMcpToolMethodCallback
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
        .apply { addAspect(ToolCallAspect()) }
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
        .apply { addAspect(ToolCallAspect()) }
        .getProxy<EnvironmentTools>()

    /** The log pattern shows it as [ORACLE_REGV_DB], so the lines of one call say where it went. */
    @Test
    fun `the log lines of a call carry the environment it works on, and only those`() {
        assertEquals("ORACLE_REGV_DB", environmentTools.environmentTool("select 1 from dual", "ORACLE_REGV_DB"))
        assertNull(MDC.get(ENVIRONMENT_MDC_KEY))

        assertFailsWith<IllegalStateException> { environmentTools.failingEnvironmentTool("ORACLE_REGV_DB") }
        assertNull(MDC.get(ENVIRONMENT_MDC_KEY))
    }

    @Test
    fun `a tool without an environment leaves the log lines without one`() {
        assertNull(environmentTools.hubTool("ORACLE_REGV_DB"))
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
