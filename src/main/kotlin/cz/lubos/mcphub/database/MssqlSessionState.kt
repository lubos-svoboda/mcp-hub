package cz.lubos.mcphub.database

import java.sql.Connection
import java.sql.SQLException

/**
 * What a statement on SQL Server can leave behind on its session for the next caller of the same pooled
 * connection: the database (USE), the user (EXECUTE AS), the SET options, the language, the first day of
 * the week, the lock timeout, the text size, the date format and the isolation level. A session that
 * SHOWPLAN left planning answers this with a plan instead, which reads as unknown.
 *
 * IMPLICIT_TRANSACTIONS (bit 2 of @@options) is left out: the driver switches it with autocommit, and
 * the pool restores autocommit itself.
 */
internal object MssqlSessionState {

    private const val QUERY =
        "select db_name(), user_name(), @@options & ~2, @@langid, @@datefirst, @@lock_timeout, @@textsize, " +
            "s.date_format, s.transaction_isolation_level from sys.dm_exec_sessions s where s.session_id = @@spid"
    private const val COLUMNS = 9

    /** Null when the state cannot be read, which counts as changed. */
    fun readOrNull(connection: Connection): List<String?>? =
        try {
            connection.createStatement().use { statement ->
                statement.executeQuery(QUERY).use { rows ->
                    if (rows.next() && rows.metaData.columnCount == COLUMNS) (1..COLUMNS).map(rows::getString) else null
                }
            }.also {
                // Reading opened a transaction when the caller turned autocommit off; it holds nothing.
                if (!connection.autoCommit) connection.rollback()
            }
        } catch (_: SQLException) {
            null
        }
}
