package cz.lubos.mcphub.query

import cz.lubos.mcphub.database.DatabaseEnvironment
import cz.lubos.mcphub.logging.KIND
import cz.lubos.mcphub.logging.WRITE
import cz.lubos.mcphub.logging.loggedContent
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.sql.Connection
import java.sql.SQLException
import java.sql.Statement

/**
 * [affectedRows] is whatever the driver reported, never a nicer number invented here. Null means
 * the driver gave no count at all; note that drivers disagree on DDL, where PostgreSQL answers 0.
 */
data class WriteResult(
    val environment: String,
    val affectedRows: Int?,
)

/**
 * The only place that commits. Reading goes through [ReadOnlySession], which never commits, so
 * the two paths cannot be confused for one another.
 */
@Component
class WriteStatementRunner {

    private val logger = LoggerFactory.getLogger(this.javaClass)

    fun execute(environment: DatabaseEnvironment, sql: String): WriteResult {
        val settings = environment.settings
        require(!settings.readOnly) {
            "Environment ${settings.name} is read-only, so nothing can be written to it."
        }

        return environment.useConnection { connection ->
            connection.autoCommit = false
            try {
                connection.createStatement().use { statement ->
                    statement.queryTimeout = settings.queryTimeoutSeconds
                    val affectedRows = affectedRowsOf(statement, statement.execute(sql), connection)
                    connection.commit()

                    // The only trace a write leaves behind, so it is logged whole.
                    val loggedSql = settings.loggedContent(sql)
                    logger.atInfo().addKeyValue(KIND, WRITE).addKeyValue("rows", affectedRows).addKeyValue("sql", loggedSql)
                        .log("Wrote to {}: {} row(s) affected by [{}]", settings.name, affectedRows, loggedSql)
                    WriteResult(environment = settings.name, affectedRows = affectedRows)
                }
            } catch (failure: SQLException) {
                connection.rollback()
                logger.warn("Write to {} failed and was rolled back: {}", settings.name, settings.loggedContent(failure.message.orEmpty()))
                throw failure
            }
        }
    }

    /**
     * Rows affected by every statement of a batch, not by the first alone; null when no statement counts
     * rows, as DDL often does not. A batch that also returns rows is a query and is rolled back.
     */
    private fun affectedRowsOf(statement: Statement, firstIsRows: Boolean, connection: Connection): Int? {
        var isRows = firstIsRows
        var affectedRows: Int? = null
        while (true) {
            if (isRows) {
                connection.rollback()
                throw IllegalArgumentException("The statement returned rows, so it is a query. Use run_sql_query for that.")
            }
            val count = statement.updateCount
            if (count == -1) {
                return affectedRows
            }
            affectedRows = (affectedRows ?: 0) + count
            isRows = statement.moreResults
        }
    }
}
