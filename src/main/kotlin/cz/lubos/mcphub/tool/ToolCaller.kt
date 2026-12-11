package cz.lubos.mcphub.tool

import cz.lubos.mcphub.logging.taggedWithSession
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.server.McpSyncServerExchange
import io.modelcontextprotocol.spec.McpSchema
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import java.net.URI
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.BiConsumer
import java.util.function.BiFunction

/**
 * Who sent a tool call: the MCP session, the client as it named itself when it connected, and the folder it works
 * in. Clients differ in what they tell, so any part may be missing.
 */
data class ToolCaller(val session: String?, val client: String?, val folder: String?) {

    /** Enough of the session to tell two sessions of one folder apart. */
    val shortSession: String? get() = session?.take(SHORT_SESSION)

    private companion object {
        const val SHORT_SESSION = 8
    }
}

/**
 * The caller of the tool call running on this thread, set by [ToolCallerWiring] around every call, which also tags
 * the call's log lines with the session and folder in the MDC.
 */
internal object CurrentToolCaller {

    private val current = ThreadLocal<ToolCaller?>()

    fun get(): ToolCaller? = current.get()

    fun <T> with(caller: ToolCaller?, block: () -> T): T {
        val previous = current.get()
        current.set(caller)
        try {
            return block()
        } finally {
            if (previous == null) current.remove() else current.set(previous)
        }
    }
}

/**
 * Finds out who sent a tool call. The folder comes from the roots the client works in, which the hub asks for once
 * per session and only of a client that said it has them. A client that is slow to answer does not hold the call up:
 * the hub waits a moment, and the answer serves the session's later calls. Nothing here may fail a tool call; a
 * client that answers oddly or not at all is only logged without a folder.
 */
@Component
class ToolCallers {

    private val logger = LoggerFactory.getLogger(this.javaClass)

    /** The answer about the folder, per session; the oldest sessions give way, so it does not grow without end. */
    private val folders = object : LinkedHashMap<String, CompletableFuture<String?>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CompletableFuture<String?>>) = size > MAX_SESSIONS
    }
    private val asker = Executors.newVirtualThreadPerTaskExecutor()

    fun callerOf(exchange: McpSyncServerExchange?): ToolCaller? =
        try {
            exchange?.let {
                callerOf(it.sessionId(), it.clientInfo, it.clientCapabilities?.roots() != null) { it.listRoots().roots() }
            }
        } catch (failure: Exception) {
            logger.debug("The caller of a tool call is unknown: {}", failure.toString())
            null
        }

    internal fun callerOf(
        session: String?,
        clientInfo: McpSchema.Implementation?,
        hasRoots: Boolean,
        roots: () -> List<McpSchema.Root>?,
    ): ToolCaller {
        val client = clientName(clientInfo)
        val folder = if (session == null || !hasRoots) null else folder(session, roots)
        return ToolCaller(session, client, folder)
    }

    /** The client tells the hub its roots have changed; the hub takes the new ones for the session's later calls. */
    fun rootsChanged(exchange: McpSyncServerExchange?, roots: List<McpSchema.Root>?) {
        try {
            val session = exchange?.sessionId() ?: return
            val folder = firstFolder(roots)
            synchronized(folders) { folders[session] = CompletableFuture.completedFuture(folder) }
            logger.info("MCP session {} now works in {}", session, folder ?: "no folder")
        } catch (failure: Exception) {
            logger.debug("The new roots of a session are unknown: {}", failure.toString())
        }
    }

    private fun folder(session: String, roots: () -> List<McpSchema.Root>?): String? {
        var asked = false
        val answer = synchronized(folders) {
            folders.getOrPut(session) {
                asked = true
                CompletableFuture.supplyAsync({ firstFolder(roots()) }, asker)
                    .orTimeout(ROOTS_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
                    .whenComplete { folder, failure -> describeSession(session, folder, failure) }
                    .exceptionally { null }
            }
        }
        return try {
            if (asked) answer.get(ROOTS_WAIT.toMillis(), TimeUnit.MILLISECONDS) else answer.getNow(null)
        } catch (_: Exception) {
            null
        }
    }

    /** With the whole ID, so the line ties to the one logged when the session connected; see McpConnectionLog. */
    private fun describeSession(session: String, folder: String?, failure: Throwable?) {
        when {
            failure != null -> logger.info("MCP session {} did not say which folder it works in: {}", session, failure.toString())
            folder == null -> logger.info("MCP session {} works in no folder", session)
            else -> logger.info("MCP session {} works in {}", session, folder)
        }
    }

    private companion object {
        const val MAX_SESSIONS = 1_000

        /** How long the first call of a session waits for the folder. */
        val ROOTS_WAIT: Duration = Duration.ofSeconds(1)

        /** How long the hub waits at all for a client to say its roots, after which it stops asking that session. */
        val ROOTS_TIMEOUT: Duration = Duration.ofSeconds(30)
    }
}

