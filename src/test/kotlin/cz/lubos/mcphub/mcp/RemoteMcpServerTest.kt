package cz.lubos.mcphub.mcp

import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.support.FakeMcpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class RemoteMcpServerTest {

    private val notes = FakeMcpServer(FakeMcpServer.tool("find_note"))
    private val answers = CountDownLatch(1)

    @AfterEach
    fun stop() {
        answers.countDown()
        notes.close()
    }

    /** The first answer a session needs and the list itself: neither may leave the server down for good. */
    @ParameterizedTest
    @ValueSource(strings = ["initialize", "tools/list"])
    fun `a check gives up long before a call would, and a later one succeeds`(silentMethod: String) {
        val server = serverWith(checkTime = Duration.ofMillis(500))
        notes.beforeAnswer = { method -> if (method == silentMethod) answers.await() }
        val startedAt = System.nanoTime()

        assertThatThrownBy { server.checkReachable() }.hasMessage("NOTES did not answer in time")
        assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isLessThan(Duration.ofSeconds(CALL_SECONDS / 2))

        notes.beforeAnswer = {}
        assertThat(checkedUntilReachable(server)).isTrue()
        server.close()
    }

    @Test
    fun `a list of tools that never ends is given up and not read on`() {
        val server = serverWith(checkTime = Duration.ofMillis(500))
        val pages = AtomicInteger()
        notes.nextCursor = "again"
        notes.beforeAnswer = { method -> if (method == "tools/list") pages.incrementAndGet() }

        assertThatThrownBy { server.checkReachable() }.hasMessage("NOTES did not answer in time")

        Thread.sleep(200)
        val readSoFar = pages.get()
        Thread.sleep(300)
        assertThat(pages.get()).isEqualTo(readSoFar).isGreaterThan(1)
        server.close()
    }

    @Test
    fun `a call may take longer than a check`() {
        val server = serverWith(checkTime = Duration.ofMillis(500))
        server.checkReachable()
        notes.beforeAnswer = { method -> if (method == "tools/call") Thread.sleep(1_000) }

        assertThat(server.call("find_note", mapOf("text" to "x")).isError).isFalse()
        server.close()
    }

    @Test
    fun `a server that speaks only the oldest version of the protocol is used`() {
        val server = serverWith(checkTime = Duration.ofSeconds(5))
        notes.protocolVersion = "2024-11-05"

        server.checkReachable()

        assertThat(server.call("find_note", mapOf("text" to "x")).isError).isFalse()
        server.close()
    }

    @Test
    fun `a call that could not even start a session leaves no doubt about a change`() {
        val server = serverWith(checkTime = Duration.ofMillis(300))
        notes.beforeAnswer = { method -> if (method == "initialize") answers.await() }

        val failure = assertThrows<RuntimeException> { server.call("find_note", mapOf("text" to "x")) }

        assertThat(server.describeCallFailure(failure).answer).isEqualTo("NOTES did not answer in time")
        assertThat(notes.calls).isEmpty()
        server.close()
    }

    /** The start of a session that got no answer is given up shortly after the check that waited for it. */
    private fun checkedUntilReachable(server: RemoteMcpServer): Boolean =
        (1..5).any { runCatching { server.checkReachable() }.isSuccess }

    private fun serverWith(checkTime: Duration): RemoteMcpServer {
        val properties = notes.environment().copy(socketReadTimeoutSeconds = CALL_SECONDS.toInt())
        val settings = HubProperties(environments = mapOf("NOTES" to properties)).resolveSettings().getValue("NOTES")
        return RemoteMcpServer(settings, notes.url, properties.headers, null, EnabledTools(listOf("*")), checkTime)
            .apply { onToolsListed { PublishedTools(emptyList(), null) } }
    }

    private companion object {
        const val CALL_SECONDS = 20L
    }
}
