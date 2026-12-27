package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.entra.EntraAccountState
import cz.lubos.mcphub.target.ConnectionProbe
import cz.lubos.mcphub.target.ConnectionState
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID

// What the status page and the detail page of an environment share, so that they look alike.

/** While a check runs the outcome is seconds away, so the pages update quickly until it is known. */
private const val RELOAD_SECONDS_WHILE_CHECKING = 2
private const val RELOAD_SECONDS = 10

private const val PRODUCT_NAME = "MCP Hub"

/**
 * Differs after every restart of the hub, so an open page sees that the hub may now run another version
 * or configuration and loads itself again whole, its script and style included.
 */
internal val RUN_ID = UUID.randomUUID().toString()

internal fun reloadSeconds(connectionProbe: ConnectionProbe) =
    if (connectionProbe.isProbing) RELOAD_SECONDS_WHILE_CHECKING else RELOAD_SECONDS

internal fun environmentPath(environmentName: String) =
    "/status/environment/${URLEncoder.encode(environmentName, StandardCharsets.UTF_8)}"

internal fun checkPath(environmentName: String) =
    "/status/check/${URLEncoder.encode(environmentName, StandardCharsets.UTF_8)}"

/**
 * A link to another site, [html] being its text: it opens in a new tab, so the hub's page stays open, and
 * its icon says it leads away. The other site learns neither the page it came from nor gets a hold of it.
 */
internal fun externalLink(url: String, html: String) =
    """<a class="external" href="${escape(url)}" target="_blank" rel="noopener noreferrer" title="Opens in a new tab">$html$EXTERNAL_LINK_ICON</a>"""

internal const val LOG_PATH = "/status/log"

internal const val LOG_STREAM_PATH = "/status/log/stream"

/** The stream of new lines for a page of this run of the hub: of [environment], or of the whole log without it. */
internal fun logStreamPath(environment: String?) =
    "$LOG_STREAM_PATH?run=$RUN_ID" + (environment?.let { "&environment=" + URLEncoder.encode(it, StandardCharsets.UTF_8) } ?: "")

/** The product's own logo, served from `static/logos`; the name next to it says what it is. */
internal fun logo(type: EnvironmentType) = """<img class="logo" src="/logos/${type.name.lowercase()}.svg" alt="">"""

/** The databases first, then the services; the status page shows one section per kind in this order. */
internal val KIND_ORDER = listOf(
    EnvironmentType.ORACLE,
    EnvironmentType.POSTGRESQL,
    EnvironmentType.MSSQL,
    EnvironmentType.GRAFANA,
    EnvironmentType.HARBOR,
    EnvironmentType.ARTIFACTORY,
    EnvironmentType.JIRA,
    EnvironmentType.MCP,
)

internal fun typeLabel(type: EnvironmentType) = when (type) {
    EnvironmentType.ORACLE -> "Oracle"
    EnvironmentType.POSTGRESQL -> "PostgreSQL"
    EnvironmentType.MSSQL -> "Microsoft SQL Server"
    EnvironmentType.GRAFANA -> "Grafana"
    EnvironmentType.HARBOR -> "Harbor"
    EnvironmentType.ARTIFACTORY -> "JFrog Artifactory"
    EnvironmentType.JIRA -> "Jira"
    EnvironmentType.MCP -> "MCP server"
}

internal fun stateBadge(state: ConnectionState) = when (state) {
    ConnectionState.CONNECTING -> """<span class="badge connecting">Connecting</span>"""
    ConnectionState.UP -> """<span class="badge up">Up</span>"""
    ConnectionState.DOWN -> """<span class="badge down">Down</span>"""
}

internal fun stateBadge(state: EntraAccountState) = when (state) {
    EntraAccountState.SIGNED_OUT -> """<span class="badge signed_out">Signed out</span>"""
    EntraAccountState.SIGNED_IN -> """<span class="badge signed_in">Signed in</span>"""
    EntraAccountState.SIGN_IN_REQUIRED -> """<span class="badge sign_in_required">Sign-in required</span>"""
}

internal fun accessPill(readOnly: Boolean) =
    if (readOnly) """<span class="pill">read-only</span>""" else """<span class="pill write">writable</span>"""

/** What a client may do on the environment: change things or only read, or how many tools of an MCP server it has. */
internal fun accessPill(view: EnvironmentView): String =
    if (view.type == EnvironmentType.MCP) toolCountPill(view.tools) else accessPill(view.readOnly != false)

/** The number of tools is not known until the server was reached for the first time. */
internal fun toolCountPill(tools: ToolCountView?): String =
    if (tools == null) "—" else """<span class="pill">${tools.enabled} of ${tools.offered} tools</span>"""

/** The worst state among them: one environment down makes the whole page read as down. */
internal fun overallState(states: Collection<ConnectionState>) = when {
    ConnectionState.DOWN in states -> ConnectionState.DOWN
    ConnectionState.CONNECTING in states -> ConnectionState.CONNECTING
    else -> ConnectionState.UP
}

/**
 * The hub's mark in the colour of [state], so a browser tab shows at a glance which tab it is and whether
 * something is down. The strokes are thicker than in the header, as a tab draws it at 16 pixels.
 */
internal fun favicon(state: ConnectionState): String {
    val color = when (state) {
        ConnectionState.CONNECTING -> "d4a017"
        ConnectionState.UP -> "2e9e57"
        ConnectionState.DOWN -> "d93a30"
    }
    val svg = """<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='currentColor' """ +
        """stroke-width='2.4' stroke-linecap='round' color='#$color'>$HUB_MARK</svg>"""
    val encoded = svg.replace("#", "%23").replace("<", "%3C").replace(">", "%3E")
    return """<link rel="icon" id="favicon" href="data:image/svg+xml,$encoded">"""
}

/** Every page names its hub, so the windows of several hubs can be told apart. */
internal fun pageTitle(page: String, hubProperties: HubProperties) = "$page – ${hubName(hubProperties) ?: PRODUCT_NAME}"

internal fun statusPageTitle(hubProperties: HubProperties) =
    hubName(hubProperties)?.let { statusHeading(hubProperties) } ?: "$PRODUCT_NAME status"

internal fun statusHeading(hubProperties: HubProperties) =
    hubName(hubProperties)?.let { "$it – $PRODUCT_NAME" } ?: PRODUCT_NAME

private fun hubName(hubProperties: HubProperties): String? = hubProperties.name?.takeIf(String::isNotBlank)

/** Without script the page reloads itself; with it, [LIVE_UPDATE_SCRIPT] updates it in place instead. */
internal fun pageHead(title: String, state: ConnectionState, reloadSeconds: Int) =
    """
    <meta charset="utf-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <noscript><meta http-equiv="refresh" content="$reloadSeconds"></noscript>
    <meta name="mcp-hub-run" content="$RUN_ID">
    <title>${escape(title)}</title>
    ${favicon(state)}
    <style>$STATUS_PAGE_STYLE</style>
    """.trimIndent()

/** Tabler Icons (tabler.io/icons), MIT License, Copyright (c) 2020-2024 Paweł Kuna; drawn in the colour of the text. */
private fun icon(paths: String) =
    """<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" """ +
        """stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">$paths</svg>"""

