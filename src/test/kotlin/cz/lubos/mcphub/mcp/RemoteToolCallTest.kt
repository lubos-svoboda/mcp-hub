package cz.lubos.mcphub.mcp

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import cz.lubos.mcphub.status.ToolCountView
import cz.lubos.mcphub.support.FakeMcpServer
import cz.lubos.mcphub.support.FakeMcpServer.Companion.textResult
import cz.lubos.mcphub.support.FakeMcpServer.Companion.tool
import cz.lubos.mcphub.target.ConnectionProbe
import cz.lubos.mcphub.target.EnvironmentAvailability
import cz.lubos.mcphub.tool.HubTools
import io.modelcontextprotocol.client.McpClient
import io.modelcontextprotocol.client.McpSyncClient
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport
import io.modelcontextprotocol.spec.McpSchema
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The whole way of a call: a client connected to the running hub, and the MCP server behind it. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RemoteToolCallTest(
    @Autowired private val probe: ConnectionProbe,
    @Autowired private val hubTools: HubTools,
    @Autowired private val environmentAvailability: EnvironmentAvailability,
    @LocalServerPort private val port: Int,
) {

    private val toolLists = LinkedBlockingQueue<List<String>>()
    private val lines = ListAppender<ILoggingEvent>()
    private val rootLogger = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
    private lateinit var client: McpSyncClient

    @BeforeEach
    fun connect() {
        notes.tools = TOOLS
        notes.onCall = { textResult("done") }
        notes.protocolError = null
        notes.calls.clear()
        probe.probeAll()
        client = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://127.0.0.1:$port").openConnectionOnStartup(false).build())
            .toolsChangeConsumer { tools -> toolLists += tools.map { it.name() } }
            .build()
        client.initialize()
        lines.start()
        rootLogger.addAppender(lines)
    }

    @AfterEach
    fun disconnect() {
        rootLogger.detachAppender(lines)
        client.close()
    }

    @Test
    fun `a call reaches the server under the tool's own name and brings its answer back`() {
        notes.onCall = { textResult("Buy milk") }

        val result = call("notes_create_note", "text" to SECRET_TEXT)

        assertThat(result.isError).isNotEqualTo(true)
        assertThat(textOf(result)).isEqualTo("Buy milk")
        assertThat(notes.calls.map { it.tool to it.arguments["text"].asText() }).containsExactly("create_note" to SECRET_TEXT)
    }

    @Test
    fun `a connected client is told when the tools change`() {
        notes.tools = TOOLS + tool("archive_note")

        // The event stream of the client may open a moment after it connected, so the change is made until it is heard.
        var heard: List<String>? = null
        repeat(20) {
            if (heard == null) {
                probe.probeAll()
                heard = toolLists.poll(500, TimeUnit.MILLISECONDS)
                if (heard == null) notes.tools = if (notes.tools.size > TOOLS.size) TOOLS else TOOLS + tool("archive_note")
            }
        }

        assertThat(heard).isNotNull().contains("notes_create_note", "list_environments")
    }

    @Test
    fun `a change of many tools is told once`() {
        awaitEventStream()

        environmentAvailability.switchOff("NOTES")
        val withoutNotes = toolLists.poll(5, TimeUnit.SECONDS)
        val furtherNotice = toolLists.poll(1, TimeUnit.SECONDS)
        environmentAvailability.switchOn("NOTES")
        val withNotes = toolLists.poll(5, TimeUnit.SECONDS)

        assertThat(withoutNotes).isNotNull().contains("open_notes_find_note").doesNotContain("notes_find_note", "notes_create_note")
        assertThat(furtherNotice).describedAs("a second notice of the same change").isNull()
        assertThat(withNotes).isNotNull().contains("notes_find_note", "notes_create_note")
    }

    /** The event stream of the client may open a moment after it connected; until then it hears of no change. */
    private fun awaitEventStream() {
        var tools = TOOLS
        repeat(20) {
            tools = if (tools == TOOLS) TOOLS + tool("archive_note") else TOOLS
            notes.tools = tools
            probe.probeAll()
            if (toolLists.poll(500, TimeUnit.MILLISECONDS) != null) {
                generateSequence { toolLists.poll(500, TimeUnit.MILLISECONDS) }.count()
                return
            }
        }
        error("The client heard of no change")
    }

    @Test
    fun `with log-content false the log has the size of the arguments and of the answer, never their text`() {
        notes.onCall = { textResult(SECRET_ANSWER) }
        call("notes_create_note", "text" to SECRET_TEXT, "tags" to listOf(SECRET_TEXT))
        notes.onCall = { textResult(SECRET_ANSWER, isError = true) }
        val refused = call("notes_create_note", "text" to SECRET_TEXT)

        assertThat(refused.isError).isTrue()
        assertThat(textOf(refused)).isEqualTo(SECRET_ANSWER)
        val messages = lines.list.map { it.formattedMessage }
        assertThat(messages)
            .anyMatch { it.endsWith("→ notes_create_note(text=<${SECRET_TEXT.length} characters>, tags=<1 items>)") }
            .anyMatch { it.endsWith("ms, ${SECRET_ANSWER.length} characters") }
            .anyMatch { it.endsWith("the server answered with an error of ${SECRET_ANSWER.length} characters") }
        assertNothingSecretLogged()
        assertThat(lines.list.filter { "notes_create_note" in it.formattedMessage }.map { it.mdcPropertyMap["environment"] }).containsOnly("NOTES")
    }

    @Test
    fun `the log has the arguments and the error of a call by default, but not its answer`() {
        notes.onCall = { textResult(SECRET_ANSWER) }
        call("open_notes_create_note", "text" to SECRET_TEXT, "tags" to listOf("home"))
        notes.onCall = { textResult("no room for $SECRET_TEXT", isError = true) }
        call("open_notes_create_note", "text" to SECRET_TEXT)

        val messages = lines.list.map { it.formattedMessage }
        assertThat(messages)
            .anyMatch { it.endsWith("→ open_notes_create_note(text=$SECRET_TEXT, tags=[home])") }
            .anyMatch { it.endsWith("ms, ${SECRET_ANSWER.length} characters") }
            .anyMatch { it.endsWith("ms: no room for $SECRET_TEXT") }
            .noneMatch { SECRET_ANSWER in it }
    }

    /** The library logs such an error itself, with all its words. */
    @Test
    fun `an error of the protocol is logged by the hub alone, so log-content decides about it too`() {
        notes.protocolError = "Invalid text: $SECRET_TEXT"

        val refused = call("notes_create_note", "text" to SECRET_TEXT)

        assertThat(textOf(refused)).contains(SECRET_TEXT)
        assertNothingSecretLogged()
        call("open_notes_create_note", "text" to "a")
        assertThat(lines.list.map { it.formattedMessage }.filter { SECRET_TEXT in it }).singleElement().asString()
            .contains("✗ open_notes_create_note failed", "Invalid text: $SECRET_TEXT")
    }

    /** The library checks the arguments against the schema before the hub sees the call, and logs what is wrong itself. */
    @Test
    fun `an argument the schema does not allow is refused without its value in the log`() {
        listOf(
            call("notes_create_note", "text" to listOf(SECRET_TEXT)),
            call("notes_create_note", "text" to "a", "color" to SECRET_TEXT),
            call("notes_create_note", "text" to "a", "code" to SECRET_TEXT),
            call("notes_create_note", "text" to "a", "short" to SECRET_TEXT),
        ).forEach { assertThat(it.isError).isTrue() }

        assertThat(notes.calls).isEmpty()
        assertNothingSecretLogged()
    }

    /** The server may have made the change before the time ran out, so a second attempt could make it twice. */
    @Test
    fun `a call without an answer is not repeated and says the change may have happened`() {
        notes.onCall = {
            Thread.sleep(1_500)
            textResult("late")
        }

        val result = call("notes_create_note", "text" to SECRET_TEXT)

        assertThat(result.isError).isTrue()
        assertThat(textOf(result)).contains("NOTES did not answer in time", "check before repeating it")
        assertThat(notes.calls).hasSize(1)
        assertNothingSecretLogged()
    }

    @Test
    fun `a refused or unreachable server fails the call with the reason and no doubt about a change`() {
        notes.refusal = 401
        val refused = try {
            call("notes_create_note", "text" to SECRET_TEXT)
        } finally {
            notes.refusal = null
        }
        notes.stop()
        val unreachable = try {
            call("notes_create_note", "text" to SECRET_TEXT)
        } finally {
            notes.start()
        }

        assertThat(refused.isError).isTrue()
        assertThat(textOf(refused)).contains("NOTES refused the hub (HTTP 401)").doesNotContain("may have carried")
        assertThat(unreachable.isError).isTrue()
        assertThat(textOf(unreachable)).startsWith("NOTES failed").doesNotContain("may have carried")
        assertThat(notes.calls).isEmpty()
        assertNothingSecretLogged()
    }

    @Test
    fun `a long answer is cut with a note`() {
        notes.onCall = { textResult("x".repeat(MAX_CHARACTERS + 1)) }

        val text = textOf(call("notes_create_note", "text" to "a"))

        assertThat(text).startsWith("x".repeat(MAX_CHARACTERS) + "\n… cut at $MAX_CHARACTERS characters")
    }

    /** Pictures come as one line of JSON, which the library once searched from the start again with every piece received. */
    @Test
    fun `a picture of several megabytes arrives whole`() {
        val picture = "0123456789abcdef".repeat(LARGE_ANSWER_CHARACTERS / 16)
        notes.onCall = { mapOf("content" to listOf(mapOf("type" to "image", "data" to picture, "mimeType" to "image/jpeg"))) }

        val result = call("large_notes_find_note", "text" to "a")

        assertThat(result.isError).isNotEqualTo(true)
        val image = result.content().single() as McpSchema.ImageContent
        assertThat(image.mimeType()).isEqualTo("image/jpeg")
        assertThat(image.data()).hasSize(picture.length)
        assertThat(image.data() == picture).describedAs("the picture is unchanged").isTrue()
    }

    @Test
    fun `an answer with structured content alone is passed on as text`() {
        notes.onCall = { mapOf("content" to emptyList<Any>(), "structuredContent" to mapOf("id" to 7)) }

        assertThat(textOf(call("notes_create_note", "text" to "a"))).isEqualTo("""{"id":7}""")
    }

    @Test
    fun `list_environments passes on how the server wants its tools used and how many are enabled`() {
        val environment = hubTools.listEnvironments().single { it.name == "NOTES" }

        assertThat(environment.instructions).isEqualTo(FakeMcpServer.INSTRUCTIONS)
        assertThat(environment.readOnly).isNull()
        assertThat(environment.tools).isEqualTo(ToolCountView(enabled = 2, offered = 2))
    }

    private fun call(tool: String, vararg arguments: Pair<String, Any>): McpSchema.CallToolResult =
        client.callTool(McpSchema.CallToolRequest.builder(tool).arguments(mapOf(*arguments)).build())

    private fun textOf(result: McpSchema.CallToolResult): String =
        result.content().filterIsInstance<McpSchema.TextContent>().joinToString("") { it.text() }

    private fun assertNothingSecretLogged() {
        val logged = lines.list.joinToString("\n") { event ->
            listOf(event.formattedMessage, event.keyValuePairs, event.throwableProxy?.message).joinToString(" ")
        }
        assertThat(logged).isNotEmpty().doesNotContain(SECRET_TEXT, SECRET_ANSWER, FakeMcpServer.API_KEY)
    }

    companion object {
        private const val SECRET_TEXT = "the-words-of-the-note"
        private const val SECRET_ANSWER = "the-words-of-the-answer"
        private const val MAX_CHARACTERS = 1_000
        private const val LARGE_ANSWER_CHARACTERS = 7 * 1024 * 1024

        private val CREATE_NOTE = tool("create_note", onlyReads = false) + (
            "inputSchema" to mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "text" to mapOf("type" to "string"),
                    "color" to mapOf("type" to "string", "enum" to listOf("red", "blue")),
                    "code" to mapOf("type" to "string", "pattern" to "^[0-9]+$"),
                    "short" to mapOf("type" to "string", "maxLength" to 3),
                ),
                "required" to listOf("text"),
            )
            )
        private val TOOLS = listOf(tool("find_note", onlyReads = true), CREATE_NOTE)
        private val notes = FakeMcpServer()

        @JvmStatic
        @DynamicPropertySource
        fun environment(registry: DynamicPropertyRegistry) {
            val notesProperties = mapOf(
                "type" to "MCP",
                "description" to "Team notes",
                "url" to notes.url,
                "headers.X-Api-Key" to FakeMcpServer.API_KEY,
                "tools" to "*",
                "socket-read-timeout-seconds" to "1",
                "max-response-characters" to MAX_CHARACTERS.toString(),
            )
            val environments = mapOf(
                "NOTES" to notesProperties + ("log-content" to "false"),
                "OPEN_NOTES" to notesProperties,
                // With time to spare, so that a slow machine does not fail the test of a large answer.
                "LARGE_NOTES" to notesProperties + ("socket-read-timeout-seconds" to "120"),
            )
            environments.forEach { (name, properties) ->
                properties.forEach { (property, value) -> registry.add("mcp-hub.environments.$name.$property") { value } }
            }
            registry.add("mcp-hub.probe.interval-seconds") { "3600" }
        }

        @JvmStatic
        @AfterAll
        fun stop() = notes.close()
    }
}
