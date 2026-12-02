package cz.lubos.mcphub.database

import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.entra.EntraAccount
import cz.lubos.mcphub.entra.EntraResource
import java.io.PrintWriter
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLFeatureNotSupportedException
import java.util.Properties
import java.util.logging.Logger
import javax.sql.DataSource

/**
 * Hands the pool connections signed in with the account's current access token. PostgreSQL takes the
 * token as the password of a named role; SQL Server takes it as an access token of its own and reads
 * the user from it. Every connection is tagged with the signed-in user, because the database user is
 * often a group and would not say who connected.
 */
class EntraConnectionSource(
    private val url: String,
    /** The PostgreSQL role to sign in as; SQL Server needs none. */
    private val username: String?,
    private val entraAccount: EntraAccount,
    private val driverProperties: Map<String, String>,
    private val type: EnvironmentType = EnvironmentType.POSTGRESQL,
) : DataSource {

    private var logWriter: PrintWriter? = null
    private var loginTimeoutSeconds = 0

    override fun getConnection(): Connection {
        val properties = Properties().apply { driverProperties.forEach(::setProperty) }
        when (type) {
            EnvironmentType.MSSQL -> {
                val token = entraAccount.accessToken(EntraResource.AZURE_SQL)
                properties.setProperty("accessToken", token.accessToken)
                properties.setProperty("applicationName", applicationName(token.user))
            }
            else -> {
                val token = entraAccount.accessToken(EntraResource.OPEN_SOURCE_DATABASES)
                properties.setProperty("user", requireNotNull(username) { "Signing in to $type with Entra needs the role as username." })
                properties.setProperty("password", token.accessToken)
                properties.setProperty("ApplicationName", applicationName(token.user))
            }
        }
        return DriverManager.getConnection(url, properties)
    }

    override fun getConnection(username: String?, password: String?): Connection =
        throw SQLFeatureNotSupportedException("This data source signs in with an Entra access token only.")

    override fun getLogWriter(): PrintWriter? = logWriter

    override fun setLogWriter(out: PrintWriter?) {
        logWriter = out
    }

    override fun setLoginTimeout(seconds: Int) {
        loginTimeoutSeconds = seconds
    }

    override fun getLoginTimeout(): Int = loginTimeoutSeconds

    override fun getParentLogger(): Logger = throw SQLFeatureNotSupportedException()

    override fun <T : Any?> unwrap(iface: Class<T>): T =
        if (iface.isInstance(this)) iface.cast(this) else throw SQLFeatureNotSupportedException("Not a wrapper of $iface")

    override fun isWrapperFor(iface: Class<*>): Boolean = iface.isInstance(this)

    companion object {
        fun applicationName(user: String) = "mcp-hub/$user"
    }
}