internal val REFRESH_ICON = icon("""<path d="M20 11a8.1 8.1 0 0 0 -15.5 -2m-.5 -4v4h4"/><path d="M4 13a8.1 8.1 0 0 0 15.5 2m.5 4v-4h-4"/>""")
internal val CHEVRON_RIGHT_ICON = icon("""<path d="M9 6l6 6l-6 6"/>""")
internal val CHEVRON_DOWN_ICON = icon("""<path d="M6 9l6 6l6 -6"/>""")
internal val ARROW_UP_ICON = icon("""<path d="M12 5l0 14"/><path d="M18 11l-6 -6"/><path d="M6 11l6 -6"/>""")
internal val ARROW_LEFT_ICON = icon("""<path d="M5 12l14 0"/><path d="M5 12l6 6"/><path d="M5 12l6 -6"/>""")
internal val SORT_ICON = icon("""<path d="M8 9l4 -4l4 4"/><path d="M16 15l-4 4l-4 -4"/>""")
internal val ARROW_DOWN_ICON = icon("""<path d="M12 5l0 14"/><path d="M18 13l-6 6"/><path d="M6 13l6 6"/>""")

/** Drawn here in the style of Tabler Icons: chevrons pointing in fold every section, pointing out unfold them. */
internal val EXTERNAL_LINK_ICON = icon(
    """<path d="M12 6h-6a2 2 0 0 0 -2 2v10a2 2 0 0 0 2 2h10a2 2 0 0 0 2 -2v-6"/><path d="M11 13l9 -9"/><path d="M15 4h5v5"/>""",
)
internal val COLLAPSE_ALL_ICON = icon("""<path d="M7 4l5 5l5 -5"/><path d="M7 20l5 -5l5 5"/>""")
internal val EXPAND_ALL_ICON = icon("""<path d="M7 9l5 -5l5 5"/><path d="M7 15l5 5l5 -5"/>""")
internal val RESTORE_ICON = icon(
    """<path d="M3.06 13a9 9 0 1 0 .49 -4.087"/><path d="M3 4.001v5h5"/><path d="M11 12a1 1 0 1 0 2 0a1 1 0 1 0 -2 0"/>""",
)
internal val COPY_ICON = icon(
    """<path d="M7 9.667a2.667 2.667 0 0 1 2.667 -2.667h8.666a2.667 2.667 0 0 1 2.667 2.667v8.666a2.667 2.667 0 0 1 -2.667 2.667h-8.666a2.667 2.667 0 0 1 -2.667 -2.667l0 -8.666"/>""" +
        """<path d="M4.012 16.737a2.005 2.005 0 0 1 -1.012 -1.737v-10c0 -1.1 .9 -2 2 -2h10c.75 0 1.158 .385 1.5 1"/>""",
)
internal val CHECK_ICON = icon("""<path d="M5 12l5 5l10 -10"/>""")

/** The copy icon, which a tick replaces for a moment once the text is copied; see [COPY_SCRIPT]. */
internal val COPY_ICONS = """<span class="idle-icon">$COPY_ICON</span><span class="done-icon">$CHECK_ICON</span>"""

internal val LOG_ICON = icon(
    """<path d="M14 3v4a1 1 0 0 0 1 1h4"/><path d="M17 21h-10a2 2 0 0 1 -2 -2v-14a2 2 0 0 1 2 -2h7l5 5v11a2 2 0 0 1 -2 2z"/>""" +
        """<path d="M9 9l1 0"/><path d="M9 13l6 0"/><path d="M9 17l6 0"/>""",
)
internal val KEY_ICON = icon(
    """<path d="M16.555 3.843l3.602 3.602a2.877 2.877 0 0 1 0 4.069l-2.643 2.643a2.877 2.877 0 0 1 -4.069 0l-.301 -.301l-6.558 6.558a2 2 0 0 1 -1.239 .578l-.175 .008h-1.172a1 1 0 0 1 -.993 -.883l-.007 -.117v-1.172a2 2 0 0 1 .467 -1.284l.119 -.13l.414 -.414h2v-2h2v-2l2.144 -2.144l-.301 -.301a2.877 2.877 0 0 1 0 -4.069l2.643 -2.643a2.877 2.877 0 0 1 4.069 0"/>""" +
        """<path d="M15 9h.01"/>""",
)

/** The shapes of the mark, drawn in the current colour; single quotes let it sit in a data URI inside a double-quoted attribute. */
private const val HUB_MARK = """<path d='M12 12L12 4.5M12 12L19.1 9.7M12 12L16.4 18.1M12 12L7.6 18.1M12 12L4.9 9.7'/>""" +
    """<circle cx='12' cy='12' r='3' fill='currentColor'/><circle cx='12' cy='3.6' r='1.8'/><circle cx='20' cy='9.4' r='1.8'/>""" +
    """<circle cx='17' cy='18.8' r='1.8'/><circle cx='7' cy='18.8' r='1.8'/><circle cx='4' cy='9.4' r='1.8'/>"""

/** The hub's own mark: the environments it connects around one centre, drawn in the colour of the links. */
internal const val HUB_LOGO = """<svg class="hub-logo" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" """ +
    """stroke-linecap="round" aria-hidden="true">$HUB_MARK</svg>"""

