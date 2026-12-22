package cz.lubos.mcphub.tool

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.ObjectWriter
import cz.lubos.mcphub.logging.KIND
import org.slf4j.LoggerFactory
import org.slf4j.spi.LoggingEventBuilder
import org.springframework.stereotype.Component
import java.util.concurrent.atomic.AtomicLong

/** How a tool call ended, as its last log line says it. */
sealed interface CallOutcome {
    data class Succeeded(val answer: String) : CallOutcome

    data class Failed(val error: String) : CallOutcome
}

/**
 * Logs both ends of every tool call, because the container log is the only place this server is watched
 * from, and calls from several sessions interleave, so each one carries a number that ties its start to
 * its end. The hub's own tools and those of other MCP servers share the numbers.
 */
@Component
class ToolCallLog {

    private val logger = LoggerFactory.getLogger(this.javaClass)
    private val callCounter = AtomicLong()

    /** Runs [call] between its two log lines. A failure is logged and thrown on. */
    fun <T> logged(toolName: String, arguments: Map<String, String>, outcomeOf: (T) -> CallOutcome, call: () -> T): T {
        val loggedCall = LoggedCall(callCounter.incrementAndGet(), toolName, CurrentToolCaller.get())
        logStart(loggedCall, arguments.mapValues { (_, value) -> shorten(value, ARGUMENT_CHARACTERS) })
        try {
            val result = call()
            logEnd(loggedCall, outcomeOf(result))
            return result
        } catch (failure: Throwable) {
            // The message alone: the stack trace of an expected refusal is noise, and the tool
            // answer carries the detail anyway.
            logEnd(loggedCall, CallOutcome.Failed(failure.message?.lineSequence()?.firstOrNull() ?: failure.javaClass.simpleName))
            throw failure
        }
    }

    private fun logStart(call: LoggedCall, arguments: Map<String, String>) {
        val described = shorten(arguments.entries.joinToString(", ") { (name, value) -> "$name=$value" }, LINE_CHARACTERS)
        logger.atInfo().callFields(CALL, call).addKeyValue("arguments", ARGUMENT_WRITER.writeValueAsString(arguments))
            .log("#{} → {}({})", call.number, call.toolName, described)
    }

    private fun logEnd(call: LoggedCall, outcome: CallOutcome) {
        val milliseconds = (System.nanoTime() - call.startedAt) / 1_000_000
        when (outcome) {
            is CallOutcome.Succeeded ->
                logger.atInfo().callFields(RESULT, call).addKeyValue("milliseconds", milliseconds).addKeyValue("result", outcome.answer)
                    .log("#{} ← {} ok in {} ms, {}", call.number, call.toolName, milliseconds, outcome.answer)
            is CallOutcome.Failed ->
                logger.atWarn().callFields(FAILURE, call).addKeyValue("milliseconds", milliseconds).addKeyValue("error", outcome.error)
                    .log("#{} ✗ {} failed in {} ms: {}", call.number, call.toolName, milliseconds, outcome.error)
        }
    }

    /**
     * The status pages show a call's lines from these, not from the message. The session and folder of the caller
     * are in the MDC already; the client's name is added when the client gave one.
     */
    private fun LoggingEventBuilder.callFields(kind: String, call: LoggedCall): LoggingEventBuilder {
        addKeyValue(KIND, kind).addKeyValue("call", call.number).addKeyValue("tool", call.toolName)
        call.caller?.client?.let { addKeyValue("client", it) }
        return this
    }

    /** Whitespace is collapsed so a multi-line statement stays on one log line. */
    private fun shorten(value: String, limit: Int): String {
        val singleLine = value.replace(WHITESPACE, " ").trim()
        return if (singleLine.length <= limit) singleLine else singleLine.take(limit) + "…"
    }

    private class LoggedCall(val number: Long, val toolName: String, val caller: ToolCaller?) {
        val startedAt: Long = System.nanoTime()
    }

    private companion object {
        const val CALL = "call"
        const val RESULT = "result"
        const val FAILURE = "failure"
        const val ARGUMENT_CHARACTERS = 2_000
        const val LINE_CHARACTERS = 4_000
        val WHITESPACE = Regex("\\s+")

        /** The status pages read the arguments of a call from this, as a JSON object. */
        val ARGUMENT_WRITER: ObjectWriter = ObjectMapper().writer()
    }
}
