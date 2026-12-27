package cz.lubos.mcphub.database

import com.zaxxer.hikari.HikariDataSource
import cz.lubos.mcphub.config.EnvironmentSettings
import cz.lubos.mcphub.entra.EntraAccount
import cz.lubos.mcphub.target.ProbeTarget
import cz.lubos.mcphub.config.EnvironmentType
import java.sql.Connection
import java.sql.SQLException

class DatabaseEnvironment(
    val settings: EnvironmentSettings,
    val dataSource: HikariDataSource,
    /** Set when the environment signs in with Microsoft Entra ID instead of a password. */
    val entraAccount: EntraAccount? = null,
    /** Set when the environment signs in with a password, which too many failed attempts would lock. */
    val credentialGuard: CredentialGuard? = null,
) : ProbeTarget, AutoCloseable {

    override val name: String get() = settings.name
    override val description: String get() = settings.description
    override val type: EnvironmentType get() = settings.type
    override val readOnly: Boolean get() = settings.readOnly
    override val tags: List<String> get() = settings.tags

    override fun checkReachable(): String? {
        val validationTimeoutSeconds = settings.pool.validationTimeoutSeconds.toInt()
        openConnection().use { connection ->
            if (!connection.isValid(validationTimeoutSeconds)) {
                throw SQLException("Connection did not answer within $validationTimeoutSeconds s")
            }
        }
        return null
    }

    /** The one way to a connection, so that a missing Entra sign-in fails at once rather than after the pool timeout. */
    fun openConnection(): Connection {
        entraAccount?.requireSignedIn()
        credentialGuard?.requireNotRefused()
        return try {
            dataSource.connection
        } catch (failure: SQLException) {
            // The pool retries until its timeout and then reports only that; a refusal meanwhile is the real reason.
            credentialGuard?.requireNotRefused()
            throw failure
        }
    }

    /**
     * Runs [work] on a connection of the pool and gives it back. SQL Server keeps USE, SET and EXECUTE AS
     * on the connection past a rollback, so there a connection whose session the work changed, or whose
     * session can no longer be read, is closed instead of going back to the pool for the next caller.
     */
    fun <T> useConnection(work: (Connection) -> T): T {
        val connection = openConnection()
        val stateBefore = if (type == EnvironmentType.MSSQL) MssqlSessionState.readOrNull(connection) else null
        try {
            return work(connection)
        } finally {
            if (type == EnvironmentType.MSSQL && (stateBefore == null || MssqlSessionState.readOrNull(connection) != stateBefore)) {
                // Hikari closes a borrowed connection it evicts at once; closing it again would fail inside Hikari.
                dataSource.evictConnection(connection)
            } else {
                connection.close()
            }
        }
    }

    override fun credentialRefusal(): CredentialRefusal? = credentialGuard?.refusal()

    override fun allowOneSignInAttempt() {
        credentialGuard?.allowOneAttempt()
    }

    override fun becameUnavailable() {
        dataSource.minimumIdle = 0
        dataSource.hikariPoolMXBean?.softEvictConnections()
    }

    override fun becameAvailable() {
        dataSource.minimumIdle = settings.pool.minimumIdle
    }

    fun poolUsage(): PoolUsage? =
        dataSource.hikariPoolMXBean?.let { poolMXBean ->
            PoolUsage(
                active = poolMXBean.activeConnections,
                idle = poolMXBean.idleConnections,
                total = poolMXBean.totalConnections,
            )
        }

    override fun close() = dataSource.close()
}

data class PoolUsage(
    val active: Int,
    val idle: Int,
    val total: Int,
)
