package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.AuthenticationMethod
import cz.lubos.mcphub.config.EntraAccountProperties
import cz.lubos.mcphub.config.EnvironmentDefaults
import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.config.PoolDefaults
import cz.lubos.mcphub.database.CredentialRefusal
import cz.lubos.mcphub.database.EnvironmentRegistry
import cz.lubos.mcphub.entra.EntraAccountRegistry
import cz.lubos.mcphub.entra.EntraAccountState
import cz.lubos.mcphub.entra.EntraSignInRequiredException
import cz.lubos.mcphub.entra.PgpassExport
import cz.lubos.mcphub.support.FakeEntraTokenClient
import cz.lubos.mcphub.support.FakeEntraTokenClient.Companion.TENANT_ID
import cz.lubos.mcphub.support.FakeEntraTokenClient.Companion.USER
import cz.lubos.mcphub.support.MutableClock
import cz.lubos.mcphub.target.ConnectionProbe
import cz.lubos.mcphub.target.EnvironmentAvailability
import cz.lubos.mcphub.target.ProbeTarget
import cz.lubos.mcphub.target.TargetRegistry
import cz.lubos.mcphub.support.awaitIdle
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.core.env.StandardEnvironment
import org.springframework.mock.env.MockEnvironment
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class StatusControllerTest {

    private val clock = MutableClock()
    private val tokenClient = FakeEntraTokenClient(clock).apply { nextAccessToken = ACCESS_TOKEN }
    private val hubProperties = HubProperties(
        defaults = EnvironmentDefaults(pool = PoolDefaults(minimumIdle = 0)),
        environments = mapOf(
            "AZURE_EXAMPLE_DB" to EnvironmentProperties(
                description = "Example database on Azure",
                type = EnvironmentType.POSTGRESQL,
                url = "jdbc:postgresql://127.0.0.1:1/example",
                username = "app_readers",
                authentication = AuthenticationMethod.ENTRA,
                entraAccount = "WORK",
            ),
        ),
        entraAccounts = mapOf("WORK" to EntraAccountProperties(tenantId = TENANT_ID)),
    )
    private val accounts = EntraAccountRegistry(hubProperties, { tokenClient }, clock)
    private val environmentRegistry = EnvironmentRegistry(hubProperties, accounts)
    private val connectionProbe = ConnectionProbe(listOf(environmentRegistry), hubProperties, EnvironmentAvailability(hubProperties))
    private val releaseCheck = ReleaseCheck(currentVersion = "0.5.0", builtAt = Instant.parse("2026-10-21T08:00:00Z"), enabled = false)
    private val reporter = EnvironmentStatusReporter(listOf(environmentRegistry), connectionProbe, accounts, PgpassExport(hubProperties, accounts), hubProperties, EnvironmentAvailability(hubProperties))
    private val controller = StatusController(reporter, connectionProbe, releaseCheck, hubProperties, EnvironmentAvailability(hubProperties), StandardEnvironment())

    @AfterEach
    fun close() = environmentRegistry.close()

    @Test
    fun `an account nobody signed in to offers the sign-in`() {
        val page = controller.statusAsPage()

        assertThat(page).contains("<h2>Entra accounts</h2>")
            .contains("""<div class="account signed_out">""")
            .contains("""<span class="waiting">1 environment cannot connect until you sign in.</span>""")
            .contains("Entra WORK")
        assertThat(page.split("""href="/entra/sign-in/WORK"""")).describedAs("one sign-in link").hasSize(2)
        assertThat(page).contains("""<a class="button primary action" href="/entra/sign-in/WORK">Sign in</a>""")
            .doesNotContain("""<div class="banner">""")
    }

    @Test
    fun `an account whose sign-in expired asks to sign in again and keeps Entra's reason`() {
        val account = accounts.requireAccount("WORK")
        account.completeSignIn("code", "http://localhost:8282/", "verifier")
        tokenClient.refreshFailure = EntraSignInRequiredException("Entra asks for a new sign-in (invalid_grant): expired")
        clock.advance(Duration.ofMinutes(58))
        assertThrows<EntraSignInRequiredException> { account.accessToken() }

        assertThat(controller.statusAsPage())
            .contains("""<div class="account sign_in_required">""")
            .contains("""<span class="waiting">1 environment cannot connect until you sign in again.</span>""")
            .contains("invalid_grant")
    }

    @Test
    fun `a signed-in account says nothing about waiting environments`() {
        accounts.requireAccount("WORK").completeSignIn("code", "http://localhost:8282/", "verifier")

        assertThat(controller.statusAsPage()).contains("""<div class="account signed_in">""").doesNotContain("cannot connect")
    }

    @Test
    fun `a signed-in account shows who signed in and offers the sign-out, never the token`() {
        accounts.requireAccount("WORK").completeSignIn("code", "http://localhost:8282/", "verifier")

        val page = controller.statusAsPage()
        val environment = controller.statusAsJson().single()

        assertThat(page).contains(USER).contains("""action="/entra/sign-out/WORK"""")
        assertThat(environment.entra?.state).isEqualTo(EntraAccountState.SIGNED_IN)
        assertThat(environment.entra?.user).isEqualTo(USER)
        assertThat(page).doesNotContain(ACCESS_TOKEN)
        assertThat(environment.toString()).doesNotContain(ACCESS_TOKEN)
    }

    @Test
    fun `a page without Entra accounts has no Entra section`() {
        val plainProbe = ConnectionProbe(emptyList(), HubProperties(), EnvironmentAvailability(HubProperties()))
        val plainAccounts = EntraAccountRegistry(HubProperties(), { tokenClient }, clock)
        val plainReporter = EnvironmentStatusReporter(
            emptyList(),
            plainProbe,
            plainAccounts,
            PgpassExport(HubProperties(), plainAccounts),
            HubProperties(),
            EnvironmentAvailability(HubProperties()),
        )

        assertThat(StatusController(plainReporter, plainProbe, releaseCheck, HubProperties(), EnvironmentAvailability(HubProperties()), StandardEnvironment()).statusAsPage()).doesNotContain("Entra accounts")
    }

    /** A missing sign-in keeps databases down, so the accounts come before the environments they serve. */
    @Test
    fun `the Entra accounts come before the environments`() {
        val page = controller.statusAsPage()

        assertThat(page.indexOf("<h2>Entra accounts</h2>")).isGreaterThan(0).isLessThan(page.indexOf("<h2>Environments</h2>"))
        assertThat(page.indexOf("<h2>Environments</h2>")).isLessThan(page.indexOf("""<th data-sort="name">"""))
    }

    /** The whole row opens the detail; its data attributes let the page sort and filter without the server. */
    @Test
    fun `each environment links to its detail and carries what the page sorts and filters by`() {
        val page = controller.statusAsPage()

        assertThat(page)
            .contains("""<a class="environment" href="/status/environment/AZURE_EXAMPLE_DB">AZURE_EXAMPLE_DB</a>""")
            .contains(
                """<tr class="environment" data-href="/status/environment/AZURE_EXAMPLE_DB" data-order="0" """ +
                    """data-name="AZURE_EXAMPLE_DB" data-state="CONNECTING" """,
            )
            .contains("""data-search="azure_example_db example database on azure">""")
    }

    /** The databases come first whatever order the configuration lists them in, and each section sums up its state. */
    @Test
    fun `environments are grouped by kind in a fixed order, each section saying how many are down`() {
        val registry = object : TargetRegistry {
            override fun targets(): Collection<ProbeTarget> = listOf(
                fakeTarget("LOGS", EnvironmentType.GRAFANA),
                fakeTarget("SHOP_DB", EnvironmentType.POSTGRESQL),
                fakeTarget("LEGACY_DB", EnvironmentType.ORACLE, failure = "ORA-12541: no listener"),
                fakeTarget("ARCHIVE_DB", EnvironmentType.ORACLE),
            )
        }
        val probe = ConnectionProbe(listOf(registry), HubProperties(), EnvironmentAvailability(HubProperties()))
        probe.probeAllInBackground()
        probe.awaitIdle()

        val page = StatusController(
            EnvironmentStatusReporter(listOf(registry), probe, accounts, PgpassExport(hubProperties, accounts), hubProperties, EnvironmentAvailability(hubProperties)),
            probe,
            releaseCheck,
            HubProperties(),
            EnvironmentAvailability(HubProperties()),
            StandardEnvironment(),
        ).statusAsPage()

        val oracle = page.indexOf("""<details class="kind" data-kind="ORACLE" data-order="0" open>""")
        val postgresql = page.indexOf("""<details class="kind" data-kind="POSTGRESQL" data-order="1" open>""")
        val grafana = page.indexOf("""<details class="kind" data-kind="GRAFANA" data-order="3" open>""")
        assertThat(oracle).isGreaterThan(0).isLessThan(postgresql)
        assertThat(postgresql).isLessThan(grafana)
        assertThat(page.substring(oracle, postgresql))
            .contains("""<span class="kind-name">Oracle</span><span class="muted">2 environments</span><span class="badge down">1 down</span>""")
            .contains("""data-name="LEGACY_DB" data-state="DOWN"""")
            .contains("""data-move="up" title="Move up" aria-label="Move Oracle up"""")
            .contains("""data-move="down" title="Move down" aria-label="Move Oracle down"""")
        assertThat(page.substring(postgresql, grafana)).contains("""<span class="muted">1 environment</span><span class="badge up">All up</span>""")
        assertThat(page).doesNotContain("data-kind=\"HARBOR\"").contains("%23d93a30")
        assertThat(page.indexOf("<h2>Environments</h2>"))
            .isLessThan(page.indexOf("""<button type="button" id="collapse-all" class="icon" title="Collapse all""""))
            .isLessThan(page.indexOf("""<button type="button" id="expand-all" class="icon" title="Expand all""""))
            .isGreaterThan(0)
    }

    @Test
    fun `a check started on the detail page returns to it, any other to the overview`() {
        assertThat(controller.checkOne("AZURE_EXAMPLE_DB", StatusController.RETURN_TO_DETAIL).headers.location)
            .isEqualTo(URI.create("/status/environment/AZURE_EXAMPLE_DB"))
        assertThat(controller.checkOne("AZURE_EXAMPLE_DB", null).headers.location).isEqualTo(URI.create("/status"))
        connectionProbe.awaitIdle()
    }

    /** Right after a sign-in or a click on Check now the outcome is seconds away, not a whole reload. */
    @Test
    fun `a running check shows a spinner and reloads the page quickly until it is done`() {
        val release = CountDownLatch(1)
        val slowTarget = object : ProbeTarget {
            override val name = "SLOW_DB"
            override val description = "Answers when released"
            override val type = EnvironmentType.POSTGRESQL
            override val readOnly = true
            override val tags = emptyList<String>()
            override fun checkReachable(): String? {
                release.await(10, TimeUnit.SECONDS)
                return null
            }
        }
        val registry = object : TargetRegistry {
            override fun targets(): Collection<ProbeTarget> = listOf(slowTarget)
        }
        val probe = ConnectionProbe(listOf(registry), HubProperties(), EnvironmentAvailability(HubProperties()))
        val page = StatusController(EnvironmentStatusReporter(listOf(registry), probe, accounts, PgpassExport(hubProperties, accounts), hubProperties, EnvironmentAvailability(hubProperties)), probe, releaseCheck, HubProperties(), EnvironmentAvailability(HubProperties()), StandardEnvironment())

        probe.probeAllInBackground()
        val whileChecking = page.statusAsPage()
        release.countDown()
        probe.awaitIdle()
        val afterwards = page.statusAsPage()

        assertThat(whileChecking).contains("Checking environments").contains("""content="2"""")
        assertThat(afterwards).contains("""Checked <time class="short" datetime="20""").contains("countdown").contains("""content="10"""").doesNotContain("spinner\"")
    }

    @Test
    fun `an environment that refused its credentials leads the page and offers a single attempt`() {
        val refusedTarget = object : ProbeTarget {
            override val name = "ORACLE_SHARED_DB"
            override val description = "Signs in with a shared account"
            override val type = EnvironmentType.ORACLE
            override val readOnly = true
            override val tags = emptyList<String>()
            override fun checkReachable(): String? = throw java.sql.SQLException("ORA-01017: invalid username/password")
            override fun credentialRefusal() =
                CredentialRefusal(Instant.parse("2026-09-29T08:00:00Z"), "ORA-01017: invalid username/password")
        }
        val registry = object : TargetRegistry {
            override fun targets(): Collection<ProbeTarget> = listOf(refusedTarget)
        }
        val probe = ConnectionProbe(listOf(registry), HubProperties(), EnvironmentAvailability(HubProperties()))
        val reporter = EnvironmentStatusReporter(listOf(registry), probe, accounts, PgpassExport(hubProperties, accounts), hubProperties, EnvironmentAvailability(hubProperties))

        val page = StatusController(reporter, probe, releaseCheck, HubProperties(), EnvironmentAvailability(HubProperties()), StandardEnvironment()).statusAsPage()
        val environment = StatusController(reporter, probe, releaseCheck, HubProperties(), EnvironmentAvailability(HubProperties()), StandardEnvironment()).statusAsJson().single()

        assertThat(page).contains("""<div class="banner refused">""")
            .contains("<strong>ORACLE_SHARED_DB</strong> refused its credentials")
            .contains("""<form method="post" action="/status/check/ORACLE_SHARED_DB"><button type="submit">Try once</button>""")
            .contains("ORA-01017: invalid username/password")
        assertThat(environment.credentialRefusal?.refusedAt).isEqualTo("2026-09-29T08:00:00Z")
    }

    @Test
    fun `a page without refused credentials has no refusal banner`() {
        assertThat(controller.statusAsPage()).doesNotContain("banner refused")
    }

    @Test
    fun `the header shows the running version, which opens when it was released and how the hub runs`() {
        val page = controller.statusAsPage()

        assertThat(page)
            .contains("""<summary class="chip">v0.5.0 """)
            .contains("""<dt>Version</dt><dd><a class="external" href="https://github.com/lubos-svoboda/mcp-hub/releases/tag/v0.5.0" target="_blank" rel="noopener noreferrer" title="Opens in a new tab">v0.5.0$EXTERNAL_LINK_ICON</a></dd>""")
            .contains("""<dt>Released</dt><dd><time class="exact" datetime="2026-10-21T08:00:00Z">""")
            .contains("<dt>Running since</dt><dd><time datetime=")
            .contains("<dt>Update check</dt><dd>off</dd>")
            .doesNotContain("chip new", "<dt>Newer release</dt>", "<dt>Configuration</dt>")
    }

    @Test
    fun `the header leads to the log`() {
        assertThat(controller.statusAsPage()).containsPattern("""<a class="button" href="/status/log"><svg[^>]*>.*</svg> Log</a>""")
    }

    @Test
    fun `a release check GitHub did not answer says why`() {
        val unanswered = ReleaseCheck("0.5.0", null, enabled = true, latestReleaseUri = URI.create("http://127.0.0.1:1/"))
            .also(ReleaseCheck::refresh)

        assertThat(StatusController(reporter, connectionProbe, unanswered, HubProperties(), EnvironmentAvailability(HubProperties()), StandardEnvironment()).statusAsPage())
            .contains("""<dt>Update check</dt><dd>failed: <span class="note error">""")
    }

    /** The image and a run from a checkout name the configuration file with Spring's own property. */
    @Test
    fun `the configuration file the hub was started with is named without its prefixes`() {
        val environment = MockEnvironment().withProperty("spring.config.additional-location", "optional:file:/config/application.yaml")

        assertThat(StatusController(reporter, connectionProbe, releaseCheck, HubProperties(), EnvironmentAvailability(HubProperties()), environment).statusAsPage())
            .contains("<dt>Configuration</dt><dd>/config/application.yaml</dd>")
    }

    @Test
    fun `a newer release on GitHub is announced with a link to its notes`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val bytes = """{"tag_name":"v0.5.1","html_url":"https://github.com/lubos-svoboda/mcp-hub/releases/tag/v0.5.1"}"""
                .toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val outdated = try {
            ReleaseCheck("0.5.0", null, enabled = true, latestReleaseUri = URI.create("http://127.0.0.1:${server.address.port}/"))
                .also(ReleaseCheck::refresh)
        } finally {
            server.stop(0)
        }

        val page = StatusController(reporter, connectionProbe, outdated, HubProperties(), EnvironmentAvailability(HubProperties()), StandardEnvironment()).statusAsPage()

        assertThat(page)
            .contains("""<summary class="chip new">""")
            .contains(" v0.5.1 available ")
            .contains("""<dt>Newer release</dt><dd><a class="external" href="https://github.com/lubos-svoboda/mcp-hub/releases/tag/v0.5.1" target="_blank" rel="noopener noreferrer" title="Opens in a new tab">v0.5.1$EXTERNAL_LINK_ICON</a></dd>""")
            .contains("""<a class="external" href="https://github.com/lubos-svoboda/mcp-hub/releases/tag/v0.5.1" target="_blank" rel="noopener noreferrer" title="Opens in a new tab">Release notes$EXTERNAL_LINK_ICON</a>""")
            .contains("<dt>Update check</dt><dd>on, checked <time datetime=")
            .doesNotContain("""<div class="banner">""")
    }

    private fun fakeTarget(name: String, type: EnvironmentType, failure: String? = null) = object : ProbeTarget {
        override val name = name
        override val description = "Fake $name"
        override val type = type
        override val readOnly = true
        override val tags = emptyList<String>()
        override fun checkReachable(): String? = failure?.let { throw java.sql.SQLException(it) }
    }

    private companion object {
        const val ACCESS_TOKEN = "eyJ-secret-access-token"
    }
}
