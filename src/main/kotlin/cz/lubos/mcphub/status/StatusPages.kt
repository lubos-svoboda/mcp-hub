package cz.lubos.mcphub.status

// What the status page and the detail page of an environment share, so that they look alike.

internal const val STATUS_PAGE_STYLE = """
    body { font: 14px/1.5 system-ui, sans-serif; margin: 2rem; color: #1b1b1b; }
    h1 { font-size: 1.2rem; margin: 0 0 1rem; }
    table { border-collapse: collapse; width: 100%; }
    th, td { text-align: left; padding: .4rem .6rem; border-bottom: 1px solid #e3e3e3; vertical-align: top; }
    th { font-weight: 600; color: #555; }
    .state { font-weight: 600; }
    tr.up .state, .state.up { color: #197d3a; }
    tr.down .state, .state.down { color: #b3261e; }
    tr.connecting .state, .state.connecting { color: #8a6d00; }
    .note { color: #6b6b6b; font-size: .85em; }
    .note.error { color: #b3261e; }
    .note.warning { color: #8a6d00; }
    header { display: flex; align-items: center; gap: 1rem; margin: 0 0 1rem; }
    header h1 { margin: 0; }
    .probe { color: #6b6b6b; display: flex; align-items: center; gap: .4rem; }
    .version { color: #6b6b6b; font-size: .9em; margin-left: auto; }
    .version a { color: inherit; }
    .spinner { width: .9em; height: .9em; border: 2px solid #c9c9c9; border-top-color: #555;
      border-radius: 50%; animation: spin .8s linear infinite; }
    @keyframes spin { to { transform: rotate(360deg); } }
    @property --elapsed { syntax: '<percentage>'; inherits: false; initial-value: 0%; }
    .countdown { width: .9em; height: .9em; border-radius: 50%;
      background: conic-gradient(#555 var(--elapsed), #d6d6d6 0); animation: countdown linear forwards; }
    @keyframes countdown { to { --elapsed: 100%; } }
    @media (prefers-reduced-motion: reduce) { .spinner { animation-duration: 3s; } }
    h2 { font-size: 1rem; margin: 2rem 0 .5rem; }
    .banner { display: flex; align-items: center; gap: .6rem; margin: 0 0 1rem; padding: .6rem .8rem;
      border: 1px solid #e6c65c; border-radius: 6px; background: #fff8dc; }
    .banner .button, .banner form { margin-left: auto; }
    .banner.refused { border-color: #e0a19c; background: #fdecea; }
    button.small { display: block; margin-top: .25rem; padding: 0 .45rem; font-size: .8em; font-weight: normal; }
    tr.signed_in .state { color: #197d3a; }
    tr.sign_in_required .state { color: #b3261e; }
    tr.signed_out .state { color: #8a6d00; }
    form { margin: 0; }
    .button, button { font: inherit; padding: .2rem .7rem; border: 1px solid #b9b9b9; border-radius: 4px;
      background: #f4f4f4; color: inherit; text-decoration: none; cursor: pointer; }
    a.environment { color: inherit; font-weight: 600; }
    a.back { color: #6b6b6b; text-decoration: none; }
    dl.facts { display: grid; grid-template-columns: max-content 1fr; gap: .2rem 1rem; margin: 0 0 1.5rem; }
    dl.facts dt { color: #555; }
    dl.facts dd { margin: 0; }
    details.tool { border-bottom: 1px solid #e3e3e3; padding: .4rem .6rem; }
    details.tool summary { display: flex; gap: .8rem; align-items: baseline; cursor: pointer; }
    details.tool summary code { min-width: 16rem; }
    details.tool .summary { color: #6b6b6b; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; flex: 1; }
    details.tool[open] .summary { display: none; }
    details.tool .text { margin: .5rem 0; white-space: pre-line; }
    details.tool.unavailable summary code { color: #9a9a9a; }
    .mode { font-size: .8em; padding: 0 .45rem; border-radius: 4px; background: #eeeeee; color: #555; }
    .mode.write { background: #fff1d6; color: #7a5300; }
    @media (prefers-color-scheme: dark) {
      body { background: #16171a; color: #e7e7e7; }
      th, td, details.tool { border-bottom-color: #2e3033; }
      th, .note, dl.facts dt, details.tool .summary { color: #a0a0a0; }
      tr.up .state, .state.up { color: #62c37d; }
      tr.down .state, .state.down { color: #ef7a72; }
      tr.connecting .state, .state.connecting { color: #d9b03a; }
      tr.signed_in .state { color: #62c37d; }
      tr.sign_in_required .state { color: #ef7a72; }
      tr.signed_out .state { color: #d9b03a; }
      .button, button { background: #26282c; border-color: #3a3d42; }
      .countdown { background: conic-gradient(#bbb var(--elapsed), #3a3d42 0); }
      .banner { background: #2f2a17; border-color: #6b5a1e; }
      .banner.refused { background: #3a1d1b; border-color: #7a3530; }
      .note.error { color: #ef7a72; }
      .note.warning { color: #d9b03a; }
      .spinner { border-color: #3a3d42; border-top-color: #bbb; }
      .mode { background: #2a2c30; color: #b5b5b5; }
      .mode.write { background: #3a2f17; color: #e0b75a; }
      details.tool.unavailable summary code { color: #6f6f6f; }
    }
"""

/**
 * The server knows neither the reader's language nor time zone; the browser does. A time reads as how
 * long ago or how soon it is, with the exact moment shown on hover.
 */
internal const val RELATIVE_TIME_SCRIPT = """
    const relative = new Intl.RelativeTimeFormat(undefined, { numeric: 'auto' });
    const units = [['day', 86400], ['hour', 3600], ['minute', 60], ['second', 1]];
    for (const element of document.querySelectorAll('time.exact[datetime]')) {
      element.textContent = new Date(element.dateTime).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
    }
    for (const element of document.querySelectorAll('time[datetime]:not(.exact)')) {
      const moment = new Date(element.dateTime);
      const seconds = Math.round((moment.getTime() - Date.now()) / 1000);
      const [unit, size] = units.find(([, length]) => Math.abs(seconds) >= length) ?? units[units.length - 1];
      element.textContent = relative.format(Math.round(seconds / size), unit);
      element.title = moment.toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'medium' });
    }
"""

/** Readable without script as ISO-8601; the script on the page rewrites it in the reader's own format. */
internal fun time(instant: String?) =
    instant?.let { """<time datetime="${escape(it)}">${escape(it)}</time>""" } ?: "—"

internal fun escape(value: String) = value
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