internal const val STATUS_PAGE_STYLE = """
    :root { color-scheme: light dark; --page: #ffffff; --text: #1b1b1b; --muted: #6b6b6b; --border: #e3e3e3;
      --surface: #f5f5f4; --hover: #f1f4f9; --link: #1f5fbf; --control: #f4f4f4; --control-border: #c4c4c4;
      --up: #197d3a; --up-bg: #e6f4ea; --down: #b3261e; --down-bg: #fdecea; --wait: #8a6d00; --wait-bg: #fff4d6;
      --write: #7a5300; --write-bg: #fff1d6; --banner: #fff8dc; --banner-border: #e6c65c; --refused-border: #e0a19c; }
    @media (prefers-color-scheme: dark) {
      :root { --page: #16171a; --text: #e7e7e7; --muted: #a0a0a0; --border: #2e3033; --surface: #1f2124;
        --hover: #23262b; --link: #7fb0ff; --control: #26282c; --control-border: #3a3d42;
        --up: #62c37d; --up-bg: #1b3324; --down: #ef7a72; --down-bg: #3a1d1b; --wait: #d9b03a; --wait-bg: #3a3117;
        --write: #e0b75a; --write-bg: #3a2f17; --banner: #2f2a17; --banner-border: #6b5a1e; --refused-border: #7a3530; }
    }
    body { font: 14px/1.5 system-ui, sans-serif; margin: 2rem auto; max-width: 72rem; padding: 0 1rem;
      color: var(--text); background: var(--page); }
    [hidden] { display: none !important; }
    header { display: flex; align-items: center; flex-wrap: wrap; gap: .6rem 1rem; margin: 0 0 1rem; }
    h1 { font-size: 1.3rem; margin: 0; }
    h2 { font-size: 1rem; margin: 1.5rem 0 .5rem; }
    a { color: var(--link); }
    .muted, .note { color: var(--muted); font-size: .85em; }
    .note.error { color: var(--down); }
    .note.warning { color: var(--wait); }
    .hub-logo { width: 1.8rem; height: 1.8rem; flex: none; color: var(--link); }
    .header-actions { margin-left: auto; display: flex; align-items: center; flex-wrap: wrap; gap: .6rem 1rem; }
    .probe { color: var(--muted); font-size: .9em; display: flex; align-items: center; gap: .4rem; }
    .probe.offline { color: var(--down); }
    body.offline #probe { display: none; }
    body.offline > :not(header), body.offline header form, body.offline details.about { opacity: .55; }
    details.about { position: relative; }
    details.about > summary { list-style: none; cursor: pointer; }
    details.about > summary::-webkit-details-marker { display: none; }
    .chip { display: inline-flex; align-items: center; gap: .35rem; padding: .1rem .7rem; border: 1px solid var(--control-border);
      border-radius: 999px; font-size: .85em; color: var(--muted); white-space: nowrap; }
    .chip.new { color: var(--link); border-color: var(--link); }
    details.about .panel { position: absolute; right: 0; top: calc(100% + .4rem); z-index: 1; min-width: 21rem;
      padding: .6rem .9rem; border: 1px solid var(--border); border-radius: 10px; background: var(--page);
      box-shadow: 0 6px 20px rgb(0 0 0 / .18); font-size: .9em; }
    details.about dl { display: grid; grid-template-columns: max-content 1fr; gap: .2rem 1rem; margin: 0 0 .5rem; }
    details.about dt { color: var(--muted); }
    details.about dd { margin: 0; overflow-wrap: anywhere; }
    details.about .links { display: flex; gap: 1rem; }
    a.external { display: inline-flex; align-items: center; gap: .25em; }
    a.external svg.icon { width: .85em; height: .85em; opacity: .75; }
    .spinner { width: .9em; height: .9em; border: 2px solid var(--border); border-top-color: var(--muted);
      border-radius: 50%; animation: spin .8s linear infinite; }
    @keyframes spin { to { transform: rotate(360deg); } }
    @property --elapsed { syntax: '<percentage>'; inherits: false; initial-value: 0%; }
    .countdown { width: .9em; height: .9em; border-radius: 50%;
      background: conic-gradient(var(--muted) var(--elapsed), var(--border) 0); animation: countdown linear forwards; }
    @keyframes countdown { to { --elapsed: 100%; } }
    @media (prefers-reduced-motion: reduce) { .spinner { animation-duration: 3s; } }
    .banner { display: flex; align-items: center; gap: .6rem; margin: 0 0 1rem; padding: .6rem .8rem;
      border: 1px solid var(--banner-border); border-radius: 8px; background: var(--banner); }
    .banner .button, .banner form { margin-left: auto; }
    .banner.refused { border-color: var(--refused-border); background: var(--down-bg); }
    form { margin: 0; }
    .button, button { font: inherit; display: inline-flex; align-items: center; gap: .35rem; padding: .2rem .7rem;
      border: 1px solid var(--control-border); border-radius: 6px; background: var(--control); color: inherit;
      text-decoration: none; cursor: pointer; white-space: nowrap; }
    button.icon { padding: .2rem .3rem; }
    /* A button gives way under the pointer, so a click is felt even before what it does shows. */
    .button:active, button:active { transform: translateY(1px); filter: brightness(.9); }
    button .idle-icon, button .done-icon { display: inline-flex; }
    button .done-icon, button.copied .idle-icon { display: none; }
    button.copied .done-icon { display: inline-flex; }
    button.copied { color: var(--up); border-color: var(--up); }
    button.failed { color: var(--down); border-color: var(--down); }
    pre.log-detail.flash { animation: flash .9s ease-out; }
    @keyframes flash { from { box-shadow: 0 0 0 2px var(--link); } to { box-shadow: 0 0 0 2px transparent; } }
    @media (prefers-reduced-motion: reduce) { pre.log-detail.flash { animation: none; } }
    svg.icon { width: 1em; height: 1em; flex: none; }
    img.logo { width: 1.4rem; height: 1.4rem; flex: none; }
    input[type=search] { font: inherit; padding: .25rem .6rem; border: 1px solid var(--control-border); border-radius: 6px;
      background: var(--page); color: inherit; width: 18rem; max-width: 100%; }
    .badge { display: inline-flex; align-items: center; gap: .35rem; padding: .05rem .6rem; border-radius: 999px;
      font-size: .85em; white-space: nowrap; }
    .badge::before { content: ""; width: .5rem; height: .5rem; border-radius: 50%; background: currentColor; }
    .badge.up, .badge.signed_in { color: var(--up); background: var(--up-bg); }
    .badge.down, .badge.sign_in_required { color: var(--down); background: var(--down-bg); }
    .badge.connecting, .badge.signed_out { color: var(--wait); background: var(--wait-bg); }
    .pill { font-size: .8em; padding: 0 .45rem; border-radius: 4px; background: var(--surface); color: var(--muted);
      white-space: nowrap; }
    .pill.tag { border: 1px solid var(--border); background: none; }
    button.toggle { width: 2.1rem; height: 1.2rem; padding: 0 .15rem; border-radius: 999px; background: var(--control); }
    button.toggle::before { content: ""; width: .75rem; height: .75rem; border-radius: 50%; background: var(--muted); }
    button.toggle[aria-checked=true] { justify-content: flex-end; background: var(--up); border-color: var(--up); }
    button.toggle[aria-checked=true]::before { background: var(--page); }
    .pill.write { background: var(--write-bg); color: var(--write); }
    /* The log page takes the whole width of the window; the text above the list stays narrow enough to read. */
    body.wide { max-width: none; }
    body.wide .lead { max-width: 72rem; }
    .toolbar { display: flex; align-items: center; flex-wrap: wrap; gap: .6rem; margin: 1.5rem 0 .6rem; }
    .toolbar h2 { margin: 0; }
    .toolbar input[type=search] { margin-left: auto; }
    div.switch { display: inline-flex; border: 1px solid var(--control-border); border-radius: 6px; overflow: hidden; }
    div.switch label { padding: .3rem .8rem; color: var(--muted); cursor: pointer; }
    div.switch label + label { border-left: 1px solid var(--control-border); }
    div.switch label:hover { background: var(--hover); }
    div.switch label:has(:checked) { background: var(--control); color: var(--text); font-weight: 600; }
    div.switch label:has(:focus-visible) { outline: 2px solid var(--link); outline-offset: -2px; }
    div.switch input { position: absolute; opacity: 0; pointer-events: none; }
    .account { display: flex; align-items: center; flex-wrap: wrap; gap: .4rem .8rem; margin: 0 0 .5rem;
      padding: .5rem .8rem; border: 1px solid var(--border); border-radius: 10px; }
    .account .action { margin-left: auto; }
    .account .line { flex-basis: 100%; }
    .account.signed_out { border-color: var(--banner-border); background: var(--banner); }
    .account.signed_out .waiting { color: var(--wait); }
    .account.sign_in_required { border-color: var(--refused-border); background: var(--down-bg); }
    .account.sign_in_required .waiting { color: var(--down); }
    .button.primary { background: var(--text); border-color: var(--text); color: var(--page); }
    details.kind { border: 1px solid var(--border); border-radius: 10px; margin: 0 0 .75rem; overflow: hidden; }
    details.kind > summary { display: flex; align-items: center; gap: .6rem; padding: .5rem .8rem;
      background: var(--surface); cursor: pointer; list-style: none; }
    details.kind > summary::-webkit-details-marker { display: none; }
    details.kind > summary > .moves, details.kind > summary > .moves[hidden] + .chevron { margin-left: auto; }
    details.kind > summary .chevron { transition: transform .15s; }
    details.kind:not([open]) > summary .chevron { transform: rotate(-90deg); }
    .kind-name { font-weight: 600; }
    /* The arrows show under the pointer or with the keyboard, and always where no pointer can hover. */
    .moves { display: inline-flex; gap: .3rem; opacity: 0; }
    summary:hover > .moves, .moves:has(:focus-visible) { opacity: 1; }
    @media (hover: none) { .moves { opacity: 1; } }
    @media (max-width: 30rem) { details.kind > summary > .muted { display: none; } }
    details.kind:first-child [data-move=up], details.kind:last-child [data-move=down] { visibility: hidden; }
    table { border-collapse: collapse; width: 100%; }
    th, td { text-align: left; padding: .45rem .8rem; border-top: 1px solid var(--border); vertical-align: middle; }
    th { font-weight: 600; color: var(--muted); font-size: .85em; }
    button.sort { all: unset; cursor: pointer; display: inline-flex; align-items: center; gap: .25rem; }
    button.sort:focus-visible { outline: 2px solid var(--link); }
    [aria-sort=ascending], [aria-sort=descending] { color: var(--text); }
    [aria-sort=ascending] .order.descending, [aria-sort=descending] .order.ascending { display: none; }
    .order { display: inline-flex; }
    tr.environment[data-href] { cursor: pointer; }
    tr.environment:hover td { background: var(--hover); }
    a.environment { font-weight: 600; text-decoration: none; }
    a.environment:hover { text-decoration: underline; }
    .description { color: var(--muted); font-size: .85em; }
    td.state { white-space: nowrap; }
    tr.unavailable td.state { white-space: normal; }
    tr.unavailable td { color: var(--muted); }
    tr.unavailable td:not(.availability) > * { opacity: .7; }
    span.environment { font-weight: 600; }
    td.state form { display: inline-block; vertical-align: middle; margin-left: .3rem; }
    td.go { color: var(--muted); }
    table.environments { table-layout: fixed; }
    table.environments col.state { width: 8.5rem; }
    table.environments col.since { width: 8rem; }
    table.environments col.access { width: 9.5rem; }
    table.environments col.go { width: 2rem; }
    table.environments col.availability { width: 5.5rem; }
    table.environments td:first-child { overflow-wrap: anywhere; }
    table.environments .note.error { display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; }
    @media (max-width: 48rem) {
      table.environments col.since, table.environments col.access,
      table.environments tr > .since, table.environments tr > .access { display: none; }
    }
    @media (max-width: 30rem) {
      table.environments col.availability { width: 4rem; }
    }
    header form.check { margin-left: auto; }
    p.lead { color: var(--muted); margin: 0 0 1rem; }
    .facts { display: grid; grid-template-columns: repeat(auto-fit, minmax(11rem, 1fr)); gap: .6rem; margin: 0 0 1rem; }
    .fact { background: var(--surface); border-radius: 8px; padding: .5rem .8rem; }
    .fact .label { color: var(--muted); font-size: .8em; }
    .fact .value { display: flex; align-items: center; flex-wrap: wrap; gap: .4rem; }
    details.tool { border-top: 1px solid var(--border); padding: .4rem .6rem; }
    details.tool summary { display: flex; gap: .8rem; align-items: baseline; cursor: pointer; }
    details.tool summary code { min-width: 16rem; }
    details.tool .summary { color: var(--muted); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; flex: 1; }
    details.tool[open] .summary { display: none; }
    @media (max-width: 48rem) {
      details.tool summary code { min-width: 0; overflow-wrap: anywhere; flex: 1; }
      details.tool .summary { display: none; }
    }
    details.tool .text { margin: .5rem 0; white-space: pre-line; }
    details.tool.unavailable summary code { color: var(--muted); }
    .mode { font-size: .8em; padding: 0 .45rem; border-radius: 4px; background: var(--surface); color: var(--muted); }
    .mode.write { background: var(--write-bg); color: var(--write); }
    .mode.enabled { background: var(--up-bg); color: var(--up); }
    .mode.not-published { background: var(--down-bg); color: var(--down); }
    details.multiselect { position: relative; }
    details.multiselect > summary { list-style: none; }
    details.multiselect > summary::-webkit-details-marker { display: none; }
    details.multiselect .none { margin: .15rem 0; color: var(--muted); white-space: nowrap; }
    details.multiselect .choice { display: inline-block; max-width: 16rem; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    details.multiselect .panel { position: absolute; left: 0; top: calc(100% + .3rem); z-index: 1; min-width: 100%;
      max-height: 20rem; overflow: auto; padding: .4rem .7rem; border: 1px solid var(--border); border-radius: 8px;
      background: var(--page); box-shadow: 0 6px 20px rgb(0 0 0 / .18); }
    details.multiselect label { display: flex; align-items: center; gap: .4rem; padding: .15rem 0; white-space: nowrap; cursor: pointer; }
    form.panel { display: grid; grid-template-columns: 1em max-content max-content max-content; gap: 0 .8rem; }
    button.profile { display: grid; grid-template-columns: subgrid; grid-column: 1 / -1; padding: .3rem .4rem;
      border: 0; background: none; text-align: left; }
    button.profile:hover { background: var(--hover); }
    button.profile[aria-current] .name { font-weight: 600; }
    button.profile .takes, button.profile .count { color: var(--muted); }
    button.profile .count { text-align: right; }
    @media (max-width: 48rem) {
      .toolbar:has(#profile) { position: relative; }
      #profile { position: static; }
      #profile .panel { right: 0; min-width: 0; grid-template-columns: 1em max-content minmax(0, 1fr) max-content; }
      button.profile .takes { white-space: normal; }
    }
    /* Every row is equally high, so the script knows which lines are in view from the scroll position alone. */
    .log { --row: 28px; position: relative; border: 1px solid var(--border); border-radius: 8px; font-size: .9em; }
    .log-head, .log-row { display: grid; grid-template-columns: 7.5em 4.5em minmax(0, 1fr); gap: 0 .8rem; padding: 0 .7rem; align-items: center; }
    .log.with-environment .log-head, .log.with-environment .log-row { grid-template-columns: 7.5em 4.5em 12em minmax(0, 1fr); }
    .log.with-environment.with-client .log-head, .log.with-environment.with-client .log-row { grid-template-columns: 7.5em 4.5em 12em 13em minmax(0, 1fr); }
    .log-head { padding-block: .45rem; border-bottom: 1px solid var(--border); color: var(--muted); font-weight: 600; }
    .log-viewport { height: max(16rem, calc(100vh - 16rem)); overflow-y: auto; }
    .log-rows { position: relative; }
    .log-row { position: absolute; left: 0; right: 0; height: var(--row); white-space: nowrap; cursor: pointer; }
    .log-row > span { overflow: hidden; text-overflow: ellipsis; }
    /* Every other row a shade darker, so the eye keeps to one line; a warning or an error shows in its colour instead. */
    .log-row.stripe { background: color-mix(in srgb, var(--surface) 55%, transparent); }
    .log-row.warn { background: color-mix(in srgb, var(--wait-bg) 70%, transparent); }
    .log-row.error { background: color-mix(in srgb, var(--down-bg) 75%, transparent); }
    .log-row:hover { background: var(--hover); }
    .log-row.selected { background: var(--surface); }
    .log-row .time { font-variant-numeric: tabular-nums; }
    .log-row .time, .log-row .environment, .log-row .client, .log-row .more { color: var(--muted); }
    .log-row .client .session { font-family: ui-monospace, monospace; font-size: .92em; }
    .log-row .level:not(.warn):not(.error) { padding: 0; background: none; }
    .log-row .more { margin-left: .6rem; font-size: .85em; }
    .log.raw .log-head { display: none; }
    .log.raw .log-row { display: block; padding: 0 .7rem; line-height: var(--row); font: 12px/var(--row) ui-monospace, SFMono-Regular, Consolas, monospace; }
    .log.raw .log-row > span { display: block; }
    .log-new { position: absolute; z-index: 1; top: 2.8rem; left: 50%; transform: translateX(-50%); padding: .2rem .8rem; border-radius: 999px; }
    .log.oldest-first .log-new { top: auto; bottom: .6rem; }
    .log-peek { position: fixed; z-index: 2; max-width: min(56rem, calc(100vw - 2rem)); max-height: 50vh; overflow: hidden; padding: .55rem .8rem;
      border: 1px solid var(--control-border); border-radius: 8px; background: var(--page); box-shadow: 0 6px 20px rgb(0 0 0 / .18);
      font-size: .85em; pointer-events: none; }
    .log-peek dl { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: .15rem .8rem; margin: 0; }
    .log-peek dt { color: var(--muted); }
    .log-peek dd { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; }
    .log-peek dd.message { max-height: 30vh; overflow: hidden; }
    /* The parts of a message: a tool call, its result, a state, a write, and the tokens marked in any other line. */
    .lm-code { font: 12px/1.5 ui-monospace, SFMono-Regular, Consolas, monospace; }
    .lm-tool { font-weight: 600; }
    .lm-box { padding: 0 .35rem; border: 1px solid var(--border); border-radius: 4px; background: var(--control); color: var(--muted); }
    .log-peek .lm-box { display: block; width: fit-content; max-width: 100%; margin-top: .2rem; padding: .2rem .5rem; }
    .lm-in, .lm-keyword, .lm-path { color: var(--link); }
    .lm-number { color: var(--wait); }
    .lm-punct { color: color-mix(in srgb, var(--muted) 60%, var(--page)); }
    .lm-ok, .lm-string { color: var(--up); }
    .lm-bad, .lm-error { color: var(--down); }
    .lm-slow { color: var(--wait); }
    .lm-muted { color: var(--muted); }
    .log-row .badge { padding-block: 0; }
    .log-peek .hint { margin: .4rem 0 0; color: var(--muted); }
    label.switch { display: inline-flex; align-items: center; gap: .35rem; color: var(--muted); cursor: pointer; }
    pre.log-detail { margin: .6rem 0 0; padding: .6rem .8rem; max-height: 40vh; overflow: auto; border-radius: 8px; background: var(--surface);
      font: 12px/1.5 ui-monospace, SFMono-Regular, Consolas, monospace; white-space: pre-wrap; overflow-wrap: anywhere; }
    .level { font-size: .8em; padding: 0 .45rem; border-radius: 4px; background: var(--surface); color: var(--muted); }
    .level.warn { background: var(--wait-bg); color: var(--wait); }
    .level.error { background: var(--down-bg); color: var(--down); }
    .tabs { display: flex; gap: .2rem; margin: 1.5rem 0 0; border-bottom: 1px solid var(--border); }
    .tabs [role=tab] { border: 0; border-bottom: 2px solid transparent; border-radius: 0; background: none;
      padding: .4rem .8rem; margin-bottom: -1px; font-weight: 600; color: var(--muted); }
    .tabs [role=tab][aria-selected=true] { color: var(--text); border-bottom-color: var(--link); }
    .tabs [role=tab] .muted { font-weight: normal; }
    [role=tabpanel] > .toolbar { margin-top: .8rem; }
"""

