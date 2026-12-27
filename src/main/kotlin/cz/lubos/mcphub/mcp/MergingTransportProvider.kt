package cz.lubos.mcphub.mcp

import io.modelcontextprotocol.spec.McpSchema
import io.modelcontextprotocol.spec.McpStreamableServerSession
import io.modelcontextprotocol.spec.McpStreamableServerTransportProvider
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStreamableServerTransportProvider
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary
import reactor.core.publisher.Mono
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tells the clients once that the list of tools changed, however many tools a change adds and removes. The MCP
 * library sends a notice for each tool, so a change of the profile would send every client hundreds of them.
 *
 * Every method is passed on by hand, because Kotlin's delegation leaves out the default methods of a Java interface.
 */
class MergingTransportProvider(private val transportProvider: McpStreamableServerTransportProvider) : McpStreamableServerTransportProvider {

    private val noticeWaits = AtomicBoolean()

    /** The notice carries no list, so one sent after the last change serves every change before it. */
    override fun notifyClients(method: String, params: Any?): Mono<Void> =
        if (method == McpSchema.METHOD_NOTIFICATION_TOOLS_LIST_CHANGED) {
            Mono.fromRunnable { announceToolListSoon() }
        } else {
            transportProvider.notifyClients(method, params)
        }

    private fun announceToolListSoon() {
        if (!noticeWaits.compareAndSet(false, true)) {
            return
        }
        Thread.ofVirtual().name("tool-list-notice").start {
            Thread.sleep(MERGE_TIME)
            // Before sending, so that a change made meanwhile gets a notice of its own.
            noticeWaits.set(false)
            transportProvider.notifyClients(McpSchema.METHOD_NOTIFICATION_TOOLS_LIST_CHANGED, null).block()
        }
    }

    override fun notifyClient(sessionId: String, method: String, params: Any?): Mono<Void> =
        transportProvider.notifyClient(sessionId, method, params)

    override fun setSessionFactory(sessionFactory: McpStreamableServerSession.Factory) = transportProvider.setSessionFactory(sessionFactory)

    override fun protocolVersions(): List<String> = transportProvider.protocolVersions()

    override fun close() = transportProvider.close()

    override fun closeGracefully(): Mono<Void> = transportProvider.closeGracefully()

    private companion object {
        /** Long enough for the servers of a profile to publish their tools, which each does on its own. */
        val MERGE_TIME: Duration = Duration.ofMillis(200)
    }
}

@Configuration(proxyBeanMethods = false)
class MergingTransportConfiguration {

    /** Primary, so the MCP server sends through it, while the endpoint keeps the provider it is made for. */
    @Bean
    @Primary
    fun mergingTransportProvider(transportProvider: WebMvcStreamableServerTransportProvider) = MergingTransportProvider(transportProvider)
}
