package cz.lubos.mcphub.mcp

import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class RemoteMcpRegistryTest {

    private val notes = EnvironmentProperties(
        description = "Team notes",
        type = EnvironmentType.MCP,
        url = "https://notes.example.internal/mcp",
        headers = mapOf("X-Api-Key" to "notes-secret-key"),
    )

    @Test
    fun `an MCP server needs nothing but its address`() {
        val registry = RemoteMcpRegistry(HubProperties(environments = mapOf("NOTES" to notes.copy(headers = emptyMap()))))

        assertThat(registry.names).containsExactly("NOTES")
        assertThat(registry.requireInstance("NOTES").readOnly).isNull()
    }

    @Test
    fun `settings of other types stop the start`() {
        assertThat(failureFor(notes.copy(username = "alex"))).contains("takes no username;")
        assertThat(failureFor(notes.copy(password = "p", token = "t"))).contains("takes no password, token;")
        assertThat(failureFor(notes.copy(schema = "s"))).contains("takes no schema;")
        assertThat(failureFor(notes.copy(readOnly = true))).contains("takes no read-only;", "the tools to publish into tools")
        assertThat(failureFor(notes.copy(tools = listOf("find_note", " ")))).contains("an empty name among its tools")
        assertThat(failureFor(notes.copy(project = "p", projects = listOf("SHOP")))).contains("takes no project, projects;")
    }

    @Test
    fun `headers and tools on another type stop the start`() {
        val grafana = EnvironmentProperties("Logs", EnvironmentType.GRAFANA, "https://grafana.example.internal/", token = "t", headers = mapOf("X-Api-Key" to "k"))

        assertThat(failureFor(grafana)).contains("NOTES is of type GRAFANA, which takes no headers")
        assertThat(failureFor(grafana.copy(headers = emptyMap(), tools = listOf("*")))).contains("NOTES is of type GRAFANA, which takes no tools")
    }

    /** The JDK's own message repeats the value, which is usually a key. */
    @Test
    fun `a header HTTP does not allow stops the start without showing its value`() {
        val failure = assertThrows<IllegalArgumentException> { registryOf(notes.copy(headers = mapOf("X-Api-Key" to "secret\nkey"))) }

        assertThat(failure).hasMessageContaining("cannot send the header X-Api-Key").hasNoCause()
        assertThat(failure.message).doesNotContain("secret")
    }

    private fun registryOf(properties: EnvironmentProperties) = RemoteMcpRegistry(HubProperties(environments = mapOf("NOTES" to properties)))

    private fun failureFor(properties: EnvironmentProperties): String? =
        assertThrows<IllegalArgumentException> { registryOf(properties) }.message
}