/**
 * The server knows neither the reader's language nor time zone; the browser does. A time reads as how
 * long ago or how soon it is, with the exact moment shown on hover. A line of the log shows its date and time.
 */
internal const val RELATIVE_TIME_SCRIPT = """
    const relative = new Intl.RelativeTimeFormat(undefined, { numeric: 'auto' });
    const narrow = new Intl.RelativeTimeFormat(undefined, { numeric: 'auto', style: 'narrow' });
    const units = [['day', 86400], ['hour', 3600], ['minute', 60], ['second', 1]];
    function showTimes(root) {
      for (const element of root.querySelectorAll('time.exact[datetime]')) {
        element.textContent = new Date(element.dateTime).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
      }
      for (const element of root.querySelectorAll('time[datetime]:not(.exact)')) {
        const moment = new Date(element.dateTime);
        const seconds = Math.round((moment.getTime() - Date.now()) / 1000);
        const [unit, size] = units.find(([, length]) => Math.abs(seconds) >= length) ?? units[units.length - 1];
        element.textContent = (element.classList.contains('short') ? narrow : relative).format(Math.round(seconds / size), unit);
        element.title = moment.toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'medium' });
      }
    }
    showTimes(document);
"""

/**
 * A copy button says for a moment what it did: a tick and what was copied, or that the browser refused.
 * The clipboard is there only on a secure origin, so the pages show the buttons only where it is.
 */
