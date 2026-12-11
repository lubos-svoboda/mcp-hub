package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.LogProperties
import cz.lubos.mcphub.logging.RecentLog
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import java.time.Duration
import java.time.Instant

class LogStreamControllerTest {

    private val recentLog = RecentLog(LogProperties())
    private val sent = mutableListOf<Pair<Long, String>>()

    private fun log(message: String, environment: String? = null, stackTrace: String? = null) =
        recentLog.add(Instant.parse("2026-12-10T08:00:00Z"), "WARN", "ConnectionProbe", environment, message, stackTrace)

    /** The page asks again after the id, so the id has to be the newest line's. */
    @Test
    fun `lines go as JSON, oldest first, under the sequence of the newest`() {
        log("Reachable", "JIRA")
        log("Unreachable: refused", "JIRA", stackTrace = "java.net.ConnectException: refused\n\tat Socket.connect")
        val subscription = recentLog.subscribe(environment = null, after = 0, capacity = 10)

        streamLines(subscription, send = { newest, lines -> sent += newest to lines }, keepAlive = subscription::close, wait = SHORT)

        val (newest, lines) = sent.single()
        assertThat(newest).isEqualTo(2)
        assertThat(lines).isEqualTo(
            """[{"sequence":1,"time":"2026-12-10T08:00:00Z","level":"WARN","logger":"ConnectionProbe","environment":"JIRA","message":"Reachable","stackTrace":null},""" +
                """{"sequence":2,"time":"2026-12-10T08:00:00Z","level":"WARN","logger":"ConnectionProbe","environment":"JIRA","message":"Unreachable: refused","stackTrace":"java.net.ConnectException: refused\n\tat Socket.connect"}]""",
        )
    }

    /** The page shows a tool call or a state in parts from these; a line without any leaves them out, as above. */
    @Test
    fun `the fields of a line go with it`() {
        recentLog.add(Instant.parse("2026-12-10T08:00:00Z"), "INFO", "ToolCallAspect", "JIRA", "#7 ← get_jira_issue ok in 6 ms", null,
            mapOf("kind" to "result", "call" to "7", "milliseconds" to "6"))
        val subscription = recentLog.subscribe(environment = null, after = 0, capacity = 10)

        streamLines(subscription, send = { newest, lines -> sent += newest to lines }, keepAlive = subscription::close, wait = SHORT)

        assertThat(sent.single().second).endsWith(""""stackTrace":null,"fields":{"kind":"result","call":"7","milliseconds":"6"}}]""")
    }

    /** A line logged during a tool call names the session it came from and the folder of its client. */
    @Test
    fun `the session and folder of a line go with it`() {
        recentLog.add(Instant.parse("2026-12-10T08:00:00Z"), "INFO", "ToolCallAspect", "JIRA", "#7 ← get_jira_issue ok in 6 ms", null,
            session = "7f3a2b9e", folder = "D:/work/shop")
        val subscription = recentLog.subscribe(environment = null, after = 0, capacity = 10)

        streamLines(subscription, send = { newest, lines -> sent += newest to lines }, keepAlive = subscription::close, wait = SHORT)

        assertThat(sent.single().second).endsWith(""""stackTrace":null,"session":"7f3a2b9e","folder":"D:/work/shop"}]""")
    }

    /** A message can carry SQL or an answer from the environment; the page puts it in as text, and the event stays one line. */
    @Test
    fun `markup and line breaks in a line stay inside its JSON string`() {
        log("<b>failed</b>\nsecond line")
        val subscription = recentLog.subscribe(environment = null, after = 0, capacity = 10)

        streamLines(subscription, send = { newest, lines -> sent += newest to lines }, keepAlive = subscription::close, wait = SHORT)

        assertThat(sent.single().second).contains(""""message":"<b>failed</b>\nsecond line"""").doesNotContain("\n")
    }

    /** The browser then connects again on its own and gets the rest from the hub's buffer. */
    @Test
    fun `a page that fell behind gets the lines it can and its stream ends`() {
        val subscription = recentLog.subscribe(environment = null, after = 0, capacity = 1)
        log("one")
        log("two")

        streamLines(subscription, send = { newest, lines -> sent += newest to lines }, keepAlive = { fail("The stream should have ended") }, wait = SHORT)

        assertThat(sent.map { it.first }).containsExactly(1L)
    }

    @Test
    fun `a quiet stream keeps the connection alive`() {
        val subscription = recentLog.subscribe(environment = null, after = 0, capacity = 10)
        var keptAlive = 0

        streamLines(subscription, send = { _, _ -> fail("Nothing was logged") }, keepAlive = { if (++keptAlive == 2) subscription.close() }, wait = SHORT)

        assertThat(keptAlive).isEqualTo(2)
    }

    /** Its sequences belong to the earlier run; the page loads itself again whole on its next update. */
    @Test
    fun `a page of an earlier run of the hub gets no stream`() {
        val response = LogStreamController(recentLog).stream(run = "an earlier run", environment = null, after = 3, lastEventId = null)

        assertThat(response.statusCode).isEqualTo(HttpStatus.NO_CONTENT)
    }

    private companion object {
        val SHORT: Duration = Duration.ofMillis(10)
    }
}
