package cz.lubos.mcphub.tool

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.ObjectWriter
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.logging.KIND
import cz.lubos.mcphub.logging.sizeOf
import org.slf4j.LoggerFactory
import org.slf4j.spi.LoggingEventBuilder
import org.springframework.stereotype.Component
import java.util.concurrent.atomic.AtomicLong

/** How a tool call ended, as its last log line says it. */
sealed interface CallOutcome {
    data class Succeeded(val answer: String) : CallOutcome

    /** [withoutContent] says the same without a word of what the client sent or the environment answered. */
    data class Failed(val error: String, val withoutContent: String) : CallOutcome
}

/** A call as the client made it; [environment] is null for a tool that works on none. */
class ToolCall(val toolName: String, val environment: String?, val arguments: Map<String, Any?>)

/**
 * Logs both ends of every tool call, because the container log is the only place this server is watched
 * from, and calls from several sessions interleave, so each one carries a number that ties its start to
 * its end. The hub's own tools and those of other MCP servers share the numbers.
 *
 * In an environment with `log-content: false` the arguments and errors are logged by their size alone.
 */
@Component
class ToolCallLog(hubProperties: HubProperties) {

    private val logger = LoggerFactory.getLogger(this.javaClass)
    private val callCounter = AtomicLong()
    private val logsContentByEnvironment = hubProperties.resolveSettings().mapValues { (_, settings) -> settings.logContent }

    /** Runs [run] between the two log lines of [call]. A failure is logged and thrown on. */
    fun <T> logged(call: ToolCall, outcomeOf: (T) -> CallOutcome, run: () -> T): T {
        val loggedCall = LoggedCall(callCounter.incrementAndGet(), call.toolName, CurrentToolCaller.get(), logsContent(call.environment))
        logStart(loggedCall, call.arguments)
        try {
            val result = run()
            logEnd(loggedCall, outcomeOf(result))
            return result
        } catch (failure: Throwable) {
            // The message alone: the stack trace of an expected refusal is noise, and the tool
            // answer carries the detail anyway.
            logEnd(loggedCall, failed(failure))
            throw failure
        }
    }

    /** A name that is no environment's may be a mistyped one, so its content is logged only when every environment's is. */
    private fun logsContent(environment: String?): Boolean =
        logsContentByEnvironment[environment] ?: logsContentByEnvironment.values.all { it }

    private fun failed(failure: Throwable): CallOutcome.Failed {
        val kind = failure.javaClass.simpleName
        val message = failure.message ?: return CallOutcome.Failed(kind, kind)
        return CallOutcome.Failed(message.lineSequence().first(), "$kind ${sizeOf(message)}")
    }

    private fun logStart(call: LoggedCall, given: Map<String, Any?>) {
        val arguments = given.mapValues { (_, value) -> if (call.logsContent) shorten(value.toString(), ARGUMENT_CHARACTERS) else sizeOf(value) }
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
            is CallOutcome.Failed -> {
                val error = if (call.logsContent) shorten(outcome.error, ARGUMENT_CHARACTERS) else outcome.withoutContent
                logger.atWarn().callFields(FAILURE, call).addKeyValue("milliseconds", milliseconds).addKeyValue("error", error)
                    .log("#{} ✗ {} failed in {} ms: {}", call.number, call.toolName, milliseconds, error)
            }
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

    private class LoggedCall(val number: Long, val toolName: String, val caller: ToolCaller?, val logsContent: Boolean) {
        val startedAt: Long = System.nanoTime()
    }

    private companion object {
        const val CALL = "call"
        const val RESULT = "result"
        const val FAILURE = "failure"

        /** Of one argument, and of an error. */
        const val ARGUMENT_CHARACTERS = 2_000
        const val LINE_CHARACTERS = 4_000
        val WHITESPACE = Regex("\\s+")

        /** The status pages read the arguments of a call from this, as a JSON object. */
        val ARGUMENT_WRITER: ObjectWriter = ObjectMapper().writer()
    }
}