internal const val COPY_SCRIPT = """
    async function copyConfirmed(button, text, done) {
      const label = button.querySelector('.label');
      button.dataset.idleTitle ??= button.title;
      if (label) button.dataset.idleLabel ??= label.textContent;
      clearTimeout(button.confirmation);
      let shown = done;
      try {
        await navigator.clipboard.writeText(text);
        button.classList.replace('failed', 'copied') || button.classList.add('copied');
      } catch {
        shown = 'Copy failed';
        button.classList.replace('copied', 'failed') || button.classList.add('failed');
      }
      button.title = shown;
      if (label) label.textContent = shown;
      button.confirmation = setTimeout(() => {
        button.classList.remove('copied', 'failed');
        button.title = button.dataset.idleTitle;
        if (label) label.textContent = button.dataset.idleLabel;
      }, 1500);
    }
"""

/**
 * Fetches the page again and swaps in only its parts marked data-live, so a filter, a sort or a folded
 * section the reader set stays as it is. The interval is the one the server asks for in data-reload-seconds.
 * After a restart of the hub the page loads again whole; a page whose environment is gone goes to the overview.
 * While the hub does not answer, the page says since when and dims what it shows, as it may be out of date.
 * A part with a data-version is swapped only when that changes, so what the reader opened in it stays open.
 * A page can give the address to fetch, so it is not sent what it gets another way.
 */
internal const val LIVE_UPDATE_SCRIPT = """
    function keepUpdated(afterUpdate, address = () => location.href) {
      const offline = document.getElementById('offline');
      let lastAnswer = new Date();
      const seconds = () => Number(document.querySelector('[data-reload-seconds]').dataset.reloadSeconds);
      const update = async () => {
        try {
          const response = await fetch(address(), { cache: 'no-store' });
          if (response.status === 404) {
            location.href = '/status';
            return;
          }
          if (!response.ok) throw new Error('HTTP ' + response.status);
          const fresh = new DOMParser().parseFromString(await response.text(), 'text/html');
          const run = page => page.querySelector('meta[name="mcp-hub-run"]')?.content;
          if (run(fresh) !== run(document)) {
            location.reload();
            return;
          }
          for (const part of document.querySelectorAll('[data-live]')) {
            const replacement = fresh.getElementById(part.id);
            if (!replacement) continue;
            if (part.dataset.version && part.dataset.version === replacement.dataset.version) continue;
            if (part.matches('details[open]')) replacement.open = true;
            part.replaceWith(replacement);
          }
          document.getElementById('favicon').href = fresh.getElementById('favicon').href;
          lastAnswer = new Date();
          offline.hidden = true;
          document.body.classList.remove('offline');
          showTimes(document);
          afterUpdate();
        } catch (failure) {
          const since = lastAnswer.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' });
          offline.textContent = 'No answer since ' + since + ' · retrying';
          offline.hidden = false;
          document.body.classList.add('offline');
        } finally {
          setTimeout(update, seconds() * 1000);
        }
      };
      setTimeout(update, seconds() * 1000);
    }
"""

internal const val OFFLINE_NOTICE = """<span id="offline" class="probe offline" hidden>No answer from the hub · retrying</span>"""

/** Readable without script as ISO-8601; the script on the page rewrites it in the reader's own format. */
internal fun time(instant: String?) =
    instant?.let { """<time datetime="${escape(it)}">${escape(it)}</time>""" } ?: "—"

/** Safe in text and in a double-quoted attribute. */
internal fun escape(value: String) = value
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")

