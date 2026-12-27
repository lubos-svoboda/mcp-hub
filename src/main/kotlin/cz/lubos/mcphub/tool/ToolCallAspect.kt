package cz.lubos.mcphub.tool

import cz.lubos.mcphub.logging.taggedWithEnvironment
import cz.lubos.mcphub.query.WriteResult
import cz.lubos.mcphub.target.EnvironmentAvailability
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.aspectj.lang.reflect.MethodSignature
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.stereotype.Component

/**
 * Wraps every call of the hub's own tools. It logs the call, refuses one on an environment clients cannot use
 * and makes sure a failure leaves in a shape the protocol can report back.
 */
@Aspect
@Component
class ToolCallAspect(
    private val toolCallLog: ToolCallLog,
    private val environmentAvailability: EnvironmentAvailability,
) {

    @Around("@annotation(org.springframework.ai.mcp.annotation.McpTool)")
    fun aroundToolCall(joinPoint: ProceedingJoinPoint): Any? {
        val call = ToolCall(toolName(joinPoint), environmentArgument(joinPoint), namedArguments(joinPoint))
        return taggedWithEnvironment(call.environment) {
            try {
                toolCallLog.logged(call, { CallOutcome.Succeeded(describeResult(it)) }) {
                    call.environment?.let(environmentAvailability::requireAvailable)
                    joinPoint.proceed()
                }
            } catch (failure: Throwable) {
                throw reportable(failure)
            }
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

    private fun toolName(joinPoint: ProceedingJoinPoint): String {
        val method = (joinPoint.signature as MethodSignature).method
        return method.getAnnotation(McpTool::class.java)?.name ?: method.name
    }

    /**
     * The arguments given, each under its parameter's name, in the order the tool declares them. The environment
     * is left out: the line is tagged with it already.
     */
    private fun namedArguments(joinPoint: ProceedingJoinPoint): Map<String, Any?> {
        val names = (joinPoint.signature as MethodSignature).parameterNames
        return buildMap {
            joinPoint.args.forEachIndexed { index, argument ->
                val name = names?.getOrNull(index) ?: "argument${index + 1}"
                if (argument != null && name != ENVIRONMENT_PARAMETER) put(name, argument)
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

    private companion object {
        /** The parameter every tool working on one environment names it by. */
        const val ENVIRONMENT_PARAMETER = "environment"
    }
}
