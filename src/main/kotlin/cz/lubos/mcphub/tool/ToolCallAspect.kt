package cz.lubos.mcphub.tool

import cz.lubos.mcphub.logging.taggedWithEnvironment
import cz.lubos.mcphub.query.WriteResult
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.ObjectWriter
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.aspectj.lang.reflect.MethodSignature
import cz.lubos.mcphub.logging.KIND
import org.slf4j.LoggerFactory
import org.slf4j.spi.LoggingEventBuilder
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.stereotype.Component
import java.util.concurrent.atomic.AtomicLong

/**
 * Wraps every tool call. It logs both ends, because the container log is the only place this
 * server is watched from, and calls from several sessions interleave, so each one carries a
 * number that ties its start to its end. It also makes sure a failure leaves in a shape the
 * protocol can report back.
 */
@Aspect
@Component
class ToolCallAspect {

    private val logger = LoggerFactory.getLogger(this.javaClass)
    private val callCounter = AtomicLong()

    @Around("@annotation(org.springframework.ai.mcp.annotation.McpTool)")
    fun aroundToolCall(joinPoint: ProceedingJoinPoint): Any? =
        taggedWithEnvironment(environmentArgument(joinPoint)) { loggedCall(joinPoint) }

    private fun loggedCall(joinPoint: ProceedingJoinPoint): Any? {
        val call = callCounter.incrementAndGet()
        val toolName = toolName(joinPoint)
        val startedAt = System.nanoTime()

        val arguments = namedArguments(joinPoint)
        val described = shorten(arguments.entries.joinToString(", ") { (name, value) -> "$name=$value" }, LINE_CHARACTERS)
        val caller = CurrentToolCaller.get()
        logger.atInfo().callFields(CALL, call, toolName, caller).addKeyValue("arguments", ARGUMENT_WRITER.writeValueAsString(arguments))
            .log("#{} → {}({})", call, toolName, described)
        try {
            val result = joinPoint.proceed()
            val milliseconds = elapsed(startedAt)
            val answer = describeResult(result)
            logger.atInfo().callFields(RESULT, call, toolName, caller).addKeyValue("milliseconds", milliseconds).addKeyValue("result", answer)
                .log("#{} ← {} ok in {} ms, {}", call, toolName, milliseconds, answer)
            return result
        } catch (failure: Throwable) {
            // The message alone: the stack trace of an expected refusal is noise, and the tool
            // answer carries the detail anyway.
            val milliseconds = elapsed(startedAt)
            val error = failure.message?.lineSequence()?.firstOrNull() ?: failure.javaClass.simpleName
            logger.atWarn().callFields(FAILURE, call, toolName, caller).addKeyValue("milliseconds", milliseconds).addKeyValue("error", error)
                .log("#{} ✗ {} failed in {} ms: {}", call, toolName, milliseconds, error)
            throw reportable(failure)
        }
    }

    /** The environment the tool works on, for the log lines of the call; tools such as list_environments have none. */
    private fun environmentArgument(joinPoint: ProceedingJoinPoint): String? {
        val index = (joinPoint.signature as MethodSignature).parameterNames?.indexOf(ENVIRONMENT_PARAMETER) ?: -1
        return if (index < 0) null else joinPoint.args[index] as? String
    }

    /**
     * A RuntimeException reaches the caller as a failed tool call it can read. Anything checked is
     * wrapped by the MCP layer in an UndeclaredThrowableException that carries no message, and the
     * transport then answers HTTP 500 and tears down the session instead of reporting the failure.
     * Every failure therefore leaves here as a RuntimeException that has a message.
     */
    private fun reportable(failure: Throwable): Throwable = when {
        failure is Error -> failure
        failure is RuntimeException && !failure.message.isNullOrBlank() -> failure
        else -> IllegalStateException(describeFailure(failure), failure)
    }

    private fun describeFailure(failure: Throwable): String =
        failure.message?.takeIf { it.isNotBlank() } ?: "${failure.javaClass.simpleName} with no message"

    /**
     * The status pages show a call's lines from these, not from the message. The session and folder of the caller
     * are in the MDC already; the client's name is added when the client gave one.
     */
    private fun LoggingEventBuilder.callFields(kind: String, call: Long, toolName: String, caller: ToolCaller?): LoggingEventBuilder {
        addKeyValue(KIND, kind).addKeyValue("call", call).addKeyValue("tool", toolName)
        caller?.client?.let { addKeyValue("client", it) }
        return this
    }

    private fun toolName(joinPoint: ProceedingJoinPoint): String {
        val method = (joinPoint.signature as MethodSignature).method
        return method.getAnnotation(McpTool::class.java)?.name ?: method.name
    }

    private fun elapsed(startedAt: Long) = (System.nanoTime() - startedAt) / 1_000_000

    /**
     * The arguments given, each under its parameter's name, in the order the tool declares them. The environment
     * is left out: the line is tagged with it already.
     */
    private fun namedArguments(joinPoint: ProceedingJoinPoint): Map<String, String> {
        val names = (joinPoint.signature as MethodSignature).parameterNames
        return buildMap {
            joinPoint.args.forEachIndexed { index, argument ->
                val name = names?.getOrNull(index) ?: "argument${index + 1}"
                if (argument != null && name != ENVIRONMENT_PARAMETER) put(name, shorten(argument.toString(), ARGUMENT_CHARACTERS))
            }
        }
    }

    private fun describeResult(result: Any?): String = when (result) {
        null -> "no answer"
        is QueryResponse -> "${result.rowCount} row(s)"
        is WriteResult -> "${result.affectedRows ?: 0} row(s) affected"
        is Collection<*> -> "${result.size} item(s)"
        is String -> "${result.length} characters"
        else -> result.javaClass.simpleName
    }

    /** Whitespace is collapsed so a multi-line statement stays on one log line. */
    private fun shorten(value: String, limit: Int): String {
        val singleLine = value.replace(WHITESPACE, " ").trim()
        return if (singleLine.length <= limit) singleLine else singleLine.take(limit) + "…"
    }

    private companion object {
        /** The parameter every tool working on one environment names it by. */
        const val ENVIRONMENT_PARAMETER = "environment"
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