/** The whole log, each line naming its environment when it has one; [kept] lines are kept now. */
internal fun wholeLog(lines: Int, kept: Int) =
    logView(environment = null, lines, kept, "Nothing has been logged since the hub started.", withClient = true)

/** The lines of [environment]; the page already says which environment it is. */
internal fun environmentLog(environment: String, lines: Int, kept: Int) =
    logView(environment, lines, kept, "Nothing has been logged for this environment since the hub started.")

/**
 * The place for the log, which the script fills from the stream in data-stream: it starts with every line
 * the hub keeps, then brings each new one, and the script keeps as many as data-lines says, as the hub does.
 * With [withClient], a column names the MCP session a tool call came from and the folder its client works in.
 * Only the rows in view are drawn, so tens of thousands of lines cost the browser no more than a screenful.
 * A line pointed at shows whole in a window over the list, with its class and its full time; a click keeps it
 * below the list, its stack trace included.
 */
private fun logView(environment: String?, lines: Int, kept: Int, emptyText: String, withClient: Boolean = false): String {
    val withEnvironment = environment == null
    val classes = "log" + (if (withEnvironment) " with-environment" else "") + (if (withClient) " with-client" else "")
    return """
        <p class="note" id="log-empty"${if (kept == 0) "" else " hidden"}>$emptyText</p>
        <div class="$classes" id="log" data-lines="$lines" data-stream="${escape(logStreamPath(environment))}"${if (kept == 0) " hidden" else ""}>
          <div class="log-head"><span aria-sort="descending"><button type="button" class="sort log-sort" title="Newest first">Time <span class="order descending">$ARROW_DOWN_ICON</span><span class="order ascending">$ARROW_UP_ICON</span></button></span><span>Level</span>${if (withEnvironment) "<span>Environment</span>" else ""}${if (withClient) "<span>Client</span>" else ""}<span>Message</span></div>
          <button type="button" class="log-new" id="log-new" hidden></button>
          <div class="log-viewport" id="log-viewport" tabindex="0"><div class="log-rows" id="log-rows"></div></div>
        </div>
        <div class="log-peek" id="log-peek" hidden></div>
        <pre class="log-detail" id="log-detail" hidden></pre>
    """.trimIndent()
}

/** The switch between the columns and the lines as the console writes them. */
internal const val LOG_RAW_SWITCH = """<label class="switch"><input type="checkbox" id="log-raw-switch"> Raw</label>"""

/** Copies the lines the filters leave, as the console writes them; the clipboard is there only on a secure origin. */
internal val LOG_COPY_BUTTON = """<button type="button" id="log-copy" hidden>$COPY_ICONS<span class="label">Copy</span></button>"""

/**
 * Keeps the lines of the log in memory and draws only the rows in view, in a list as high as all of them.
 * Filters by text, and on the whole log by the levels and environments ticked; the order by time and the
 * raw view as the console writes it are remembered by the browser. Every text of a line goes in as text,
 * never as markup.
 */
