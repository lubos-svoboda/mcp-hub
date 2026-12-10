package cz.lubos.mcphub.logging

import cz.lubos.mcphub.config.LogProperties
import java.time.Instant

/** One line of the log as the status pages show it. */
data class LogEntry(
    /** One higher for every line, so a page can tell the same line apart across its updates. */
    val sequence: Long,
    val time: Instant,
    val level: String,
    /** The logger's class without its package. */
    val logger: String,
    val environment: String?,
    val message: String,
    val stackTrace: String?,
)

/**
 * The latest lines of the log, kept in memory for the status pages: the whole log in one buffer, and the
 * lines of each environment in one of their own. Only lines since the hub started; the container's log
 * keeps everything.
 *
 * A buffer is made for every environment name a line is tagged with, also for a name a tool call gave that
 * is not configured. Each stays within its size, and only clients of the hub can make one.
 */
class RecentLog(properties: LogProperties) {

    private var lines = properties.lines
    private var environmentLines = properties.environmentLines
    private val all = ArrayDeque<LogEntry>()
    private val byEnvironment = HashMap<String, ArrayDeque<LogEntry>>()
    private var lastSequence = 0L

    @Synchronized
    fun add(time: Instant, level: String, logger: String, environment: String?, message: String, stackTrace: String?) {
        val entry = LogEntry(++lastSequence, time, level, logger, environment, message, stackTrace)
        all.addKept(entry, lines)
        environment?.let { byEnvironment.getOrPut(it) { ArrayDeque() }.addKept(entry, environmentLines) }
    }

    /** Takes the sizes from the configuration, which is read only after the first lines are logged. */
    @Synchronized
    fun resize(properties: LogProperties) {
        require(properties.lines > 0 && properties.environmentLines > 0) {
            "mcp-hub.log.lines and mcp-hub.log.environment-lines must be at least 1."
        }
        lines = properties.lines
        environmentLines = properties.environmentLines
        all.trimTo(lines)
        byEnvironment.values.forEach { it.trimTo(environmentLines) }
    }

    /** Newest first. */
    @Synchronized
    fun all(): List<LogEntry> = all.reversed()

    /** Newest first; empty when nothing was logged for [environment] since the hub started. */
    @Synchronized
    fun of(environment: String): List<LogEntry> = byEnvironment[environment]?.reversed() ?: emptyList()

    private fun ArrayDeque<LogEntry>.addKept(entry: LogEntry, size: Int) {
        addLast(entry)
        trimTo(size)
    }

    private fun ArrayDeque<LogEntry>.trimTo(size: Int) {
        while (this.size > size) {
            removeFirst()
        }
    }

    companion object {
        /**
         * The one the appender in logback-spring.xml fills. Logback creates the appender before Spring starts,
         * so it cannot be handed a bean; the bean is this instance, resized to the configuration.
         */
        val shared = RecentLog(LogProperties())
    }
}
