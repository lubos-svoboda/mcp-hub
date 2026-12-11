package cz.lubos.mcphub.logging

import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.AppenderBase

/** The key-value pair of a log line that says what it is about; see [LogEntry.fields]. */
const val KIND = "kind"

/** The [KIND] of a line that records a change made in an environment. */
const val WRITE = "write"

/** Hands every line of the log to [RecentLog], next to the console, which keeps writing every line as before. */
class RecentLogAppender @JvmOverloads constructor(
    private val recentLog: RecentLog = RecentLog.shared,
) : AppenderBase<ILoggingEvent>() {

    override fun append(event: ILoggingEvent) {
        recentLog.add(
            time = event.instant,
            level = event.level.toString(),
            logger = event.loggerName.substringAfterLast('.'),
            environment = environmentOf(event),
            message = event.formattedMessage,
            stackTrace = event.throwableProxy?.let { ThrowableProxyUtil.asString(it).take(MAX_STACK_TRACE_CHARACTERS) },
            fields = event.keyValuePairs.orEmpty().associate { it.key to it.value.toString() },
            session = event.mdcPropertyMap[SESSION_MDC_KEY],
            folder = event.mdcPropertyMap[FOLDER_MDC_KEY],
        )
    }

    /**
     * A tool call and the probe tag their lines in the MDC. The connection pool logs on threads of its own,
     * but every line of it starts with the pool's name, and the hub names each pool after its environment.
     */
    private fun environmentOf(event: ILoggingEvent): String? =
        event.mdcPropertyMap[ENVIRONMENT_MDC_KEY] ?: poolName(event)

    private fun poolName(event: ILoggingEvent): String? =
        if (event.loggerName.startsWith(POOL_LOGGERS) && event.message.startsWith(POOL_LINE_START)) {
            event.argumentArray?.firstOrNull() as? String
        } else {
            null
        }

    private companion object {
        const val POOL_LINE_START = "{} - "

        /** A trace this long already shows where it failed; the rest would only fill the memory. */
        const val MAX_STACK_TRACE_CHARACTERS = 16_000
    }
}
