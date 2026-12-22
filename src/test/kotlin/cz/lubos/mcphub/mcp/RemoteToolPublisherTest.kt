package cz.lubos.mcphub.mcp

import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.support.FakeMcpServer
import cz.lubos.mcphub.support.FakeMcpServer.Companion.tool
import cz.lubos.mcphub.support.PublishedRemoteTools
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class RemoteToolPublisherTest {

    private val notes = FakeMcpServer(tool("find_note", onlyReads = true), tool("create_note", onlyReads = false), tool("move_note"))
    private val opened = mutableListOf<AutoCloseable>(notes)

    @AfterEach
    fun close() = opened.asReversed().forEach(AutoCloseable::close)

    /** A tool whose server says nothing about it may write, so it is held back too. */
    @Test
    fun `a read-only environment publishes only the tools marked as reading`() {
        val hub = hubWith("NOTES" to notes.environment(readOnly = true))

        assertThat(hub.check("NOTES")).isNull()

        assertThat(hub.names).containsExactly("notes_find_note")
        assertThat(hub.publisher.toolsOf("NOTES").map { it.name to it.readOnly })
            .containsExactly("notes_find_note" to true, "notes_create_note" to false, "notes_move_note" to false)
    }

    @Test
    fun `a writable environment publishes every tool`() {
        val hub = hubWith("NOTES" to notes.environment(readOnly = false))

        assertThat(hub.check("NOTES")).isNull()

        assertThat(hub.names).containsExactlyInAnyOrder("notes_find_note", "notes_create_note", "notes_move_note")
    }

    @Test
    fun `a published tool keeps its description, schema and annotations and loses its output schema`() {
        notes.tools = listOf(tool("find_note", onlyReads = true, description = "Finds a note") + ("outputSchema" to mapOf("type" to "object")))
        val hub = hubWith("NOTES" to notes.environment())
        hub.check("NOTES")

        val published = hub.published("notes_find_note")

        assertThat(published.description()).isEqualTo("Finds a note")
        assertThat(published.inputSchema()["required"]).isEqualTo(listOf("text"))
        assertThat(published.annotations().readOnlyHint()).isTrue()
        assertThat(published.outputSchema()).isNull()
    }

    @Test
    fun `a read-only environment without a single reading tool says why nothing is published`() {
        notes.tools = listOf(tool("create_note"))
        val hub = hubWith("NOTES" to notes.environment())

        assertThat(hub.check("NOTES")).contains("None of the 1 tools is published", "readOnlyHint")
        assertThat(hub.names).isEmpty()
    }

    @Test
    fun `a server without tools is noted`() {
        notes.tools = emptyList()

        assertThat(hubWith("NOTES" to notes.environment()).check("NOTES")).isEqualTo("The server offers no tools.")
    }

    /** Adding a tool would silently replace the hub's own of that name. */
    @Test
    fun `a tool never replaces one of the hub's own`() {
        val hub = hubWith("NOTES" to notes.environment())
        hub.addHubTool("notes_find_note")

        assertThat(hub.check("NOTES")).isEqualTo("Not published: notes_find_note (another tool has that name).")

        assertThat(hub.published("notes_find_note").description()).isEqualTo("The hub's own")
    }

    @Test
    fun `of two environments arriving at one name the first keeps it`() {
        val teamNotes = FakeMcpServer(tool("note", onlyReads = true, description = "Of the team")).also(opened::add)
        val otherNotes = FakeMcpServer(tool("team_note", onlyReads = true, description = "Of the others")).also(opened::add)
        val hub = hubWith("NOTES_TEAM" to teamNotes.environment(), "NOTES" to otherNotes.environment())

        assertThat(hub.check("NOTES_TEAM")).isNull()
        assertThat(hub.check("NOTES")).contains("notes_team_note (another tool has that name)")

        assertThat(hub.published("notes_team_note").description()).isEqualTo("Of the team")
    }

    @Test
    fun `a tool with an invalid name or schema is left out and the others are published`() {
        notes.tools = listOf(
            tool("find note", onlyReads = true),
            tool("list_notes", onlyReads = true) + ("inputSchema" to mapOf("type" to 5)),
            tool("find_note", onlyReads = true),
        )
        val hub = hubWith("NOTES" to notes.environment())

        assertThat(hub.check("NOTES")).contains("notes_find note (", "notes_list_notes (")
        assertThat(hub.names).containsExactly("notes_find_note")
    }

    @Test
    fun `a server that starts after the hub gets its tools published by a later check`() {
        notes.stop()
        val hub = hubWith("NOTES" to notes.environment())
        assertThat(assertThrows<IllegalStateException> { hub.check("NOTES") }).hasMessageContaining("NOTES failed")
        assertThat(hub.names).isEmpty()

        notes.start()

        assertThat(hub.check("NOTES")).isNull()
        assertThat(hub.names).containsExactly("notes_find_note")
    }

    @Test
    fun `added, changed and removed tools are followed`() {
        notes.tools = listOf(tool("find_note", onlyReads = true), tool("list_notes", onlyReads = true))
        val hub = hubWith("NOTES" to notes.environment())
        hub.check("NOTES")

        notes.tools = listOf(tool("find_note", onlyReads = true, description = "Now by words"), tool("read_note", onlyReads = true))
        hub.check("NOTES")

        assertThat(hub.names).containsExactlyInAnyOrder("notes_find_note", "notes_read_note")
        assertThat(hub.published("notes_find_note").description()).isEqualTo("Now by words")
    }

    @Test
    fun `published tools stay while their server is unreachable`() {
        val hub = hubWith("NOTES" to notes.environment())
        hub.check("NOTES")

        notes.stop()

        assertThrows<IllegalStateException> { hub.check("NOTES") }
        assertThat(hub.names).containsExactly("notes_find_note")
    }

    @Test
    fun `the headers reach the server, and a refusal names neither them nor their values`() {
        val hub = hubWith("NOTES" to notes.environment())
        hub.check("NOTES")
        assertThat(notes.apiKeys).isNotEmpty().containsOnly(FakeMcpServer.API_KEY)

        notes.refusal = 401

        assertThat(assertThrows<IllegalStateException> { hub.check("NOTES") })
            .hasMessage("NOTES refused the hub (HTTP 401); check the headers it asks for")
            .hasNoCause()
    }

    private fun hubWith(vararg environments: Pair<String, EnvironmentProperties>) =
        PublishedRemoteTools(HubProperties(environments = mapOf(*environments))).also(opened::add)
}
