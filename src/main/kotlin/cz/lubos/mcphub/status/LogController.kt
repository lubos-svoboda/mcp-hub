package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.logging.RecentLog
import cz.lubos.mcphub.target.ConnectionProbe
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** The latest lines of the whole log, for a look at what the hub did without opening its console. */
@RestController
class LogController(
    private val environmentStatusReporter: EnvironmentStatusReporter,
    private val connectionProbe: ConnectionProbe,
    private val recentLog: RecentLog,
    private val hubProperties: HubProperties,
) {

    /** With [after], only the lines logged after the one with that sequence, as the page asks on every update. */
    @GetMapping(LOG_PATH, produces = [MediaType.TEXT_HTML_VALUE])
    fun logPage(@RequestParam(required = false) after: Long? = null): String {
        val environments = environmentStatusReporter.report()
        val reloadSeconds = reloadSeconds(connectionProbe)
        val environmentNames = environments.map(EnvironmentView::name).sorted()
        val entries = recentLog.all().after(after)
        return """
            <!doctype html>
            <html lang="en">
            <head>
              ${pageHead("Log – MCP Hub", overallState(environments.map(EnvironmentView::state)), reloadSeconds)}
            </head>
            <body>
              <header>
                <a class="button" href="/status">$ARROW_LEFT_ICON Status</a>
                <h1>Log</h1>
                $OFFLINE_NOTICE
              </header>
              <p class="lead" id="log-lead" data-live data-reload-seconds="$reloadSeconds">The hub keeps the latest ${hubProperties.log.lines} lines since it started. Every line, older ones included, is in its console output, for a container in <code>docker logs</code>.</p>
              <div class="toolbar">
                ${multiselect("log-level", "Level", LEVELS)}
                ${multiselect("log-environment", "Environment", environmentNames)}
                $LOG_RAW_SWITCH
                <input type="search" id="log-filter" placeholder="Filter the log" aria-label="Filter the log">
              </div>
              ${wholeLog(entries, hubProperties.log.lines)}
              $LOG_RAW_VIEW
              <script>$RELATIVE_TIME_SCRIPT $LIVE_UPDATE_SCRIPT $LOG_SCRIPT keepLogUpdated();</script>
            </body>
            </html>
        """.trimIndent()
    }

    /** A filter of several values at once; with none ticked it lets every line through. */
    private fun multiselect(id: String, label: String, values: List<String>): String {
        val options = values.joinToString("") { """<label><input type="checkbox" value="${escape(it)}"> ${escape(it)}</label>""" }
        return """<details class="multiselect" id="$id"><summary class="button">$label: <span class="choice">All</span> $CHEVRON_DOWN_ICON</summary><div class="panel">$options</div></details>"""
    }

    private companion object {
        val LEVELS = listOf("ERROR", "WARN", "INFO", "DEBUG", "TRACE")
    }
}
