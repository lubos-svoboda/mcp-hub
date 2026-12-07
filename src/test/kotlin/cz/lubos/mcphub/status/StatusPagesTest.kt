package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.target.ConnectionState
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class StatusPagesTest {

    /** An environment of a kind missing from the order would not show on the status page at all. */
    @Test
    fun `every kind of environment has its section and its logo`() {
        assertThat(KIND_ORDER).containsExactlyInAnyOrder(*EnvironmentType.entries.toTypedArray())
        for (type in EnvironmentType.entries) {
            assertThat(javaClass.getResource("/static/logos/${type.name.lowercase()}.svg")).describedAs("logo of $type").isNotNull()
            assertThat(logo(type)).contains("""src="/logos/${type.name.lowercase()}.svg"""")
        }
    }

    @Test
    fun `one environment down makes the page read as down, one connecting as connecting`() {
        assertThat(overallState(listOf(ConnectionState.UP, ConnectionState.CONNECTING, ConnectionState.DOWN))).isEqualTo(ConnectionState.DOWN)
        assertThat(overallState(listOf(ConnectionState.UP, ConnectionState.CONNECTING))).isEqualTo(ConnectionState.CONNECTING)
        assertThat(overallState(listOf(ConnectionState.UP))).isEqualTo(ConnectionState.UP)
        assertThat(overallState(emptyList())).isEqualTo(ConnectionState.UP)
    }

    /** Without script the page still updates itself, by reloading. */
    @Test
    fun `the head reloads the page without script and shows the overall state as the favicon`() {
        assertThat(pageHead("MCP Hub status", ConnectionState.DOWN, 10))
            .contains("""<noscript><meta http-equiv="refresh" content="10"></noscript>""")
            .contains("""<link rel="icon" id="favicon" href="data:image/svg+xml,%3Csvg """)
            .contains("color='%23d93a30'")
            .contains("%3Ccircle cx='12' cy='12' r='3' fill='currentColor'/%3E")
            .doesNotContain("\"/%3E")
    }

    /** The page compares it with the one it was loaded with and loads itself again whole when the hub restarted. */
    @Test
    fun `every page of one run of the hub carries the same run id`() {
        val runId = Regex("""<meta name="mcp-hub-run" content="([0-9a-f-]{36})">""")

        val first = runId.find(pageHead("MCP Hub status", ConnectionState.UP, 10))?.groupValues?.get(1)
        val second = runId.find(pageHead("JIRA – MCP Hub", ConnectionState.DOWN, 2))?.groupValues?.get(1)

        assertThat(first).isNotNull().isEqualTo(second)
    }

    @Test
    fun `escaped text is safe in a double-quoted attribute`() {
        assertThat(escape("""a "b" <c> & d""")).isEqualTo("a &quot;b&quot; &lt;c&gt; &amp; d")
    }
}
