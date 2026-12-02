package cz.lubos.mcphub.query

import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.database.DatabaseEnvironment
import org.springframework.stereotype.Component
import java.sql.Connection

/**
 * The one place that opens a read-only transaction. Everything reading from a database goes
 * through here, so the guarantee cannot be forgotten in a new caller.
 *
 * SQL Server has no read-only transaction. There the work still runs in a transaction that is always
 * rolled back, which undoes every change to data and to most structure, but not what SQL Server never
 * rolls back: values drawn from a sequence or an IDENTITY column, and the effects of procedures reaching
 * outside the database. An account that may only read is what keeps an MSSQL environment safe. What
 * the statement changed on the session itself, such as USE, is dealt with by [DatabaseEnvironment.useConnection].
 */
@Component
class ReadOnlySession {

    fun <T> execute(environment: DatabaseEnvironment, work: (Connection) -> T): T =
        environment.useConnection { connection ->
            connection.autoCommit = false
            try {
                // SET TRANSACTION must be the first statement of its transaction, so whatever the
                // connection may have started before being handed over is ended first.
                connection.rollback()
                if (environment.settings.type != EnvironmentType.MSSQL) {
                    connection.createStatement().use { statement ->
                        statement.execute("SET TRANSACTION READ ONLY")
                    }
                }
                work(connection)
            } finally {
                // A read-only transaction is ended, never committed.
                connection.rollback()
            }
        }
}
