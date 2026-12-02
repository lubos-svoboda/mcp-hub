package cz.lubos.mcphub.status

import cz.lubos.mcphub.entra.EntraAccountState
import cz.lubos.mcphub.target.ConnectionProbe
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

@RestController
class StatusController(
    private val environmentStatusReporter: EnvironmentStatusReporter,
    private val connectionProbe: ConnectionProbe,
    private val releaseCheck: ReleaseCheck,
) {

    /** Nothing else is served from the root, so opening the host lands on the status page. */
    @GetMapping("/")
    fun root(): ResponseEntity<Void> =
        ResponseEntity.status(HttpStatus.FOUND).location(URI.create("/status")).build()

    @PostMapping("/status/check")
    fun checkNow(): ResponseEntity<Void> {
        connectionProbe.probeAllInBackground()
        return ResponseEntity.status(HttpStatus.SEE_OTHER).location(URI.create("/status")).build()
    }

    @PostMapping("/status/check/{environmentName}")
    fun checkOne(@PathVariable environmentName: String): ResponseEntity<Void> {
        connectionProbe.probeInBackground(environmentName)
        return ResponseEntity.status(HttpStatus.SEE_OTHER).location(URI.create("/status")).build()
    }

    @ExceptionHandler(IllegalArgumentException::class)
    fun refused(refusal: IllegalArgumentException): ResponseEntity<String> =
        ResponseEntity.badRequest().contentType(MediaType.TEXT_PLAIN).body(refusal.message)

    @GetMapping("/status.json", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun statusAsJson(): List<EnvironmentView> = environmentStatusReporter.report()

    /** A page to glance at, refreshing itself so it can be left open on a second screen. */
    @GetMapping("/status", produces = [MediaType.TEXT_HTML_VALUE])
    fun statusAsPage(): String {
        val environments = environmentStatusReporter.report()
        val rows = environments.joinToString("\n") { view ->
            """
            <tr class="${view.state.name.lowercase()}">
              <td><a class="environment" href="/status/environment/${URLEncoder.encode(view.name, StandardCharsets.UTF_8)}" title="Tools of this environment">${escape(view.name)}</a><div class="note">${escape(view.description)}</div></td>
              <td>${view.type}</td>
              <td class="state">${view.state}<form method="post" action="/status/check/${URLEncoder.encode(view.name, StandardCharsets.UTF_8)}">${if (view.credentialRefusal == null) """<button type="submit" class="small" title="Check this environment now">Check</button>""" else """<button type="submit" class="small" title="Sign in once with the configured credentials">Try once</button>"""}</form></td>
              <td>${time(view.since)}</td>
              <td>${if (view.readOnly) "read-only" else "<strong>writable</strong>"}${view.entra?.let { "<div class=\"note\">Entra ${escape(it.account)}</div>" } ?: ""}</td>
              <td>${view.pool?.let { "${it.active} active / ${it.idle} idle / ${it.total} total" } ?: "—"}</td>
              <td class="note">${escape(view.lastError ?: "")}${view.note?.let { """<div class="note warning">${escape(it)}</div>""" } ?: ""}</td>
            </tr>
            """.trimIndent()
        }

        val entraAccounts = environmentStatusReporter.entraAccounts()
        val entraRows = entraAccounts.joinToString("\n") { account ->
            val path = URLEncoder.encode(account.account, StandardCharsets.UTF_8)
            val action = if (account.state == EntraAccountState.SIGNED_IN) {
                """<form method="post" action="/entra/sign-out/$path"><button type="submit">Sign out</button></form>"""
            } else {
                """<a class="button" href="/entra/sign-in/$path">Sign in</a>"""
            }
            """
            <tr class="${account.state.name.lowercase()}">
              <td>${escape(account.account)}</td>
              <td class="state">${account.state}</td>
              <td>${escape(account.user ?: "—")}</td>
              <td>${time(account.signedInSince)}</td>
              <td>${time(account.accessTokenValidUntil)}</td>
              <td>${time(account.lastRefresh)}</td>
              <td class="note">${escape(account.lastError ?: "")}</td>
              <td>${passwordFile(account.passwordFile)}</td>
              <td>$action</td>
            </tr>
            """.trimIndent()
        }
        val entraSection = if (entraAccounts.isEmpty()) {
            ""
        } else {
            """
            <h2>Entra accounts</h2>
            <table>
              <tr><th>Account</th><th>State</th><th>User</th><th>Signed in since</th><th>Token valid until</th><th>Last refresh</th><th>Last error</th><th>Password file</th><th></th></tr>
              $entraRows
            </table>
            """.trimIndent()
        }

        // An account waiting for its sign-in keeps its environments down, so it leads the page.
        val banners = entraAccounts.filter { it.state != EntraAccountState.SIGNED_IN }.joinToString("\n") { account ->
            val waiting = environments.count { it.entra?.account == account.account }
            val what = if (account.state == EntraAccountState.SIGN_IN_REQUIRED) "must sign in again" else "is not signed in"
            val path = URLEncoder.encode(account.account, StandardCharsets.UTF_8)
            """
            <div class="banner">Entra account <strong>${escape(account.account)}</strong> $what, so $waiting
              environment${if (waiting == 1) "" else "s"} cannot connect.
              <a class="button" href="/entra/sign-in/$path">Sign in</a></div>
            """.trimIndent()
        }

        // Nothing retries these on its own, so they stay in view until someone acts.
        val refusalBanners = environments.filter { it.credentialRefusal != null }.joinToString("\n") { view ->
            val refusal = requireNotNull(view.credentialRefusal)
            val path = URLEncoder.encode(view.name, StandardCharsets.UTF_8)
            """
            <div class="banner refused"><div>Environment <strong>${escape(view.name)}</strong> refused its credentials
              ${time(refusal.refusedAt)}, so the hub stopped signing in to keep the account from being locked.
              Correct them and restart the hub, or try once.<div class="note">${escape(refusal.reason)}</div></div>
              <form method="post" action="/status/check/$path"><button type="submit">Try once</button></form></div>
            """.trimIndent()
        }

        // A release is built from its tag, so its build time is when it was released; a local build only says when it was built.
        val version = releaseCheck.currentVersion?.let { currentVersion ->
            val built = releaseCheck.builtAt?.let { builtAt ->
                val what = if (ReleaseCheck.RELEASE_VERSION.matches(currentVersion)) "released" else "built"
                """ · $what <time class="exact" datetime="$builtAt">$builtAt</time>"""
            } ?: ""
            """<span class="version"><a href="${escape(releaseCheck.currentVersionUrl)}">v${escape(currentVersion)}</a>$built</span>"""
        } ?: """<span class="version"><a href="${ReleaseCheck.REPOSITORY_URL}">GitHub</a></span>"""
        val newerReleaseBanner = releaseCheck.newerRelease()?.let { release ->
            val published = release.publishedAt?.let { " published ${time(it.toString())}" } ?: ""
            """
            <div class="banner">MCP Hub <strong>${escape(release.version)}</strong> is available$published;
              this is ${escape(releaseCheck.currentVersion ?: "")}.
              <a class="button" href="${escape(release.url)}">Release notes</a></div>
            """.trimIndent()
        } ?: ""

        // While a round runs the page reloads quickly, so the outcome shows as soon as it is known.
        val probing = connectionProbe.isProbing
        val reloadSeconds = if (probing) 2 else 10
        val probeState = if (probing) {
            """<span class="spinner" aria-hidden="true"></span>Checking environments…"""
        } else {
            """<span class="countdown" style="animation-duration: ${reloadSeconds}s" title="The page reloads every $reloadSeconds s"></span>""" +
                "Checked ${time(connectionProbe.lastRoundFinishedAt()?.toString())}"
        }

        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta http-equiv="refresh" content="$reloadSeconds">
              <title>MCP Hub status</title>
              <style>$STATUS_PAGE_STYLE</style>
            </head>
            <body>
              <header>
                <h1>MCP Hub</h1>
                <span class="probe">$probeState</span>
                <form method="post" action="/status/check"><button type="submit">Check now</button></form>
                $version
              </header>
              $refusalBanners
              $banners
              $newerReleaseBanner
              $entraSection
              ${if (entraAccounts.isEmpty()) "" else "<h2>Environments</h2>"}
              <table>
                <tr><th>Environment</th><th>Type</th><th>State</th><th>Since</th><th>Access</th><th>Pool</th><th>Last error</th></tr>
                $rows
              </table>
              <script>$RELATIVE_TIME_SCRIPT</script>
            </body>
            </html>
        """.trimIndent()
    }

    /** Where the account writes its token for other clients, when it was last written and why it could not be. */
    private fun passwordFile(file: PasswordFileView?): String {
        if (file == null) {
            return "—"
        }
        val written = file.lastWritten?.let { "written ${time(it)}" } ?: "not written yet"
        val error = file.lastError?.let { """<div class="note error">${escape(it)}</div>""" } ?: ""
        return """${escape(file.path)}<div class="note">$written</div>$error"""
    }
}