internal const val LOG_SCRIPT = """
    const log = document.getElementById('log');
    const viewport = document.getElementById('log-viewport');
    const rowsBox = document.getElementById('log-rows');
    const detail = document.getElementById('log-detail');
    const logText = document.getElementById('log-filter');
    const logLevel = document.getElementById('log-level');
    const logEnvironment = document.getElementById('log-environment');
    const logClient = document.getElementById('log-client');
    const rawSwitch = document.getElementById('log-raw-switch');
    const copyButton = document.getElementById('log-copy');
    const peek = document.getElementById('log-peek');
    const newButton = document.getElementById('log-new');
    const withEnvironment = log.classList.contains('with-environment');
    const withClient = log.classList.contains('with-client');
    const rowHeight = parseFloat(getComputedStyle(log).getPropertyValue('--row'));
    const overscan = 10;
    const timeOfDay = new Intl.DateTimeFormat(undefined, {
      hour: '2-digit', minute: '2-digit', second: '2-digit', fractionalSecondDigits: 3, hourCycle: 'h23' });
    const fullTime = new Intl.DateTimeFormat(undefined, { weekday: 'long', year: 'numeric', month: 'long', day: 'numeric',
      hour: '2-digit', minute: '2-digit', second: '2-digit', fractionalSecondDigits: 3, hourCycle: 'h23' });
    let entries = [];
    let view = [];
    // How many lines left the start of the view since it was filtered, so a line keeps its stripe as others come and go.
    let dropped = 0;
    let selected = null;
    let filters;
    let oldestFirst = localStorage.getItem('mcp-hub.log-oldest-first') === 'true';
    rawSwitch.checked = localStorage.getItem('mcp-hub.log-raw') === 'true';

    function ticked(multiselect) {
      if (!multiselect) return [];
      const boxes = [...multiselect.querySelectorAll('input:checked')];
      multiselect.querySelector('.choice').textContent = boxes.length === 0 ? 'All' : boxes.map(box => box.dataset.label ?? box.value).join(', ');
      return boxes.map(box => box.value);
    }
    document.addEventListener('click', event => {
      for (const multiselect of document.querySelectorAll('details.multiselect[open]')) {
        if (!multiselect.contains(event.target)) multiselect.open = false;
      }
    });
    function consoleLine(entry) {
      return entry.time + ' ' + entry.level.padStart(5) + (entry.environment ? ' [' + entry.environment + ']' : '')
        + (entry.session ? ' [' + entry.session + ']' : '') + ' ' + entry.logger + ' : ' + entry.message;
    }
    // The folder's last part, such as shop for D:/work/shop.
    const lastPart = folder => folder.replace(/[\\/]+$/, '').split(/[\\/]/).pop() || folder;
    const clientLabel = entry => entry.session ? (entry.folder ? lastPart(entry.folder) + ' · ' : '') + entry.session : '';
    // Every session seen gets a box in the Client filter, named after its folder once a line says it.
    const clientBoxes = new Map();
    function knowClient(entry) {
      if (!logClient || !entry.session) return;
      let box = clientBoxes.get(entry.session);
      if (!box) {
        const label = document.createElement('label');
        box = document.createElement('input');
        box.type = 'checkbox';
        box.value = entry.session;
        label.append(box, ' ', document.createElement('span'));
        logClient.querySelector('.panel').append(label);
        clientBoxes.set(entry.session, box);
      } else if (!entry.folder || box.dataset.folder) {
        return;
      }
      if (entry.folder) box.dataset.folder = entry.folder;
      box.dataset.label = clientLabel(entry);
      box.nextElementSibling.textContent = box.dataset.label;
      logClient.querySelector('.none')?.remove();
    }
    function wholeLine(entry) {
      return consoleLine(entry) + (entry.stackTrace ? '\n' + entry.stackTrace : '');
    }
    function readFilters() {
      filters = { text: logText.value.trim().toLowerCase(), levels: ticked(logLevel), environments: ticked(logEnvironment), clients: ticked(logClient) };
    }
    function passes(entry) {
      return (filters.text === '' || entry.search.includes(filters.text))
        && (filters.levels.length === 0 || filters.levels.includes(entry.level))
        && (filters.environments.length === 0 || filters.environments.includes(entry.environment ?? ''))
        && (filters.clients.length === 0 || filters.clients.includes(entry.session ?? ''));
    }

    // The view keeps the lines oldest first; the order only decides which of them a row in view shows.
    const viewIndex = index => oldestFirst ? index : view.length - 1 - index;
    const entryAt = index => view[viewIndex(index)];
    function cell(className, text) {
      const span = document.createElement('span');
      span.className = className;
      span.textContent = text;
      return span;
    }
    // Marks every match of the pattern in a span of the class it names; the rest stays plain text.
    function marked(text, pattern, classOf) {
      const parts = document.createDocumentFragment();
      let at = 0;
      for (const match of text.matchAll(pattern)) {
        parts.append(text.slice(at, match.index), cell(classOf(match), match[0]));
        at = match.index + match[0].length;
      }
      parts.append(text.slice(at));
      return parts;
    }
    // SQL with its keywords, quoted text, numbers and punctuation marked; names of tables and columns stay muted.
    const sqlTokens = /('(?:[^']|'')*')|("[^"]*")|(\b\d+(?:\.\d+)?\b)|(\b(?:select|from|where|and|or|not|in|is|null|join|left|right|full|inner|outer|cross|on|using|group|order|by|having|limit|offset|fetch|first|next|top|rows|only|insert|into|values|update|set|delete|merge|with|as|union|intersect|except|all|distinct|case|when|then|else|end|exists|between|like|ilike|asc|desc|returning|over|partition)\b)|([,;()*=<>!+|-]+)/gi;
    const sqlClasses = ['lm-string', 'lm-string', 'lm-number', 'lm-keyword', 'lm-punct'];
    const sql = text => marked(text, sqlTokens, match => sqlClasses[match.slice(1).findIndex(group => group !== undefined)]);
    // In the window a statement breaks before each clause, its conditions indented below; its text stays as it was.
    const clauses = /\s+((?:(?:left|right|full|inner|cross)\s+)?(?:outer\s+)?join|from|where|group\s+by|order\s+by|having|limit|offset|fetch|union(?:\s+all)?|values|set|returning)\b/gi;
    const laidOut = text => text.replace(/\s+/g, ' ').trim().replace(clauses, '\n$1').replace(/\s+(and|or)\b/gi, '\n  $1');
    // Quoted text, error codes, addresses and paths, and numbers with a unit, in any line.
    const tokens = /("[^"\n]*"|(?<!\w)'[^'\n]*'(?!\w))|(\b[A-Z]{2,5}-\d{3,5}\b|\bERROR:)|(https?:\/\/[^\s,)]+|(?<![\w.])\/[\w.\/{}-]+)|(\b\d+(?:\.\d+)? ?(?:ms|s|KB|MB|GB|bytes?|rows?|row\(s\)|characters|items?|item\(s\))\b)/g;
    const tokenClasses = ['lm-string', 'lm-error', 'lm-path', 'lm-number'];
    const tokenized = text => marked(text, tokens, match => tokenClasses[match.slice(1).findIndex(group => group !== undefined)]);
    const stateBadges = { UP: ['up', 'Reachable'], DOWN: ['down', 'Unreachable'], WAITS: ['connecting', 'Waits'], CONNECTING: ['connecting', 'Connecting'] };
    function duration(milliseconds) {
      const value = Number(milliseconds);
      return cell(value >= 10000 ? 'lm-bad' : value >= 1000 ? 'lm-slow' : '',
        value < 1000 ? value + ' ms' : (value / 1000).toFixed(1) + ' s');
    }
    // A tool call, a state of an environment or a write shows in parts from the fields it was logged with;
    // any other line shows its text with the tokens marked. In a row everything stays on one line.
    function callArguments(json) {
      try {
        return JSON.parse(json);
      } catch {
        return { arguments: json };
      }
    }
    function messageParts(entry, whole) {
      const fields = entry.fields ?? {};
      const oneLine = text => whole ? text : text.replace(/\s+/g, ' ');
      const parts = document.createDocumentFragment();
      const code = (text, formatted) => {
        const span = cell('lm-code', '');
        span.append(formatted ? formatted(oneLine(text)) : oneLine(text));
        return span;
      };
      // SQL and the answer of a failed call stand apart from the rest of the line.
      const boxed = (text, formatted) => {
        const span = code(text, formatted);
        span.classList.add('lm-box');
        return span;
      };
      const statement = text => whole ? boxed(laidOut(text), sql) : boxed(text, sql);
      switch (fields.kind) {
        case 'call':
          parts.append(cell('pill', '#' + fields.call), ' ', cell('lm-in', '→'), ' ', cell('lm-tool', fields.tool));
          for (const [name, value] of Object.entries(callArguments(fields.arguments))) {
            parts.append(' ', cell('lm-muted', name + '='), name === 'sql' ? statement(value) : code(value));
          }
          return parts;
        case 'result':
          parts.append(cell('pill', '#' + fields.call), ' ', cell('lm-ok', '← ' + fields.tool + ' ok'), ' in ',
            duration(fields.milliseconds), cell('lm-muted', ' · ' + fields.result));
          return parts;
        case 'failure':
          // A failed query names its environment again, which the line shows already.
          parts.append(cell('pill', '#' + fields.call), ' ', cell('lm-bad', '✗ ' + fields.tool + ' failed'), ' in ',
            duration(fields.milliseconds), ': ', boxed(fields.error.replace('Query on ' + entry.environment + ' failed: ', ''), tokenized));
          return parts;
        case 'state': {
          const [state, label] = stateBadges[fields.state] ?? ['connecting', fields.state];
          parts.append(cell('badge ' + state, label));
          if (fields.detail) parts.append(' ', code(fields.detail, tokenized));
          return parts;
        }
        case 'write':
          parts.append(cell('pill write', 'WRITE'), ' ');
          if (fields.method) parts.append(cell('pill', fields.method), ' ', code(fields.endpoint));
          else if (fields.sql) parts.append(cell('lm-muted', fields.rows + (fields.rows === '1' ? ' row · ' : ' rows · ')), statement(fields.sql));
          else parts.append(tokenized(entry.message));
          return parts;
        default:
          parts.append(tokenized(whole ? entry.message : entry.message.split('\n', 1)[0]));
          return parts;
      }
    }
    function rowFor(entry, index) {
      const row = document.createElement('div');
      row.className = 'log-row' + ((viewIndex(index) + dropped) % 2 === 1 ? ' stripe' : '')
        + (entry.level === 'WARN' || entry.level === 'ERROR' ? ' ' + entry.level.toLowerCase() : '')
        + (entry === selected ? ' selected' : '');
      row.style.top = index * rowHeight + 'px';
      row.dataset.index = index;
      if (rawSwitch.checked) {
        row.append(cell('raw', consoleLine(entry).split('\n', 1)[0]));
        return row;
      }
      row.append(cell('time', timeOfDay.format(new Date(entry.time))));
      const level = document.createElement('span');
      level.append(cell('level ' + entry.level.toLowerCase(), entry.level));
      row.append(level);
      if (withEnvironment) row.append(cell('environment', entry.environment ?? ''));
      if (withClient) {
        const client = cell('client', entry.folder && entry.session ? lastPart(entry.folder) + ' · ' : '');
        if (entry.session) client.append(cell('session', entry.session));
        row.append(client);
      }
      const message = cell('message', '');
      message.append(messageParts(entry, false));
      if (entry.stackTrace) message.append(cell('more', 'stack trace'));
      else if (entry.message.includes('\n')) message.append(cell('more', 'more lines'));
      row.append(message);
      return row;
    }
    let drawing = false;
    function draw() {
      drawing = false;
      rowsBox.style.height = view.length * rowHeight + 'px';
      const first = Math.max(0, Math.floor(viewport.scrollTop / rowHeight) - overscan);
      const last = Math.min(view.length, Math.ceil((viewport.scrollTop + viewport.clientHeight) / rowHeight) + overscan);
      const rows = document.createDocumentFragment();
      for (let index = first; index < last; index++) rows.append(rowFor(entryAt(index), index));
      rowsBox.replaceChildren(rows);
    }
    function redraw() {
      if (drawing) return;
      drawing = true;
      requestAnimationFrame(draw);
    }
    // The newest line in view: at the top newest first, at the bottom oldest first.
    function atNewest() {
      return oldestFirst
        ? viewport.scrollTop + viewport.clientHeight >= viewport.scrollHeight - rowHeight
        : viewport.scrollTop < rowHeight;
    }
    let unseen = 0;
    function countUnseen(added) {
      unseen = atNewest() ? 0 : unseen + added;
      newButton.hidden = unseen === 0;
      newButton.textContent = (oldestFirst ? '↓ ' : '↑ ') + unseen + (unseen === 1 ? ' new line' : ' new lines');
    }
    newButton.addEventListener('click', () => {
      showNewest();
      countUnseen(0);
    });
    viewport.addEventListener('scroll', () => {
      hidePeek();
      if (unseen > 0) countUnseen(0);
      redraw();
    });
    // Also draws the rows once a hidden tab with the log is shown.
    new ResizeObserver(redraw).observe(viewport);

    function detailRow(list, term, text, className) {
      const name = document.createElement('dt');
      name.textContent = term;
      list.append(name);
      const value = document.createElement('dd');
      if (className) value.className = className;
      value.append(text);
      list.append(value);
    }
    let peeking = null;
    function hidePeek() {
      clearTimeout(peeking);
      peek.hidden = true;
    }
    // A window with the whole line under the row pointed at, or over it when the row is low on the screen.
    function showPeek(row) {
      const entry = entryAt(Number(row.dataset.index));
      const list = document.createElement('dl');
      detailRow(list, 'Time', fullTime.format(new Date(entry.time)));
      detailRow(list, 'Level', entry.level);
      if (entry.environment) detailRow(list, 'Environment', entry.environment);
      if (entry.fields?.client) detailRow(list, 'Client', entry.fields.client);
      if (entry.folder) detailRow(list, 'Folder', entry.folder);
      if (entry.session) detailRow(list, 'Session', entry.session);
      detailRow(list, 'Class', entry.logger);
      detailRow(list, 'Message', messageParts(entry, true), 'message');
      const hint = document.createElement('p');
      hint.className = 'hint';
      hint.textContent = entry.stackTrace ? 'Click to show it with its stack trace below the list.' : 'Click to keep it below the list.';
      peek.replaceChildren(list, hint);
      peek.hidden = false;
      const place = row.getBoundingClientRect();
      const message = row.querySelector('.message') ?? row;
      peek.style.left = Math.max(8, Math.min(message.getBoundingClientRect().left, innerWidth - peek.offsetWidth - 8)) + 'px';
      const below = place.bottom + 4;
      peek.style.top = (below + peek.offsetHeight <= innerHeight - 8 ? below : Math.max(8, place.top - 4 - peek.offsetHeight)) + 'px';
    }
    rowsBox.addEventListener('mouseover', event => {
      const row = event.target.closest('.log-row');
      if (!row) return;
      clearTimeout(peeking);
      peeking = setTimeout(() => showPeek(row), 150);
    });
    rowsBox.addEventListener('mouseleave', hidePeek);

    function showOrder() {
      log.classList.toggle('oldest-first', oldestFirst);
      log.querySelector('[aria-sort]').setAttribute('aria-sort', oldestFirst ? 'ascending' : 'descending');
      log.querySelector('button.log-sort').title = oldestFirst ? 'Oldest first' : 'Newest first';
    }
    function showNewest() {
      rowsBox.style.height = view.length * rowHeight + 'px';
      viewport.scrollTop = oldestFirst ? viewport.scrollHeight : 0;
    }
    function refilter() {
      readFilters();
      view = entries.filter(passes);
      dropped = 0;
      showNewest();
      countUnseen(0);
      redraw();
    }
    for (const control of [logText, logLevel, logEnvironment, logClient]) control?.addEventListener('input', refilter);
    log.querySelector('button.log-sort').addEventListener('click', () => {
      oldestFirst = !oldestFirst;
      localStorage.setItem('mcp-hub.log-oldest-first', oldestFirst);
      showOrder();
      showNewest();
      countUnseen(0);
      redraw();
    });
    function showRaw() {
      log.classList.toggle('raw', rawSwitch.checked);
      redraw();
    }
    rawSwitch.addEventListener('change', () => {
      localStorage.setItem('mcp-hub.log-raw', rawSwitch.checked);
      showRaw();
    });
    rowsBox.addEventListener('click', event => {
      const row = event.target.closest('.log-row');
      if (!row) return;
      const entry = entryAt(Number(row.dataset.index));
      selected = entry === selected ? null : entry;
      detail.hidden = selected === null;
      detail.textContent = selected ? wholeLine(selected) : '';
      redraw();
      // The detail is below a list nearly as high as the window, so the page goes to it and marks it.
      if (selected) {
        detail.scrollIntoView({ behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth', block: 'nearest' });
        detail.classList.remove('flash');
        void detail.offsetWidth;
        detail.classList.add('flash');
      }
    });
    if (navigator.clipboard) {
      copyButton.hidden = false;
      copyButton.addEventListener('click', () => {
        const lines = oldestFirst ? view : [...view].reverse();
        copyConfirmed(copyButton, lines.map(wholeLine).join('\n'), 'Copied ' + lines.length + (lines.length === 1 ? ' line' : ' lines'));
      });
    }
    readFilters();
    showOrder();
    showRaw();

    // The stream starts with every line the hub keeps and then brings each new one; the lines are taken
    // in batches, at most ten times a second. Rows the reader scrolled to stay where they are, and a reader
    // at the newest line goes on seeing the newest. The oldest lines go once there are more than the hub keeps.
    // The page's own updates bring the rest of the page.
    function keepLogUpdated() {
      keepUpdated(() => {});
      const limit = Number(log.dataset.lines);
      const empty = document.getElementById('log-empty');
      const counter = document.getElementById('log-count');
      let arrived = [];
      let waiting = null;
      let lastSequence = 0;
      function take() {
        waiting = null;
        const followed = atNewest();
        let added = 0;
        for (const entry of arrived) {
          if (entry.sequence <= lastSequence) continue;
          lastSequence = entry.sequence;
          // The folder and the client are searched too, though the console line leaves them out.
          entry.search = [wholeLine(entry), entry.folder, entry.fields?.client].filter(Boolean).join(' ').toLowerCase();
          knowClient(entry);
          entries.push(entry);
          if (passes(entry)) {
            view.push(entry);
            added++;
          }
        }
        arrived = [];
        let removed = 0;
        if (entries.length > limit) {
          entries = entries.slice(entries.length - limit);
          while (removed < view.length && view[removed].sequence < entries[0].sequence) removed++;
          view = view.slice(removed);
          dropped += removed;
        }
        log.hidden = entries.length === 0;
        empty.hidden = entries.length > 0;
        if (counter) counter.textContent = entries.length + (entries.length === 1 ? ' line' : ' lines');
        rowsBox.style.height = view.length * rowHeight + 'px';
        if (followed) {
          showNewest();
          if (added > 0) hidePeek();
        } else if (oldestFirst) viewport.scrollTop -= removed * rowHeight;
        else viewport.scrollTop += added * rowHeight;
        countUnseen(followed ? 0 : added);
        redraw();
      }
      new EventSource(new URL(log.dataset.stream, location.href)).addEventListener('lines', event => {
        for (const entry of JSON.parse(event.data)) arrived.push(entry);
        waiting ??= setTimeout(take, 100);
      });
    }
"""
