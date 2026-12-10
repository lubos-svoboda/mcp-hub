package cz.lubos.mcphub.logging

import cz.lubos.mcphub.config.LogProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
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
}
