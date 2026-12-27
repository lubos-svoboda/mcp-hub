package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.entra.EntraAccountRegistry
import cz.lubos.mcphub.entra.PgpassExport
import cz.lubos.mcphub.logging.RecentLog
import cz.lubos.mcphub.support.FakeEntraTokenClient
import cz.lubos.mcphub.support.MutableClock
import cz.lubos.mcphub.target.ConnectionProbe
import cz.lubos.mcphub.target.ConnectionState
import cz.lubos.mcphub.target.EnvironmentAvailability
import cz.lubos.mcphub.target.ProbeTarget
import cz.lubos.mcphub.target.TargetRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.core.env.StandardEnvironment

/** What the pages show of the hub's name, the tags, the profiles and the switches. */
class AvailabilityPageTest {

    private val environments = mapOf(
        "SHOP_DEV" to environment("dev"),
        "SHOP_TEST" to environment("test", "shop"),
        "SHOP_PROD" to environment("prod"),
        "ARCHIVE" to environment("prod").copy(enabled = false),
    )
    private val profiles = mapOf("development" to listOf("dev", "test"), "production" to listOf("prod"))

    @Test
    fun `a configuration without the new settings gives the titles it always had and only switches`() {
        val pages = Pages(HubProperties(environments = mapOf("SHOP" to environment())))
        val page = pages.status.statusAsPage()

        assertThat(page).contains("<title>MCP Hub status</title>", "<h1>MCP Hub</h1>", """action="/status/switch-off/SHOP"""")
            .contains("""<span class="muted">1 environment</span>""")
            .doesNotContain("Profile:", """class="pill tag"""", """<tr class="environment unavailable"""")
        assertThat(pages.log.logPage()).contains("<title>Log – MCP Hub</title>")
        assertThat(pages.status.statusAsJson().single().tags).isEmpty()
    }

    @Test
    fun `the name of the hub is in the title of every page`() {
        val pages = Pages(HubProperties(environments = environments, name = """Shop <"A">"""))

        assertThat(pages.status.statusAsPage())
            .contains("<title>Shop &lt;&quot;A&quot;&gt; – MCP Hub</title>", "<h1>Shop &lt;&quot;A&quot;&gt; – MCP Hub</h1>")
        assertThat(pages.log.logPage()).contains("<title>Log – Shop &lt;&quot;A&quot;&gt;</title>")
        assertThat(pageTitle("SHOP_DEV", HubProperties(name = "Home"))).isEqualTo("SHOP_DEV – Home")
        assertThat(pageTitle("SHOP_DEV", HubProperties(name = " "))).isEqualTo("SHOP_DEV – MCP Hub")
    }

    @Test
    fun `the menu says what each profile takes before it is selected`() {
        val page = Pages(HubProperties(environments = environments, profiles = profiles)).status.statusAsPage()

        assertThat(page).contains("""Profile: <span class="choice">All</span>""")
        assertThat(choicesIn(page)).containsExactly(
            listOf("", "All", "every environment", "4"),
            listOf("development", "development", "tagged dev or test", "2"),
            listOf("production", "production", "tagged prod", "2"),
        )
    }

    @Test
    fun `a selected profile is named in the menu and leaves the others in their place with the reasons`() {
        val pages = Pages(HubProperties(environments = environments, profiles = profiles))
        pages.status.switchOff("SHOP_TEST")

        assertThat(pages.status.selectProfile("development").headers.location).hasPath("/status")
        val page = pages.status.statusAsPage()

        assertThat(page).contains("""Profile: <span class="choice">development</span>""")
        assertThat(page).contains("4 environments, 3 disabled")
        assertThat(rowsIn(page).map { it.name to it.reason }).containsExactly(
            "SHOP_DEV" to null,
            "SHOP_TEST" to "switched off",
            "SHOP_PROD" to "not in profile development",
            "ARCHIVE" to "disabled in the configuration",
        )
        assertThat(rowsIn(page).map { it.switchPath }).describedAs("a switch only where it changes something")
            .containsExactly("/status/switch-off/SHOP_DEV", "/status/switch-on/SHOP_TEST", null, null)

        pages.status.selectProfile("")
        assertThat(pages.status.statusAsPage()).contains("""Profile: <span class="choice">All</span>""")
    }

    @Test
    fun `a kind with every environment off keeps its section without a colour`() {
        val pages = Pages(HubProperties(environments = mapOf("SHOP" to environment())))

        pages.status.switchOff("SHOP")

        assertThat(pages.status.statusAsPage()).contains("1 environment, 1 disabled").doesNotContain("All up", """<span class="badge""")
    }

    @Test
    fun `an environment that is not available is neither in the report nor in the colour of the window`() {
        val pages = Pages(HubProperties(environments = environments), failing = setOf("SHOP_PROD"))
        pages.probe.probeAll()
        assertThat(pages.status.statusAsPage()).contains(favicon(ConnectionState.DOWN))

        pages.status.switchOff("SHOP_PROD")

        assertThat(pages.status.statusAsJson().map { it.name }).containsExactly("SHOP_DEV", "SHOP_TEST")
        assertThat(pages.status.statusAsPage()).contains(favicon(ConnectionState.UP))
        assertThat(pages.log.logPage()).describedAs("its earlier lines can still be picked").contains("""value="SHOP_PROD"""")
    }

    @Test
    fun `tags show beside the name, are found by the filter and reach the clients`() {
        val pages = Pages(HubProperties(environments = mapOf("SHOP" to environment("prod", """a<b">"""))))

        assertThat(pages.status.statusAsPage())
            .contains("""<span class="pill tag">prod</span> <span class="pill tag">a&lt;b&quot;&gt;</span>""")
            .contains("""data-search="shop shop environment prod a&lt;b&quot;&gt;"""")
        assertThat(pages.status.statusAsJson().single().tags).containsExactly("prod", """a<b">""")
    }

    @Test
    fun `a profile with markup in its name is escaped and can be selected`() {
        val name = """dev <"&">"""
        val pages = Pages(HubProperties(environments = environments, profiles = mapOf(name to listOf("dev"))))

        pages.status.selectProfile(name)

        assertThat(pages.status.statusAsPage()).contains("""Profile: <span class="choice">dev &lt;&quot;&amp;&quot;&gt;</span>""").doesNotContain("""dev <"""")
        assertThat(pages.status.statusAsJson().map { it.name }).containsExactly("SHOP_DEV")
    }

    @Test
    fun `a choice that will not outlive a restart is said on the page only once something is chosen`() {
        val pages = Pages(HubProperties(environments = environments))
        assertThat(pages.status.statusAsPage()).doesNotContain("until the hub restarts")

        pages.status.switchOff("SHOP_DEV")

        assertThat(pages.status.statusAsPage()).contains("until the hub restarts")
    }

    private fun rowsIn(page: String): List<Row> =
        Regex("""<tr class="environment( unavailable)?".*?</tr>""", RegexOption.DOT_MATCHES_ALL).findAll(page).map { match ->
            val html = match.value
            Row(
                name = html.substringAfter("data-name=\"").substringBefore('"'),
                reason = if (match.groupValues[1].isEmpty()) null else html.substringAfter("""<td class="state">""").substringBefore("</td>"),
                switchPath = Regex("""action="(/status/switch-[^"]*)"""").find(html)?.groupValues?.get(1),
            )
        }.toList()

    /** [reason] is null for an environment clients can use, [switchPath] for one without a switch. */
    private data class Row(val name: String, val reason: String?, val switchPath: String?)

    private fun choicesIn(page: String): List<List<String>> =
        Regex("""name="profile" value="([^"]*)".*?class="name">(.*?)<.*?class="takes">(.*?)<.*?class="count">(.*?)<""")
            .findAll(page.substringAfter("""<details id="profile"""").substringBefore("</details>"))
            .map { it.groupValues.drop(1) }.toList()

    private fun environment(vararg tags: String) = EnvironmentProperties(
        description = "Shop environment",
        type = EnvironmentType.GRAFANA,
        url = "https://shop.example.internal",
        tags = listOf(*tags),
    )

    private class Pages(hubProperties: HubProperties, failing: Set<String> = emptySet()) {
        private val registry = object : TargetRegistry {
            private val targets = hubProperties.enabledEnvironments.map { (name, properties) -> StubTarget(name, properties, name in failing) }
            override fun targets(): Collection<ProbeTarget> = targets
        }
        private val clock = MutableClock()
        private val accounts = EntraAccountRegistry(hubProperties, { FakeEntraTokenClient(clock) }, clock)
        private val availability = EnvironmentAvailability(hubProperties)
        val probe = ConnectionProbe(listOf(registry), hubProperties, availability)
        private val reporter =
            EnvironmentStatusReporter(listOf(registry), probe, accounts, PgpassExport(hubProperties, accounts), hubProperties, availability)
        private val releaseCheck = ReleaseCheck(currentVersion = "1.0.0", builtAt = null, enabled = false)
        val status = StatusController(reporter, probe, releaseCheck, hubProperties, availability, StandardEnvironment())
        val log = LogController(reporter, probe, RecentLog(hubProperties.log), hubProperties)
    }

    private class StubTarget(override val name: String, properties: EnvironmentProperties, private val fails: Boolean) : ProbeTarget {
        override val description = properties.description
        override val type = properties.type
        override val readOnly = true
        override val tags = properties.tags
        override fun checkReachable(): String? = if (fails) error("Connection refused") else null
    }
}
