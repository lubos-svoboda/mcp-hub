package cz.lubos.mcphub.web

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletResponse
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class McpConnectionLogTest {

    private val filter = McpConnectionLog("/mcp")

    /** As Claude Code sends it, with the parts the line does not show cut down. */
    private val claudeCodeInitialize = """
        {"jsonrpc":"2.0","id":0,"method":"initialize","params":{"protocolVersion":"2025-11-25",
         "capabilities":{"roots":{"listChanged":true},"elicitation":{"form":{},"url":{}}},
         "clientInfo":{"name":"claude-code","title":"Claude Code","version":"2.1.341","description":"Anthropic's agentic coding tool"}}}
    """.trimIndent()

    @Test
    fun `an initialize request says who the client is`() {
        assertEquals(
            "Claude Code 2.1.341 (claude-code), protocol 2025-11-25, capabilities: roots, elicitation",
            describeConnection(claudeCodeInitialize.toByteArray()),
        )
    }

    @Test
    fun `a client that says little is described by what it says`() {
        assertEquals(
            "a client that did not name itself, capabilities: none",
            describeConnection("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""".toByteArray()),
        )
        assertEquals(
            "cursor 1.2, protocol 2025-06-18, capabilities: none",
            describeConnection("""{"method":"initialize","params":{"protocolVersion":"2025-06-18","clientInfo":{"name":"cursor","version":"1.2"}}}""".toByteArray()),
        )
    }

    @Test
    fun `any other request is not described`() {
        assertNull(describeConnection("""{"jsonrpc":"2.0","method":"notifications/initialized"}""".toByteArray()))
        assertNull(describeConnection("""[{"method":"initialize"}]""".toByteArray()))
        assertNull(describeConnection(ByteArray(0)))
    }

    @Test
    fun `a connecting client is logged with the whole ID of its session`() {
        val lines = logged {
            run(filter, request(claudeCodeInitialize), answerWithSession = "7f3a2b9e-4ece-4cd1-9c26-cc4fdef2897e")
        }

        assertEquals(
            listOf("MCP session 7f3a2b9e-4ece-4cd1-9c26-cc4fdef2897e connected: Claude Code 2.1.341 (claude-code), protocol 2025-11-25, capabilities: roots, elicitation"),
            lines,
        )
    }

    /** Whatever the client sends, the request goes on as if the filter were not there. */
    @Test
    fun `a request it cannot read is passed on and not logged`() {
        var passedOn = 0
        val lines = logged {
            passedOn += run(filter, request("{not json"), answerWithSession = "7f3a2b9e")
            passedOn += run(filter, request(claudeCodeInitialize), answerWithSession = null)
        }

        assertEquals(2, passedOn)
        assertTrue(lines.isEmpty())
    }

    @Test
    fun `a request of a session, or not to the MCP endpoint, is not copied at all`() {
        assertTrue(filter.skips(request(claudeCodeInitialize).apply { addHeader("Mcp-Session-Id", "7f3a2b9e") }))
        assertTrue(filter.skips(request(claudeCodeInitialize).apply { requestURI = "/status" }))
        assertTrue(filter.skips(request(claudeCodeInitialize).apply { method = "GET" }))
    }

    private fun McpConnectionLog.skips(request: MockHttpServletRequest): Boolean {
        var wrapped = false
        doFilter(request, MockHttpServletResponse(), FilterChain { passed, _ -> wrapped = passed !== request })
        return !wrapped
    }

    private fun request(body: String) = MockHttpServletRequest("POST", "/mcp").apply {
        contentType = "application/json"
        setContent(body.toByteArray())
    }

    /** Lets the request through as the MCP server would: it reads the body and answers with the session's ID. */
    private fun run(filter: McpConnectionLog, request: MockHttpServletRequest, answerWithSession: String?): Int {
        var passedOn = 0
        filter.doFilter(request, MockHttpServletResponse(), FilterChain { passed, response ->
            passed.inputStream.readAllBytes()
            answerWithSession?.let { (response as HttpServletResponse).setHeader("Mcp-Session-Id", it) }
            passedOn++
        })
        return passedOn
    }

    private fun logged(block: () -> Unit): List<String> {
        val logger = LoggerFactory.getLogger(McpConnectionLog::class.java) as Logger
        val lines = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(lines)
        try {
            block()
        } finally {
            logger.detachAppender(lines)
        }
        return lines.list.map { it.formattedMessage }
    }
}
