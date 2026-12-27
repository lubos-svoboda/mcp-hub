package cz.lubos.mcphub.mcp

import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.support.FakeMcpServer
import cz.lubos.mcphub.support.FakeMcpServer.Companion.tool
import cz.lubos.mcphub.support.PublishedRemoteTools
import cz.lubos.mcphub.target.EnvironmentAvailability
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class RemoteToolPublisherTest {

    private val notes = FakeMcpServer(tool("find_note", onlyReads = true), tool("create_note", onlyReads = false), tool("move_note"))
    private val opened = mutableListOf<AutoCloseable>(notes)

    @AfterEach
    fun close() = opened.asReversed().forEach(AutoCloseable::close)

    @Test
    fun `nothing is published until tools are enabled`() {
        val hub = hubWith("NOTES" to notes.environment(tools = emptyList()))

        assertThat(hub.check("NOTES")).isNull()

        assertThat(hub.names).isEmpty()
        assertThat(hub.statesOf("NOTES").values).containsOnly(OfferedToolState.Disabled).hasSize(3)
    }

    /** The server's hints play no part in it: move_note says nothing about itself and create_note says it writes. */
    @Test
    fun `only the tools listed by name or pattern are published`() {
        val hub = hubWith("NOTES" to notes.environment(tools = listOf("find_note", "cre*")))

        assertThat(hub.check("NOTES")).isNull()

        assertThat(hub.names).containsExactlyInAnyOrder("notes_find_note", "notes_create_note")
        assertThat(hub.statesOf("NOTES")).isEqualTo(
            mapOf("find_note" to OfferedToolState.Enabled, "create_note" to OfferedToolState.Enabled, "move_note" to OfferedToolState.Disabled),
        )
        assertThat(hub.registry.requireInstance("NOTES").tools!!.map { it.description.readOnly }).containsExactly(true, false, null)
    }

    @Test
    fun `a star enables every tool, also one the server adds later`() {
        val hub = hubWith("NOTES" to notes.environment(tools = listOf("*")))
        hub.check("NOTES")
        notes.tools += tool("archive_note")

        assertThat(hub.check("NOTES")).isNull()

        assertThat(hub.names).containsExactlyInAnyOrder("notes_find_note", "notes_create_note", "notes_move_note", "notes_archive_note")
    }

    @Test
    fun `a tool the server adds later stays disabled when it is not listed`() {
        val hub = hubWith("NOTES" to notes.environment(tools = listOf("find_note")))
        hub.check("NOTES")
        notes.tools += tool("delete_note")

        hub.check("NOTES")

        assertThat(hub.names).containsExactly("notes_find_note")
        assertThat(hub.statesOf("NOTES")["delete_note"]).isEqualTo(OfferedToolState.Disabled)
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

    /** Adding a tool would silently replace the hub's own of that name. */
    @Test
    fun `a tool never replaces one of the hub's own`() {
        val hub = hubWith("NOTES" to notes.environment(tools = listOf("find_note")))
        hub.addHubTool("notes_find_note")

        assertThat(hub.check("NOTES")).isEqualTo("Not published: notes_find_note (another tool has that name).")

        assertThat(hub.published("notes_find_note").description()).isEqualTo("The hub's own")
        assertThat(hub.statesOf("NOTES")).containsEntry("find_note", OfferedToolState.NotPublished("another tool has that name"))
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
        val hub = hubWith("NOTES" to notes.environment(tools = listOf("find_note")))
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
        val hub = hubWith("NOTES" to notes.environment(tools = listOf("find_note")))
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

    @Test
    fun `the tools of a server switched off are withdrawn, a check still running does not bring them back`() {
        val hubProperties = HubProperties(environments = mapOf("NOTES" to notes.environment(tools = listOf("find_note"))))
        val availability = EnvironmentAvailability(hubProperties)
        val hub = PublishedRemoteTools(hubProperties, availability).also(opened::add)
        hub.addHubTool("list_environments")
        hub.check("NOTES")
        assertThat(hub.names).containsExactlyInAnyOrder("list_environments", "notes_find_note")

        availability.switchOff("NOTES")
        assertThat(hub.names).containsExactly("list_environments")
        hub.check("NOTES")
        assertThat(hub.names).containsExactly("list_environments")

        availability.switchOn("NOTES")
        hub.check("NOTES")
        assertThat(hub.names).containsExactlyInAnyOrder("list_environments", "notes_find_note")
    }

    private fun PublishedRemoteTools.statesOf(environmentName: String): Map<String, OfferedToolState> =
        registry.requireInstance(environmentName).tools.orEmpty().associate { it.ownName to it.state }

    private fun hubWith(vararg environments: Pair<String, EnvironmentProperties>) =
        PublishedRemoteTools(HubProperties(environments = mapOf(*environments))).also(opened::add)
}
