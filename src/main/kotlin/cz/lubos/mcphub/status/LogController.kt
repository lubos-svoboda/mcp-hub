package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.logging.RecentLog
import cz.lubos.mcphub.target.ConnectionProbe
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/** The latest lines of the whole log, for a look at what the hub did without opening its console. */
@RestController
class LogController(
    private val environmentStatusReporter: EnvironmentStatusReporter,
    private val connectionProbe: ConnectionProbe,
    private val recentLog: RecentLog,
    private val hubProperties: HubProperties,
) {

    @GetMapping(LOG_PATH, produces = [MediaType.TEXT_HTML_VALUE])
    fun logPage(): String {
        val environments = environmentStatusReporter.report()
        val reloadSeconds = reloadSeconds(connectionProbe)
        val environmentNames = (environments.map { it.name } + environmentStatusReporter.unavailableEnvironments().map { it.name }).sorted()
        return """
            <!doctype html>
            <html lang="en">
            <head>
              ${pageHead(pageTitle("Log", hubProperties), overallState(environments.map(EnvironmentView::state)), reloadSeconds)}
            </head>
            <body class="wide">
              <header>
                <a class="button" href="/status">$ARROW_LEFT_ICON Status</a>
                <h1>Log</h1>
                $OFFLINE_NOTICE
              </header>
              <p class="lead" id="log-lead" data-live data-reload-seconds="$reloadSeconds">The hub keeps the latest ${hubProperties.log.lines} lines since it started; a click on one shows it whole. Every line, older ones included, is in its console output, for a container in <code>docker logs</code>.</p>
              <div class="toolbar">
                ${multiselect("log-level", "Level", LEVELS)}
                ${multiselect("log-environment", "Environment", environmentNames)}
                ${multiselect("log-client", "Client", emptyList(), "No MCP session has called a tool yet.")}
                $LOG_RAW_SWITCH
                $LOG_COPY_BUTTON
                <input type="search" id="log-filter" placeholder="Filter the log" aria-label="Filter the log">
              </div>
              ${wholeLog(hubProperties.log.lines, recentLog.count(environment = null))}
              <script>$RELATIVE_TIME_SCRIPT $LIVE_UPDATE_SCRIPT $COPY_SCRIPT $LOG_SCRIPT keepLogUpdated();</script>
            </body>
            </html>
        """.trimIndent()
    }

    /**
     * A filter of several values at once; with none ticked it lets every line through. The script adds the clients
     * as their sessions show up; until then [emptyText] says why there is nothing to tick.
     */
    private fun multiselect(id: String, label: String, values: List<String>, emptyText: String? = null): String {
        val options = values.joinToString("") { """<label><input type="checkbox" value="${escape(it)}"> ${escape(it)}</label>""" } +
            (emptyText?.let { """<p class="none">${escape(it)}</p>""" } ?: "")
        return """<details class="multiselect" id="$id"><summary class="button">$label: <span class="choice">All</span> $CHEVRON_DOWN_ICON</summary><div class="panel">$options</div></details>"""
    }

    private companion object {
        val LEVELS = listOf("ERROR", "WARN", "INFO", "DEBUG", "TRACE")
    }
}
