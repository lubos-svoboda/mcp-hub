package cz.lubos.mcphub.logging

import ch.qos.logback.classic.LoggerContext
import cz.lubos.mcphub.config.LogProperties
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.junit.jupiter.api.Test
import org.slf4j.MDC
import java.sql.SQLException

class RecentLogAppenderTest {

    private val recentLog = RecentLog(LogProperties())
    /** A context of its own reads the MDC the code under test writes to only through the one SLF4J uses. */
    private val loggerContext = LoggerContext().apply { mdcAdapter = MDC.getMDCAdapter() }
    private val appender = RecentLogAppender(recentLog).apply {
        context = loggerContext
        start()
    }

    private fun logger(name: String) = loggerContext.getLogger(name).apply { addAppender(appender) }

    @Test
    fun `a line of a tool call belongs to the environment in the MDC, under the class name alone`() {
        taggedWithEnvironment("ORACLE_SALES_DB") {
            logger("cz.lubos.mcphub.tool.ToolCallAspect").info("#{} → run_sql_query", 7)
        }

        val entry = recentLog.of("ORACLE_SALES_DB").single()
        assertThat(entry.logger).isEqualTo("ToolCallAspect")
        assertThat(entry.level).isEqualTo("INFO")
        assertThat(entry.message).isEqualTo("#7 → run_sql_query")
        assertThat(entry.stackTrace).isNull()
        assertThat(recentLog.all()).containsExactly(entry)
    }

    @Test
    fun `a line of a tool call keeps the session and folder in the MDC, and a line outside one has none`() {
        taggedWithSession("7f3a2b9e", "D:/work/shop") {
            logger("cz.lubos.mcphub.tool.ToolCallAspect").info("#7 → run_sql_query")
        }
        logger("cz.lubos.mcphub.McpHubApplication").info("Started")

        val (started, call) = recentLog.all()
        assertThat(call.session).isEqualTo("7f3a2b9e")
        assertThat(call.folder).isEqualTo("D:/work/shop")
        assertThat(started.session).isNull()
        assertThat(started.folder).isNull()
        assertThat(MDC.get(SESSION_MDC_KEY)).isNull()
    }

    @Test
    fun `the key-value pairs of a line are its fields`() {
        logger("cz.lubos.mcphub.tool.ToolCallAspect").atInfo().addKeyValue("kind", "result").addKeyValue("milliseconds", 6L)
            .log("#7 ← run_sql_query ok in 6 ms")

        assertThat(recentLog.all().single().fields).containsExactly(entry("kind", "result"), entry("milliseconds", "6"))
    }

    /** Logged the way HikariCP's PoolBase logs it, on a thread of the pool, without the MDC. */
    @Test
    fun `a line of the connection pool belongs to the environment its pool is named after`() {
        logger("com.zaxxer.hikari.pool.PoolBase")
            .warn("{} - Failed to validate connection {} ({})", "POSTGRES_SHOP_DB", "4aa531be", "closed")

        assertThat(recentLog.of("POSTGRES_SHOP_DB").single().message)
            .isEqualTo("POSTGRES_SHOP_DB - Failed to validate connection 4aa531be (closed)")
    }

    @Test
    fun `a line of the hub itself belongs to no environment`() {
        logger("cz.lubos.mcphub.McpHubApplication").info("{} - Started", "POSTGRES_SHOP_DB")

        assertThat(recentLog.all().single().environment).isNull()
        assertThat(recentLog.of("POSTGRES_SHOP_DB")).isEmpty()
    }

    @Test
    fun `a failure keeps its stack trace`() {
        logger("cz.lubos.mcphub.target.ConnectionProbe").error("Probe failed", SQLException("ORA-12541: no listener"))

        assertThat(recentLog.all().single().stackTrace)
            .startsWith("java.sql.SQLException: ORA-12541: no listener")
            .contains("at cz.lubos.mcphub.logging.RecentLogAppenderTest")
    }
}