/** How the client named itself when it connected, such as "Claude Code 2.1.341". */
internal fun clientName(clientInfo: McpSchema.Implementation?): String? {
    if (clientInfo == null) return null
    val name = clientInfo.title()?.takeIf(String::isNotBlank) ?: clientInfo.name()?.takeIf(String::isNotBlank) ?: return null
    return listOfNotNull(name, clientInfo.version()?.takeIf(String::isNotBlank)).joinToString(" ")
}

/** The first root as a path, such as D:/work/shop for file:///D:/work/shop; a root that is not a file stays as it is. */
internal fun firstFolder(roots: List<McpSchema.Root>?): String? {
    val uri = roots?.firstOrNull()?.uri()?.takeIf(String::isNotBlank) ?: return null
    val path = try {
        URI(uri).takeIf { it.scheme.equals("file", ignoreCase = true) }?.path
    } catch (_: Exception) {
        null
    } ?: return uri
    // A Windows drive comes as /D:/…, a folder may end with a slash.
    val local = path.removePrefix("/").takeIf { WINDOWS_DRIVE.matches(it) } ?: path
    return local.trimEnd('/').ifEmpty { path }
}

private val WINDOWS_DRIVE = Regex("^[A-Za-z]:(/.*)?$")

private val WIRING_LOGGER = LoggerFactory.getLogger(ToolCallerWiring::class.java)

/**
 * Wraps the handler of every tool, so a call knows its caller while it runs. Tools keep their parameters and
 * schema: the caller reaches [ToolCallAspect] through [CurrentToolCaller], not as an argument.
 */
@Component
class ToolCallerWiring(private val toolCallers: ObjectProvider<ToolCallers>) : BeanPostProcessor {

    override fun postProcessAfterInitialization(bean: Any, beanName: String): Any =
        if (bean is List<*> && bean.isNotEmpty() && bean.all { it is SyncToolSpecification }) {
            bean.map { withCaller(it as SyncToolSpecification) { exchange -> toolCallers.getObject().callerOf(exchange) } }
        } else {
            bean
        }
}

/** The tool with a handler that finds its caller first; a caller it cannot find is no reason to fail the call. */
internal fun withCaller(tool: SyncToolSpecification, callerOf: (McpSyncServerExchange?) -> ToolCaller?): SyncToolSpecification {
    val handler = tool.callHandler()
    return SyncToolSpecification(
        tool.tool(),
        BiFunction { exchange, request ->
            val caller = try {
                callerOf(exchange)
            } catch (failure: Exception) {
                WIRING_LOGGER.debug("The caller of a call to {} is unknown: {}", tool.tool().name(), failure.toString())
                null
            }
            taggedWithSession(caller?.shortSession, caller?.folder) {
                CurrentToolCaller.with(caller) { handler.apply(exchange, request) }
            }
        },
    )
}

@Configuration(proxyBeanMethods = false)
class ToolCallerConfiguration {

    /** Spring AI hands the server every such consumer to call when a client says its roots changed. */
    @Bean
    fun toolCallerRootsChanged(toolCallers: ToolCallers): BiConsumer<McpSyncServerExchange, List<McpSchema.Root>> =
        BiConsumer { exchange, roots -> toolCallers.rootsChanged(exchange, roots) }
}
