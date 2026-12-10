package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.entra.EntraAccountState
import cz.lubos.mcphub.logging.LogEntry
import cz.lubos.mcphub.target.ConnectionProbe
import cz.lubos.mcphub.target.ConnectionState
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID

// What the status page and the detail page of an environment share, so that they look alike.

/** While a check runs the outcome is seconds away, so the pages update quickly until it is known. */
private const val RELOAD_SECONDS_WHILE_CHECKING = 2
private const val RELOAD_SECONDS = 10

/**
 * Differs after every restart of the hub, so an open page sees that the hub may now run another version
 * or configuration and loads itself again whole, its script and style included.
 */
private val RUN_ID = UUID.randomUUID().toString()

internal fun reloadSeconds(connectionProbe: ConnectionProbe) =
    if (connectionProbe.isProbing) RELOAD_SECONDS_WHILE_CHECKING else RELOAD_SECONDS

internal fun environmentPath(environmentName: String) =
    "/status/environment/${URLEncoder.encode(environmentName, StandardCharsets.UTF_8)}"

internal fun checkPath(environmentName: String) =
    "/status/check/${URLEncoder.encode(environmentName, StandardCharsets.UTF_8)}"

internal const val LOG_PATH = "/status/log"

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
)

internal fun typeLabel(type: EnvironmentType) = when (type) {
    EnvironmentType.ORACLE -> "Oracle"
    EnvironmentType.POSTGRESQL -> "PostgreSQL"
    EnvironmentType.MSSQL -> "Microsoft SQL Server"
    EnvironmentType.GRAFANA -> "Grafana"
    EnvironmentType.HARBOR -> "Harbor"
    EnvironmentType.ARTIFACTORY -> "JFrog Artifactory"
    EnvironmentType.JIRA -> "Jira"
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
internal val COLLAPSE_ALL_ICON = icon("""<path d="M7 4l5 5l5 -5"/><path d="M7 20l5 -5l5 5"/>""")
internal val EXPAND_ALL_ICON = icon("""<path d="M7 9l5 -5l5 5"/><path d="M7 15l5 5l5 -5"/>""")
internal val COPY_ICON = icon(
    """<path d="M7 9.667a2.667 2.667 0 0 1 2.667 -2.667h8.666a2.667 2.667 0 0 1 2.667 2.667v8.666a2.667 2.667 0 0 1 -2.667 2.667h-8.666a2.667 2.667 0 0 1 -2.667 -2.667l0 -8.666"/>""" +
        """<path d="M4.012 16.737a2.005 2.005 0 0 1 -1.012 -1.737v-10c0 -1.1 .9 -2 2 -2h10c.75 0 1.158 .385 1.5 1"/>""",
)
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
    .pill.write { background: var(--write-bg); color: var(--write); }
    .toolbar { display: flex; align-items: center; flex-wrap: wrap; gap: .6rem; margin: 1.5rem 0 .6rem; }
    .toolbar h2 { margin: 0; }
    .toolbar input[type=search] { margin-left: auto; }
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
    details.kind > summary .chevron { margin-left: auto; transition: transform .15s; }
    details.kind:not([open]) > summary .chevron { transform: rotate(-90deg); }
    .kind-name { font-weight: 600; }
    table { border-collapse: collapse; width: 100%; }
    th, td { text-align: left; padding: .45rem .8rem; border-top: 1px solid var(--border); vertical-align: middle; }
    th { font-weight: 600; color: var(--muted); font-size: .85em; }
    th button.sort { all: unset; cursor: pointer; display: inline-flex; align-items: center; gap: .25rem; }
    th button.sort:focus-visible { outline: 2px solid var(--link); }
    th[aria-sort=ascending], th[aria-sort=descending] { color: var(--text); }
    th[aria-sort=ascending] .order.descending, th[aria-sort=descending] .order.ascending { display: none; }
    .order { display: inline-flex; }
    tr.environment[data-href] { cursor: pointer; }
    tr.environment:hover td { background: var(--hover); }
    a.environment { font-weight: 600; text-decoration: none; }
    a.environment:hover { text-decoration: underline; }
    .description { color: var(--muted); font-size: .85em; }
    td.state { white-space: nowrap; }
    td.state form { display: inline-block; vertical-align: middle; margin-left: .3rem; }
    td.go { color: var(--muted); }
    table.environments { table-layout: fixed; }
    table.environments col.state { width: 8.5rem; }
    table.environments col.since { width: 8rem; }
    table.environments col.access { width: 9.5rem; }
    table.environments col.go { width: 2rem; }
    table.environments td:first-child { overflow-wrap: anywhere; }
    table.environments .note.error { display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; }
    @media (max-width: 48rem) {
      table.environments col.since, table.environments col.access,
      table.environments tr > :nth-child(3), table.environments tr > :nth-child(4) { display: none; }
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
    details.multiselect { position: relative; }
    details.multiselect > summary { list-style: none; }
    details.multiselect > summary::-webkit-details-marker { display: none; }
    details.multiselect .choice { display: inline-block; max-width: 16rem; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    details.multiselect .panel { position: absolute; left: 0; top: calc(100% + .3rem); z-index: 1; min-width: 100%;
      max-height: 20rem; overflow: auto; padding: .4rem .7rem; border: 1px solid var(--border); border-radius: 8px;
      background: var(--page); box-shadow: 0 6px 20px rgb(0 0 0 / .18); }
    details.multiselect label { display: flex; align-items: center; gap: .4rem; padding: .15rem 0; white-space: nowrap; cursor: pointer; }
    table.log { font-size: .9em; }
    table.log td { vertical-align: top; padding: .25rem .6rem; }
    table.log td.time, table.log td.environment, table.log td.logger { color: var(--muted); }
    /* Every column but the message is as narrow as its content, so the message gets the rest. */
    table.log th:not(:last-child), table.log td:not(.message) { width: 1%; white-space: nowrap; }
    table.log td.message { overflow-wrap: anywhere; white-space: pre-wrap; }
    /* A long class name such as Spring's inner classes would widen its column; the whole one is on hover. */
    table.log td.logger span { display: block; max-width: 20ch; overflow: hidden; text-overflow: ellipsis; }
    label.switch { display: inline-flex; align-items: center; gap: .35rem; color: var(--muted); cursor: pointer; }
    pre.log-raw { margin: 0; padding: .6rem .8rem; border-radius: 8px; background: var(--surface);
      font: 12px/1.5 ui-monospace, SFMono-Regular, Consolas, monospace; white-space: pre-wrap; overflow-wrap: anywhere; }
    body.raw-log table.log, body:not(.raw-log) pre.log-raw { display: none; }
    .level { font-size: .8em; padding: 0 .45rem; border-radius: 4px; background: var(--surface); color: var(--muted); }
    .level.warn { background: var(--wait-bg); color: var(--wait); }
    .level.error { background: var(--down-bg); color: var(--down); }
    details.trace summary { cursor: pointer; }
    details.trace pre { margin: .4rem 0 0; font-size: .85em; white-space: pre-wrap; overflow-wrap: anywhere; color: var(--muted); }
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
    const dateAndTime = new Intl.DateTimeFormat(undefined, {
      year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit' });
    const units = [['day', 86400], ['hour', 3600], ['minute', 60], ['second', 1]];
    function showTimes(root) {
      for (const element of root.querySelectorAll('time.exact[datetime]')) {
        element.textContent = new Date(element.dateTime).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
      }
      for (const element of root.querySelectorAll('time.moment[datetime]')) {
        element.textContent = dateAndTime.format(new Date(element.dateTime));
      }
      for (const element of root.querySelectorAll('time[datetime]:not(.exact):not(.moment)')) {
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
 * Fetches the page again and swaps in only its parts marked data-live, so a filter, a sort or a folded
 * section the reader set stays as it is. The interval is the one the server asks for in data-reload-seconds.
 * After a restart of the hub the page loads again whole; a page whose environment is gone goes to the overview.
 * While the hub does not answer, the page says since when and dims what it shows, as it may be out of date.
 * A page that asks for only what is new gives the address to fetch, and for each part it merges itself, how.
 */
internal const val LIVE_UPDATE_SCRIPT = """
    function keepUpdated(afterUpdate, address = () => location.href, merge = {}) {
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
            if (merge[part.id]) {
              merge[part.id](part, replacement);
              continue;
            }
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

/** Every line of the log, newest first, each naming its environment when it has one. */
internal fun wholeLog(entries: List<LogEntry>, lines: Int) =
    logTable(entries, lines, withEnvironment = true, "Nothing has been logged since the hub started.")

/** The lines of one environment, newest first; the page already says which environment it is. */
internal fun environmentLog(entries: List<LogEntry>, lines: Int) =
    logTable(entries, lines, withEnvironment = false, "Nothing has been logged for this environment since the hub started.")

/**
 * An update of the page brings only the lines after the newest one shown; the script adds them to #log-rows
 * and keeps at most [lines], as many as the hub does.
 */
private fun logTable(entries: List<LogEntry>, lines: Int, withEnvironment: Boolean, emptyText: String) = """
    <p class="note" id="log-empty"${if (entries.isEmpty()) "" else " hidden"}>$emptyText</p>
    <table class="log" id="log-table"${if (entries.isEmpty()) " hidden" else ""}>
      <thead><tr>$LOG_TIME_HEADER<th>Level</th>${if (withEnvironment) "<th>Environment</th>" else ""}<th>Class</th><th>Message</th></tr></thead>
      <tbody id="log-rows" data-live data-lines="$lines">${logRows(entries, withEnvironment)}</tbody>
    </table>
""".trimIndent()

/** With [after], only the lines logged after the one with that sequence, as a page asks for on every update. */
internal fun List<LogEntry>.after(after: Long?): List<LogEntry> = if (after == null) this else takeWhile { it.sequence > after }

/** Newest first as the server sends it; a click turns the order, which the script keeps across updates. */
private val LOG_TIME_HEADER = """<th aria-sort="descending"><button type="button" class="sort log-sort" title="Newest first">Time """ +
    """<span class="order descending">$ARROW_DOWN_ICON</span><span class="order ascending">$ARROW_UP_ICON</span></button></th>"""

/** Each row carries its sequence, so the page can ask for the lines after the newest one it has. */
private fun logRows(entries: List<LogEntry>, withEnvironment: Boolean) = entries.joinToString("\n") { entry ->
    val level = entry.level.lowercase()
    val environmentCell = if (withEnvironment) """<td class="environment">${entry.environment?.let(::escape) ?: ""}</td>""" else ""
    """<tr class="entry" data-sequence="${entry.sequence}" data-level="${escape(entry.level)}" data-environment="${escape(entry.environment ?: "")}">""" +
        """<td class="time"><time class="moment" datetime="${entry.time}">${entry.time}</time></td>""" +
        """<td><span class="level $level">${escape(entry.level)}</span></td>$environmentCell""" +
        """<td class="logger"><span title="${escape(entry.logger)}">${escape(entry.logger)}</span></td><td class="message">${logMessage(entry)}</td></tr>"""
}

/** The switch between the table and the lines as the console writes them, and the place for those lines. */
internal const val LOG_RAW_SWITCH = """<label class="switch"><input type="checkbox" id="log-raw-switch"> Raw</label>"""
internal const val LOG_RAW_VIEW = """<pre class="log-raw" id="log-raw"></pre>"""

/** A stack trace stays folded under the message; its id lets the page keep it open across updates. */
private fun logMessage(entry: LogEntry): String =
    entry.stackTrace?.let { trace ->
        """<details class="trace" id="trace-${entry.sequence}"><summary>${escape(entry.message)}</summary><pre>${escape(trace)}</pre></details>"""
    } ?: escape(entry.message)

/**
 * Filters the lines of the log by text, and on the whole log by the levels and environments ticked, again
 * after every update. A stack trace the reader opened stays open, although the update replaces its element. The raw
 * view writes the lines the filters leave as the console does, each stack trace whole, ready to copy;
 * the browser remembers whether it is on.
 */
internal const val LOG_SCRIPT = """
    const logText = document.getElementById('log-filter');
    const logLevel = document.getElementById('log-level');
    const logEnvironment = document.getElementById('log-environment');
    const rawSwitch = document.getElementById('log-raw-switch');
    const rawView = document.getElementById('log-raw');
    function ticked(multiselect) {
      if (!multiselect) return [];
      const values = [...multiselect.querySelectorAll('input:checked')].map(box => box.value);
      multiselect.querySelector('.choice').textContent = values.length === 0 ? 'All' : values.join(', ');
      return values;
    }
    document.addEventListener('click', event => {
      for (const multiselect of document.querySelectorAll('details.multiselect[open]')) {
        if (!multiselect.contains(event.target)) multiselect.open = false;
      }
    });
    let oldestFirst = localStorage.getItem('mcp-hub.log-oldest-first') === 'true';
    document.addEventListener('click', event => {
      if (!event.target.closest('button.log-sort')) return;
      oldestFirst = !oldestFirst;
      localStorage.setItem('mcp-hub.log-oldest-first', oldestFirst);
      arrangeLog();
    });
    function orderLog() {
      for (const table of document.querySelectorAll('table.log')) {
        table.querySelector('th[aria-sort]').setAttribute('aria-sort', oldestFirst ? 'ascending' : 'descending');
        table.querySelector('button.log-sort').title = oldestFirst ? 'Oldest first' : 'Newest first';
        const body = table.tBodies[0];
        const rows = [...body.rows];
        const ordered = [...rows].sort((a, b) => (a.dataset.sequence - b.dataset.sequence) * (oldestFirst ? 1 : -1));
        if (ordered.some((row, index) => row !== rows[index])) body.append(...ordered);
      }
    }
    rawSwitch.checked = localStorage.getItem('mcp-hub.log-raw') === 'true';
    rawSwitch.addEventListener('change', () => {
      localStorage.setItem('mcp-hub.log-raw', rawSwitch.checked);
      arrangeLog();
    });
    function rawLine(row) {
      const message = row.querySelector('td.message');
      const trace = message.querySelector('pre')?.textContent;
      const environment = row.dataset.environment ? ' [' + row.dataset.environment + ']' : '';
      return row.querySelector('time').dateTime + ' ' + row.dataset.level.padStart(5) + environment + ' '
        + row.querySelector('td.logger').textContent + ' : '
        + (message.querySelector('summary') ?? message).textContent + (trace ? '\n' + trace : '');
    }
    const openTraces = new Set();
    document.addEventListener('toggle', event => {
      if (!event.target.matches('details.trace')) return;
      if (event.target.open) openTraces.add(event.target.id); else openTraces.delete(event.target.id);
    }, true);
    function arrangeLog() {
      orderLog();
      const text = logText.value.trim().toLowerCase();
      const levels = ticked(logLevel);
      const environments = ticked(logEnvironment);
      for (const row of document.querySelectorAll('tr.entry')) {
        row.hidden = (text !== '' && !row.textContent.toLowerCase().includes(text))
          || (levels.length > 0 && !levels.includes(row.dataset.level))
          || (environments.length > 0 && !environments.includes(row.dataset.environment));
      }
      for (const id of openTraces) {
        const trace = document.getElementById(id);
        if (trace) trace.open = true;
      }
      document.body.classList.toggle('raw-log', rawSwitch.checked);
      if (rawSwitch.checked) {
        const lines = [...document.querySelectorAll('tr.entry')].filter(row => !row.hidden).map(rawLine).join('\n');
        if (rawView.textContent !== lines) rawView.textContent = lines;
      }
    }
    for (const control of [logText, logLevel, logEnvironment]) control?.addEventListener('input', arrangeLog);
    arrangeLog();

    // Asks only for the lines after the newest one shown, as the whole log would be megabytes every few
    // seconds, and drops the oldest ones the hub dropped too; arrangeLog then puts the new ones in order.
    function keepLogUpdated() {
      const newestFirst = rows => [...rows.children].sort((a, b) => b.dataset.sequence - a.dataset.sequence);
      keepUpdated(arrangeLog, () => {
        const address = new URL(location.href);
        address.searchParams.set('after', newestFirst(document.getElementById('log-rows'))[0]?.dataset.sequence ?? '0');
        return address;
      }, {
        'log-rows': (rows, fresh) => {
          rows.prepend(...fresh.children);
          for (const row of newestFirst(rows).slice(Number(rows.dataset.lines))) row.remove();
          const count = rows.children.length;
          document.getElementById('log-table').hidden = count === 0;
          document.getElementById('log-empty').hidden = count > 0;
          const counter = document.getElementById('log-count');
          if (counter) counter.textContent = count + (count === 1 ? ' line' : ' lines');
        },
      });
    }
"""
