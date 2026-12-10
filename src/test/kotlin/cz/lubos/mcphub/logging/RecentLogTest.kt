package cz.lubos.mcphub.logging

import cz.lubos.mcphub.config.LogProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration
import java.time.Instant

class RecentLogTest {

    private val recentLog = RecentLog(LogProperties(lines = 3, environmentLines = 2))

    private fun log(message: String, environment: String? = null) =
        recentLog.add(Instant.parse("2026-12-10T08:00:00Z"), "INFO", "ConnectionProbe", environment, message, null)

    @Test
    fun `the whole log keeps the newest lines, newest first`() {
        listOf("one", "two", "three", "four").forEach { log(it) }

        assertThat(recentLog.all().map(LogEntry::message)).containsExactly("four", "three", "two")
    }

    /** A busy environment fills the whole log, but each environment's own lines stay on its detail. */
    @Test
    fun `each environment keeps its own lines, apart from the others`() {
        log("quiet", "ORACLE_SALES_DB")
        listOf("busy 1", "busy 2", "busy 3").forEach { log(it, "POSTGRES_SHOP_DB") }

        assertThat(recentLog.all().map(LogEntry::message)).containsExactly("busy 3", "busy 2", "busy 1")
        assertThat(recentLog.of("ORACLE_SALES_DB").map(LogEntry::message)).containsExactly("quiet")
        assertThat(recentLog.of("POSTGRES_SHOP_DB").map(LogEntry::message)).containsExactly("busy 3", "busy 2")
        assertThat(recentLog.of("JIRA")).isEmpty()
    }

    @Test
    fun `the count is of the lines kept, of the whole log or of one environment`() {
        listOf("one", "two", "three", "four").forEach { log(it, "POSTGRES_SHOP_DB") }

        assertThat(recentLog.count(environment = null)).isEqualTo(3)
        assertThat(recentLog.count("POSTGRES_SHOP_DB")).isEqualTo(2)
        assertThat(recentLog.count("JIRA")).isZero()
    }

    @Test
    fun `smaller sizes drop the oldest lines already kept`() {
        listOf("one", "two", "three").forEach { log(it, "ORACLE_SALES_DB") }

        recentLog.resize(LogProperties(lines = 1, environmentLines = 1))

        assertThat(recentLog.all().map(LogEntry::message)).containsExactly("three")
        assertThat(recentLog.of("ORACLE_SALES_DB").map(LogEntry::message)).containsExactly("three")
    }

    @Test
    fun `a size below one stops the start`() {
        assertThrows<IllegalArgumentException> { recentLog.resize(LogProperties(lines = 0)) }
    }

    /** A page subscribes with the newest line it shows, and must get every line after it, none twice. */
    @Test
    fun `a subscription brings the kept lines after the given one, then each new line`() {
        listOf("one", "two", "three").forEach { log(it) }

        val subscription = recentLog.subscribe(environment = null, after = 1, capacity = 10)
        log("four")

        assertThat(subscription.next(NO_WAIT, batch = 10).map(LogEntry::message)).containsExactly("two", "three")
        assertThat(subscription.next(NO_WAIT, batch = 10).map(LogEntry::message)).containsExactly("four")
        assertThat(subscription.next(NO_WAIT, batch = 10)).isEmpty()
        assertThat(subscription.isOpen).isTrue()
    }

    @Test
    fun `a subscription to an environment brings its lines alone`() {
        log("before", "JIRA")
        val subscription = recentLog.subscribe(environment = "JIRA", after = 0, capacity = 10)
        log("other", "ORACLE_SALES_DB")
        log("untagged")
        log("after", "JIRA")

        assertThat(subscription.next(NO_WAIT, batch = 10).map(LogEntry::message)).containsExactly("before")
        assertThat(subscription.next(NO_WAIT, batch = 10).map(LogEntry::message)).containsExactly("after")
    }

    /**
     * The thread that logs must never wait for a slow page. Once a line does not fit, none after it goes in
     * either, so the page gets an unbroken run of lines and asks again from the last one.
     */
    @Test
    fun `a full subscription takes no more lines and ends once it handed out the ones it has`() {
        val subscription = recentLog.subscribe(environment = null, after = 0, capacity = 2)
        listOf("one", "two", "three").forEach { log(it) }
        subscription.next(NO_WAIT, batch = 1)
        log("four")

        assertThat(subscription.overflowed).isTrue()
        assertThat(subscription.next(NO_WAIT, batch = 10).map(LogEntry::message)).containsExactly("two")
        assertThat(subscription.isOpen).isFalse()
    }

    @Test
    fun `a closed subscription gets no more lines`() {
        val subscription = recentLog.subscribe(environment = null, after = 0, capacity = 10)

        subscription.close()
        log("one")

        assertThat(subscription.isOpen).isFalse()
        assertThat(subscription.next(NO_WAIT, batch = 10)).isEmpty()
    }

    @Test
    fun `a long backlog comes in batches`() {
        listOf("one", "two", "three").forEach { log(it) }

        val subscription = recentLog.subscribe(environment = null, after = 0, capacity = 10)

        assertThat(subscription.next(NO_WAIT, batch = 2).map(LogEntry::message)).containsExactly("one", "two")
        assertThat(subscription.next(NO_WAIT, batch = 2).map(LogEntry::message)).containsExactly("three")
    }

    private companion object {
        val NO_WAIT: Duration = Duration.ZERO
    }
}
