package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.entra.EntraAccountState
import cz.lubos.mcphub.target.ConnectionProbe
import cz.lubos.mcphub.target.ConnectionState
import cz.lubos.mcphub.target.EnvironmentAvailability
import org.springframework.core.env.Environment
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.lang.management.ManagementFactory
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant

@RestController
class StatusController(
    private val environmentStatusReporter: EnvironmentStatusReporter,
    private val connectionProbe: ConnectionProbe,
    private val releaseCheck: ReleaseCheck,
    private val hubProperties: HubProperties,
    private val environmentAvailability: EnvironmentAvailability,
    environment: Environment,
) {

    /** Where the configuration was read from, as the image or the command line named it; null when not named. */
    private val configurationLocation = CONFIGURATION_LOCATION_PROPERTIES.firstNotNullOfOrNull(environment::getProperty)
        ?.split(',')?.joinToString { it.trim().removePrefix("optional:").removePrefix("file:") }

    private val startedAt = Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().startTime)

    /** Nothing else is served from the root, so opening the host lands on the status page. */
    @GetMapping("/")
    fun root(): ResponseEntity<Void> =
        ResponseEntity.status(HttpStatus.FOUND).location(URI.create("/status")).build()

    @PostMapping("/status/check")
    fun checkNow(): ResponseEntity<Void> {
        connectionProbe.probeAllInBackground()
        return seeOther("/status")
    }

    /** The detail page of an environment asks to come back to itself rather than to the overview. */
    @PostMapping("/status/check/{environmentName}")
    fun checkOne(
        @PathVariable environmentName: String,
        @RequestParam(name = "return", required = false) returnTo: String?,
    ): ResponseEntity<Void> {
        connectionProbe.probeInBackground(environmentName)
        return seeOther(if (returnTo == RETURN_TO_DETAIL) environmentPath(environmentName) else "/status")
    }

    /** An empty [profile] stands for every environment, so a profile may have any name. */
    @PostMapping(PROFILE_PATH)
    fun selectProfile(@RequestParam profile: String): ResponseEntity<Void> {
        if (profile.isEmpty()) environmentAvailability.selectEveryEnvironment() else environmentAvailability.selectProfile(profile)
        return seeOther("/status")
    }

    @PostMapping("/status/switch-on/{environmentName}")
    fun switchOn(@PathVariable environmentName: String): ResponseEntity<Void> {
        environmentAvailability.switchOn(environmentName)
        return seeOther("/status")
    }

    @PostMapping("/status/switch-off/{environmentName}")
    fun switchOff(@PathVariable environmentName: String): ResponseEntity<Void> {
        environmentAvailability.switchOff(environmentName)
        return seeOther("/status")
    }

    @ExceptionHandler(IllegalArgumentException::class)
    fun refused(refusal: IllegalArgumentException): ResponseEntity<String> =
        ResponseEntity.badRequest().contentType(MediaType.TEXT_PLAIN).body(refusal.message)

    @GetMapping("/status.json", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun statusAsJson(): List<EnvironmentView> = environmentStatusReporter.report()

    /** A page to glance at, keeping itself current so it can be left open on a second screen. */
    @GetMapping("/status", produces = [MediaType.TEXT_HTML_VALUE])
    fun statusAsPage(): String {
        val environments = environmentStatusReporter.report()
        val entraAccounts = environmentStatusReporter.entraAccounts()
        val reloadSeconds = reloadSeconds(connectionProbe)
        return """
            <!doctype html>
            <html lang="en">
            <head>
              ${pageHead(statusPageTitle(hubProperties), overallState(environments.map(EnvironmentView::state)), reloadSeconds)}
            </head>
            <body>
              <header>
                $HUB_LOGO
                <h1>${escape(statusHeading(hubProperties))}</h1>
                <div class="header-actions">
                  ${probeState(reloadSeconds)}
                  $OFFLINE_NOTICE
                  <a class="button" href="$LOG_PATH">$LOG_ICON Log</a>
                  <form method="post" action="/status/check"><button type="submit">$REFRESH_ICON Check now</button></form>
                  ${about()}
                </div>
              </header>
              <div id="notices" data-live>
                ${availabilityNotice(environmentAvailability.notice)}
                ${refusalBanners(environments)}
                ${entraSection(entraAccounts, environments)}
              </div>
              <div class="toolbar">
                <h2>Environments</h2>
                <button type="button" id="collapse-all" class="icon" title="Collapse all" aria-label="Collapse all sections">$COLLAPSE_ALL_ICON</button>
                <button type="button" id="expand-all" class="icon" title="Expand all" aria-label="Expand all sections">$EXPAND_ALL_ICON</button>
                <button type="button" id="default-order" class="icon" title="Default order" aria-label="Put the sections back in the default order" hidden>$RESTORE_ICON</button>
                ${profileMenu(environmentAvailability, hubProperties.environments.size)}
                $ENVIRONMENT_STATE_SWITCH
                <input type="search" id="filter" placeholder="Filter by name, description or tag" aria-label="Filter environments">
              </div>
              <div id="environments" data-live>
                ${environmentSections(environments, environmentStatusReporter.unavailableEnvironments())}
              </div>
              <script>$RELATIVE_TIME_SCRIPT $LIVE_UPDATE_SCRIPT $STATUS_PAGE_SCRIPT</script>
            </body>
            </html>
        """.trimIndent()
    }

    private fun probeState(reloadSeconds: Int): String {
        val state = if (connectionProbe.isProbing) {
            """<span class="spinner" aria-hidden="true"></span>Checking environments…"""
        } else {
            """<span class="countdown" style="animation-duration: ${reloadSeconds}s" title="The page updates every $reloadSeconds s"></span>""" +
                "Checked ${connectionProbe.lastRoundFinishedAt()?.let { """<time class="short" datetime="$it">$it</time>""" } ?: "—"}"
        }
        return """<span id="probe" class="probe" data-live data-reload-seconds="$reloadSeconds">$state</span>"""
    }

    /**
     * The running version, which opens what else there is to know about this hub. A newer release turns it into
     * the announcement, so the page needs no banner for it.
     */
    private fun about(): String {
        val currentVersion = releaseCheck.currentVersion
        val newer = releaseCheck.newerRelease()
        val label = when {
            newer != null -> """$ARROW_UP_ICON v${escape(newer.version)} available"""
            currentVersion != null -> "v${escape(currentVersion)}"
            else -> "About"
        }
        val facts = listOfNotNull(
            "Version" to (currentVersion?.let { externalLink(releaseCheck.currentVersionUrl, "v${escape(it)}") } ?: "unknown"),
            releaseCheck.builtAt?.let { builtAt ->
                // A release is built from its tag, so its build time is when it was released.
                val what = if (currentVersion != null && ReleaseCheck.RELEASE_VERSION.matches(currentVersion)) "Released" else "Built"
                what to """<time class="exact" datetime="$builtAt">$builtAt</time>"""
            },
            newer?.let { release ->
                "Newer release" to externalLink(release.url, "v${escape(release.version)}") +
                    (release.publishedAt?.let { " published ${time(it.toString())}" } ?: "")
            },
            "Running since" to time(startedAt.toString()),
            configurationLocation?.let { "Configuration" to escape(it) },
            "Update check" to updateCheck(),
        )
        return """
            <details id="about" class="about" data-live>
              <summary class="chip${if (newer != null) " new" else ""}">$label $CHEVRON_DOWN_ICON</summary>
              <div class="panel">
                <dl>${facts.joinToString("") { (label, value) -> "<dt>$label</dt><dd>$value</dd>" }}</dl>
                <div class="links">${externalLink(newer?.url ?: releaseCheck.currentVersionUrl, "Release notes")}${externalLink(ReleaseCheck.REPOSITORY_URL, "GitHub")}</div>
              </div>
            </details>
        """.trimIndent()
    }

    private fun updateCheck(): String {
        val failure = releaseCheck.lastCheckFailure
        return when {
            !releaseCheck.enabled -> "off"
            failure != null -> """failed: <span class="note error">${escape(failure)}</span>"""
            else -> releaseCheck.lastCheckedAt?.let { "on, checked ${time(it.toString())}" } ?: "on, not checked yet"
        }
    }

    /** Nothing retries these on its own, so they stay in view until someone acts. */
    private fun refusalBanners(environments: List<EnvironmentView>): String =
        environments.filter { it.credentialRefusal != null }.joinToString("\n") { view ->
            val refusal = requireNotNull(view.credentialRefusal)
            """
            <div class="banner refused"><div>Environment <strong>${escape(view.name)}</strong> refused its credentials
              ${time(refusal.refusedAt)}, so the hub stopped signing in to keep the account from being locked.
              Correct them and restart the hub, or try once.<div class="note">${escape(refusal.reason)}</div></div>
              <form method="post" action="${checkPath(view.name)}"><button type="submit">Try once</button></form></div>
            """.trimIndent()
        }

    /** They lead the environments, because an account waiting for its sign-in is why its databases are down. */
    private fun entraSection(entraAccounts: List<EntraAccountView>, environments: List<EnvironmentView>): String {
        if (entraAccounts.isEmpty()) {
            return ""
        }
        return "<h2>Entra accounts</h2>\n" + entraAccounts.joinToString("\n") { account ->
            entraAccount(account, waiting = environments.count { it.entra?.account == account.account })
        }
    }

    /** An account waiting for its sign-in takes the colour of its state and says what it keeps from connecting. */
    private fun entraAccount(account: EntraAccountView, waiting: Int): String {
        val path = URLEncoder.encode(account.account, StandardCharsets.UTF_8)
        val signedIn = account.state == EntraAccountState.SIGNED_IN
        val action = if (signedIn) {
            """<form class="action" method="post" action="/entra/sign-out/$path"><button type="submit">Sign out</button></form>"""
        } else {
            """<a class="button primary action" href="/entra/sign-in/$path">Sign in</a>"""
        }
        val again = if (account.state == EntraAccountState.SIGN_IN_REQUIRED) " again" else ""
        val consequence = if (signedIn || waiting == 0) {
            ""
        } else {
            """<span class="waiting">$waiting environment${if (waiting == 1) "" else "s"} cannot connect until you sign in$again.</span>"""
        }
        val facts = listOfNotNull(
            account.user?.let(::escape),
            account.signedInSince?.let { "signed in ${time(it)}" },
            account.accessTokenValidUntil?.let { "token expires ${time(it)}" },
            account.lastRefresh?.let { "refreshed ${time(it)}" },
        ).joinToString(" · ")
        return """
            <div class="account ${account.state.name.lowercase()}">
              $KEY_ICON<strong>${escape(account.account)}</strong>${stateBadge(account.state)}
              $consequence
              ${if (facts.isEmpty()) "" else """<span class="muted">$facts</span>"""}
              $action
              ${account.passwordFile?.let { """<span class="muted line">Password file ${passwordFile(it)}</span>""" } ?: ""}
              ${account.lastError?.let { """<span class="note error line">${escape(it)}</span>""" } ?: ""}
            </div>
        """.trimIndent()
    }

    /** Where the account writes its token for other clients, when it was last written and why it could not be. */
    private fun passwordFile(file: PasswordFileView): String {
        val written = file.lastWritten?.let { "written ${time(it)}" } ?: "not written yet"
        val error = file.lastError?.let { """ <span class="note error">${escape(it)}</span>""" } ?: ""
        return "${escape(file.path)}, $written$error"
    }

    /** One folding section per kind of environment; within it the environments keep the order of the configuration. */
    private fun environmentSections(available: List<EnvironmentView>, unavailable: List<UnavailableEnvironmentView>): String {
        val availableByType = available.groupBy { it.type }
        val unavailableByType = unavailable.groupBy { it.type }
        return KIND_ORDER.filter { it in availableByType || it in unavailableByType }
            .joinToString("\n") { type -> kindSection(type, availableByType[type].orEmpty(), unavailableByType[type].orEmpty()) }
    }

    private fun kindSection(type: EnvironmentType, available: List<EnvironmentView>, unavailable: List<UnavailableEnvironmentView>): String {
        val configuredOrder = hubProperties.environments.keys.toList()
        val rows = available.map { view -> configuredOrder.indexOf(view.name).let { it to environmentRow(it, view) } } +
            unavailable.map { view -> configuredOrder.indexOf(view.name).let { it to unavailableRow(it, view) } }
        return """
            <details class="kind" data-kind="$type" data-order="${KIND_ORDER.indexOf(type)}" open>
              <summary>${logo(type)}<span class="kind-name">${typeLabel(type)}</span><span class="muted">${environmentCount(rows.size, unavailable.size)}</span>${kindSummary(available.map { it.state })}${moveButtons(type)}<span class="chevron">$CHEVRON_DOWN_ICON</span></summary>
              <table class="environments">
                <colgroup><col class="name"><col class="state"><col class="since"><col class="access"><col class="availability"><col class="go"></colgroup>
                <thead><tr><th data-sort="name"><button type="button" class="sort">Environment $SORT_ICON</button></th><th data-sort="state"><button type="button" class="sort">State $SORT_ICON</button></th><th data-sort="since" class="since"><button type="button" class="sort">Since $SORT_ICON</button></th><th class="access">Access</th><th>Enabled</th><th></th></tr></thead>
                <tbody>
                ${rows.sortedBy { it.first }.joinToString("\n") { it.second }}
                </tbody>
              </table>
            </details>
        """.trimIndent()
    }

    private fun moveButtons(type: EnvironmentType): String {
        val name = typeLabel(type)
        return """<span class="moves"><button type="button" class="icon" data-move="up" title="Move up" aria-label="Move $name up">$ARROW_UP_ICON</button>""" +
            """<button type="button" class="icon" data-move="down" title="Move down" aria-label="Move $name down">$ARROW_DOWN_ICON</button></span>"""
    }

    /** Nothing for a kind clients can use no environment of. */
    private fun kindSummary(states: List<ConnectionState>): String {
        val down = states.count { it == ConnectionState.DOWN }
        val connecting = states.count { it == ConnectionState.CONNECTING }
        return when {
            states.isEmpty() -> ""
            down > 0 -> """<span class="badge down">$down down</span>"""
            connecting > 0 -> """<span class="badge connecting">$connecting connecting</span>"""
            else -> """<span class="badge up">All up</span>"""
        }
    }

    /** The data attributes let the page sort and filter the rows without asking the server. */
    private fun environmentRow(order: Int, view: EnvironmentView): String {
        val path = environmentPath(view.name)
        val searchable = searchableText(view.name, view.description, view.tags)
        return """
            <tr class="environment" data-href="$path" data-order="$order" data-name="${escape(view.name)}" data-state="${view.state}" data-since="${escape(view.since)}" data-search="$searchable">
              <td><a class="environment" href="$path">${escape(view.name)}</a>${tagPills(view.tags)}<div class="description">${escape(view.description)}</div>${view.lastError?.let { """<div class="note error" title="${escape(it)}">${escape(it)}</div>""" } ?: ""}${view.note?.let { """<div class="note warning">${escape(it)}</div>""" } ?: ""}</td>
              <td class="state">${stateBadge(view.state)}${checkButton(view)}</td>
              <td class="since">${time(view.since)}</td>
              <td class="access">${accessPill(view)}${view.entra?.let { """ <span class="pill">Entra ${escape(it.account)}</span>""" } ?: ""}</td>
              <td class="availability">${switchOffButton(view.name)}</td>
              <td class="go">$CHEVRON_RIGHT_ICON</td>
            </tr>
        """.trimIndent()
    }

    private fun checkButton(view: EnvironmentView): String {
        val button = if (view.credentialRefusal == null) {
            """<button type="submit" class="icon" title="Check this environment now" aria-label="Check ${escape(view.name)} now">$REFRESH_ICON</button>"""
        } else {
            """<button type="submit" title="Sign in once with the configured credentials">Try once</button>"""
        }
        return """<form method="post" action="${checkPath(view.name)}">$button</form>"""
    }

    private fun seeOther(path: String): ResponseEntity<Void> =
        ResponseEntity.status(HttpStatus.SEE_OTHER).location(URI.create(path)).build()

    companion object {
        /** The value of the `return` form field that brings a check back to the environment's detail page. */
        const val RETURN_TO_DETAIL = "detail"

        /** The image names its configuration with the first, a run from a checkout with either. */
        private val CONFIGURATION_LOCATION_PROPERTIES = listOf("spring.config.additional-location", "spring.config.location")
    }
}

/**
 * Filters, sorts, folds and orders the sections as the reader set them, and remembers that in the browser, so it
 * survives the live updates, a reload and a restart of the hub. A remembered value of another shape, such as a
 * sort by a column a later version no longer has, is ignored.
 */
private const val STATUS_PAGE_SCRIPT = """
    const store = {
      read(key, fallback, valid) {
        try {
          const value = JSON.parse(localStorage.getItem('mcp-hub.' + key));
          return value !== null && valid(value) ? value : fallback;
        } catch {
          return fallback;
        }
      },
      write(key, value) { try { localStorage.setItem('mcp-hub.' + key, JSON.stringify(value)); } catch { } },
    };
    const stateRank = { DOWN: 0, CONNECTING: 1, UP: 2, DISABLED: 3 };
    const sortValue = {
      name: row => row.dataset.name,
      state: row => stateRank[row.dataset.state] + row.dataset.name,
      since: row => row.dataset.since,
    };
    const readFolded = () => new Set(store.read('folded', [], value => Array.isArray(value)));
    const readKindOrder = () => store.read('kind-order', [], value => Array.isArray(value));
    const kindSections = () => [...document.querySelectorAll('details.kind[data-kind]')];
    const byDefaultOrder = (first, second) => first.dataset.order - second.dataset.order;
    const filter = document.getElementById('filter');
    const defaultOrderButton = document.getElementById('default-order');
    const foldButtons = [document.getElementById('collapse-all'), document.getElementById('expand-all')];
    const stateChoices = [...document.querySelectorAll('input[name=environment-state]')];
    const chosenState = () => stateChoices.find(choice => choice.checked).value;
    const rememberedState = store.read('environment-state', '', value => stateChoices.some(choice => choice.value === value));
    for (const choice of stateChoices) choice.checked = choice.value === rememberedState;
    filter.value = store.read('filter', '', value => typeof value === 'string');
    let sort = store.read('sort', null, value => Object.hasOwn(sortValue, value.key) && Math.abs(value.direction) === 1);
    const compare = (first, second) => {
      if (!sort) return first.dataset.order - second.dataset.order;
      const [a, b] = [sortValue[sort.key](first), sortValue[sort.key](second)];
      return (a < b ? -1 : a > b ? 1 : 0) * sort.direction;
    };
    /* Sections may be missing from the page then, so there is no moving them past one another. */
    const isFiltered = () => filter.value.trim() !== '' || chosenState() !== '';
    /* A kind the remembered order does not name comes last. Sections in place are not touched, so focus stays. */
    function orderKinds() {
      const order = readKindOrder();
      const place = kind => order.includes(kind.dataset.kind) ? order.indexOf(kind.dataset.kind) : order.length;
      const shown = kindSections();
      const ordered = [...shown].sort((first, second) => place(first) - place(second) || byDefaultOrder(first, second));
      if (ordered.some((kind, index) => kind !== shown[index])) shown[0].parentElement.append(...ordered);
      defaultOrderButton.hidden = isFiltered() || order.length === 0;
    }
    function moveKind(button) {
      const kind = button.closest('details.kind');
      const up = button.dataset.move === 'up';
      const neighbour = up ? kind.previousElementSibling : kind.nextElementSibling;
      if (up) neighbour.before(kind); else neighbour.after(kind);
      const kinds = kindSections();
      const isDefault = kinds.every((each, index) => index === 0 || byDefaultOrder(kinds[index - 1], each) < 0);
      store.write('kind-order', isDefault ? [] : kinds.map(each => each.dataset.kind));
      arrange();
      button.focus();
      if (document.activeElement !== button) kind.querySelector('[data-move]:not([data-move=' + button.dataset.move + '])').focus();
    }
    function filterRows(section, text) {
      const state = chosenState();
      const rows = [...section.querySelectorAll('tbody tr')];
      for (const row of rows) {
        const rowState = row.dataset.state === 'DISABLED' ? 'disabled' : 'enabled';
        row.hidden = !row.dataset.search.includes(text) || (state !== '' && rowState !== state);
      }
      section.hidden = rows.every(row => row.hidden);
    }
    function arrange() {
      orderKinds();
      const text = filter.value.trim().toLowerCase();
      const folded = readFolded();
      for (const button of foldButtons) button.hidden = text !== '';
      for (const kind of kindSections()) {
        const body = kind.querySelector('tbody');
        const rows = [...body.rows].sort(compare);
        body.append(...rows);
        filterRows(kind, text);
        kind.querySelector('.moves').hidden = isFiltered();
        kind.open = text !== '' || !folded.has(kind.dataset.kind);
        for (const header of kind.querySelectorAll('th[data-sort]')) {
          const sorted = sort?.key === header.dataset.sort;
          header.setAttribute('aria-sort', sorted ? (sort.direction > 0 ? 'ascending' : 'descending') : 'none');
        }
      }
    }
    for (const choice of stateChoices) {
      choice.addEventListener('change', () => { store.write('environment-state', chosenState()); arrange(); });
    }
    filter.addEventListener('input', () => { store.write('filter', filter.value); arrange(); });
    const foldAll = fold => {
      store.write('folded', fold ? kindSections().map(kind => kind.dataset.kind) : []);
      arrange();
    };
    foldButtons[0].addEventListener('click', () => foldAll(true));
    foldButtons[1].addEventListener('click', () => foldAll(false));
    defaultOrderButton.addEventListener('click', () => { store.write('kind-order', []); arrange(); });
    document.addEventListener('click', event => {
      const leftOpen = [...document.querySelectorAll('#about[open], #profile[open]')].find(menu => !menu.contains(event.target));
      if (leftOpen) {
        leftOpen.open = false;
        return;
      }
      const move = event.target.closest('[data-move]');
      if (move) {
        event.preventDefault();
        moveKind(move);
        return;
      }
      const header = event.target.closest('th[data-sort]');
      if (header) {
        const key = header.dataset.sort;
        sort = sort?.key !== key ? { key, direction: 1 } : sort.direction > 0 ? { key, direction: -1 } : null;
        store.write('sort', sort);
        arrange();
        return;
      }
      const row = event.target.closest('tr[data-href]');
      const selecting = !getSelection().isCollapsed;
      if (row && !selecting && !event.target.closest('a, button, form')) location.href = row.dataset.href;
    });
    document.addEventListener('toggle', event => {
      const kind = event.target;
      if (!kind.matches('details.kind') || filter.value.trim() !== '') return;
      const folded = readFolded();
      if (kind.open) folded.delete(kind.dataset.kind); else folded.add(kind.dataset.kind);
      store.write('folded', [...folded]);
    }, true);
    /* A button submits its form, which loads the page anew, and the browser would then start at its top. */
    function returnToScrollPosition() {
      const key = 'mcp-hub.scroll-position';
      document.addEventListener('submit', () => { try { sessionStorage.setItem(key, scrollY); } catch { } });
      try {
        const position = sessionStorage.getItem(key);
        sessionStorage.removeItem(key);
        if (position !== null) scrollTo(0, Number(position));
      } catch { }
    }
    arrange();
    returnToScrollPosition();
    keepUpdated(arrange);
"""
