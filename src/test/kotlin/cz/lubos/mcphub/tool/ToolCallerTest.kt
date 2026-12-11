package cz.lubos.mcphub.tool

import cz.lubos.mcphub.logging.FOLDER_MDC_KEY
import cz.lubos.mcphub.logging.SESSION_MDC_KEY
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest
import io.modelcontextprotocol.spec.McpSchema.CallToolResult
import org.junit.jupiter.api.Test
import org.slf4j.MDC
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ToolCallerTest {

    private val claudeCode = McpSchema.Implementation("claude-code", "Claude Code", "2.1.341")

    @Test
    fun `a root on a Windows drive is shown as a path`() {
        assertEquals("D:/work/shop", firstFolder(listOf(McpSchema.Root("file:///D:/work/shop", null))))
    }

    @Test
    fun `a root on Linux keeps its leading slash and loses a trailing one`() {
        assertEquals("/home/dev/my project", firstFolder(listOf(McpSchema.Root("file:///home/dev/my%20project/", "project"))))
        assertEquals("/", firstFolder(listOf(McpSchema.Root("file:///", null))))
    }

    /** Only the first root names the folder; a root that is not a file, or not a URI at all, stays as it came. */
    @Test
    fun `an odd root stays as it came`() {
        assertEquals("https://example.com/repo", firstFolder(listOf(McpSchema.Root("https://example.com/repo", null))))
        assertEquals("not a uri %%", firstFolder(listOf(McpSchema.Root("not a uri %%", null))))
        assertEquals("C:/a", firstFolder(listOf(McpSchema.Root("file:///C:/a", null), McpSchema.Root("file:///C:/b", null))))
        assertNull(firstFolder(emptyList()))
        assertNull(firstFolder(null))
        assertNull(firstFolder(listOf(McpSchema.Root("", null))))
    }

    @Test
    fun `the client is named by its title, otherwise by its name, with its version`() {
        assertEquals("Claude Code 2.1.341", clientName(claudeCode))
        assertEquals("cursor 1.2", clientName(McpSchema.Implementation("cursor", "1.2")))
        assertEquals("cursor 1.0", clientName(McpSchema.Implementation("cursor", "", "1.0")))
        assertNull(clientName(null))
    }

    @Test
    fun `the session is shortened to its first eight characters`() {
        assertNull(ToolCaller(null, null, null).shortSession)
        assertEquals("a3f9c2e1", ToolCaller("a3f9c2e1-7c4d", null, null).shortSession)
        assertEquals("abc", ToolCaller("abc", null, null).shortSession)
    }

    @Test
    fun `the folder is asked for once per session, and only of a client that has roots`() {
        val callers = ToolCallers()
        val asked = AtomicInteger()
        val roots = { asked.incrementAndGet(); listOf(McpSchema.Root("file:///D:/work/shop", null)) }

        assertEquals("D:/work/shop", callers.callerOf("session-1", claudeCode, true, roots).folder)
        assertEquals("D:/work/shop", callers.callerOf("session-1", claudeCode, true, roots).folder)
        assertNull(callers.callerOf("session-2", claudeCode, false, roots).folder)
        assertNull(callers.callerOf(null, claudeCode, true, roots).folder)

        assertEquals(1, asked.get())
    }

    /** A client that is slow to answer gets its first call logged without the folder, and its later calls with it. */
    @Test
    fun `a slow answer does not hold the call up and serves the later calls`() {
        val callers = ToolCallers()
        val answer = CountDownLatch(1)
        val roots = { answer.await(5, TimeUnit.SECONDS); listOf(McpSchema.Root("file:///D:/work/billing", null)) }

        val startedAt = System.nanoTime()
        val first = callers.callerOf("slow", claudeCode, true, roots)
        val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)

        assertNull(first.folder)
        assertEquals("Claude Code 2.1.341", first.client)
        assertTrue(waited < 3_000, "waited $waited ms")
        answer.countDown()
        val later = (1..50).firstNotNullOfOrNull { Thread.sleep(20); callers.callerOf("slow", claudeCode, true, roots).folder }
        assertEquals("D:/work/billing", later)
    }

    @Test
    fun `a client that fails to answer is only left without a folder`() {
        val callers = ToolCallers()

        val caller = callers.callerOf("failing", claudeCode, true) { error("roots/list is not supported") }

        assertEquals(ToolCaller("failing", "Claude Code 2.1.341", null), caller)
        assertNull(callers.callerOf("empty", null, true) { null }.folder)
    }

    @Test
    fun `no exchange means no caller`() {
        assertNull(ToolCallers().callerOf(null))
    }

    @Test
    fun `a tool knows its caller while it runs, its lines carry the session and folder, and the thread forgets both`() {
        val caller = ToolCaller("a3f9c2e1-7c4d", "Claude Code 2.1.341", "D:/work/shop")
        var seen: ToolCaller? = null
        var tags: List<String?> = emptyList()
        val tool = toolAnswering {
            seen = CurrentToolCaller.get()
            tags = listOf(MDC.get(SESSION_MDC_KEY), MDC.get(FOLDER_MDC_KEY))
        }

        withCaller(tool) { caller }.callHandler().apply(null, CallToolRequest("probe", emptyMap()))

        assertEquals(caller, seen)
        assertEquals(listOf("a3f9c2e1", "D:/work/shop"), tags)
        assertNull(CurrentToolCaller.get())
        assertNull(MDC.get(SESSION_MDC_KEY))
        assertNull(MDC.get(FOLDER_MDC_KEY))
    }

    @Test
    fun `a caller that cannot be found does not fail the tool`() {
        var ran = false
        val tool = toolAnswering { ran = true }

        val result = withCaller(tool) { error("the exchange is broken") }.callHandler().apply(null, CallToolRequest("probe", emptyMap()))

        assertTrue(ran)
        assertEquals("done", (result.content().single() as McpSchema.TextContent).text())
        assertEquals(tool.tool(), withCaller(tool) { null }.tool())
    }

    private fun toolAnswering(work: () -> Unit) = SyncToolSpecification(
        McpSchema.Tool.builder().name("probe").description("Probes.").inputSchema(McpSchema.JsonSchema("object", emptyMap(), emptyList(), null, null, null)).build(),
    ) { _, _ ->
        work()
        CallToolResult.builder().addTextContent("done").build()
    }
}
