package cz.lubos.mcphub.support

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory

/** Everything logged while [block] runs: each line's message, its key-value pairs and what was thrown. */
fun loggedDuring(block: () -> Unit): List<String> {
    val rootLogger = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
    val lines = ListAppender<ILoggingEvent>().apply { start() }
    rootLogger.addAppender(lines)
    try {
        block()
    } finally {
        rootLogger.detachAppender(lines)
    }
    return lines.list.toList().map { event ->
        listOfNotNull(event.formattedMessage, event.keyValuePairs?.toString(), event.throwableProxy?.message).joinToString(" ")
    }
}
