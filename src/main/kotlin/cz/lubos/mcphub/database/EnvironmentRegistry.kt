package cz.lubos.mcphub.database

import com.zaxxer.hikari.HikariDataSource
import com.zaxxer.hikari.util.DriverDataSource
import cz.lubos.mcphub.config.AuthenticationMethod
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentSettings
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.entra.EntraAccountRegistry
import cz.lubos.mcphub.entra.MsalEntraTokenClientFactory
import cz.lubos.mcphub.target.ProbeTarget
import cz.lubos.mcphub.target.TargetRegistry
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.Properties

@Component
class EnvironmentRegistry(
    hubProperties: HubProperties,
    private val entraAccountRegistry: EntraAccountRegistry =
        EntraAccountRegistry(hubProperties, MsalEntraTokenClientFactory()),
) : TargetRegistry, AutoCloseable {

    private val environmentsByName: Map<String, DatabaseEnvironment> = build(hubProperties)

    val names: Set<String> get() = environmentsByName.keys

    fun all(): Collection<DatabaseEnvironment> = environmentsByName.values

    override fun targets(): Collection<ProbeTarget> = environmentsByName.values

    fun find(environmentName: String): DatabaseEnvironment? = environmentsByName[environmentName]

    /** Fails with the list of valid names, so a caller recovers without another round trip. */
    fun requireEnvironment(environmentName: String): DatabaseEnvironment =
        environmentsByName[environmentName] ?: throw IllegalArgumentException(
            if (names.isEmpty()) {
                "No database environment is configured on this server."
            } else {
                "Unknown environment '$environmentName'. Configured environments: ${names.sorted().joinToString()}."
            },
        )

    /**
     * Closes the idle connections signed in with the account and retires the busy ones once they are
     * returned, so that nothing keeps using a sign-in that has ended.
     */
    fun evictConnectionsOf(entraAccountName: String) =
        environmentsByName.values
            .filter { it.entraAccount?.name == entraAccountName }
            .forEach { it.dataSource.hikariPoolMXBean?.softEvictConnections() }

    override fun close() = environmentsByName.values.forEach(DatabaseEnvironment::close)

    private fun build(hubProperties: HubProperties): Map<String, DatabaseEnvironment> {
        val settingsByName = hubProperties.resolveSettings()
        // Grafana environments live in the same map and are picked up by GrafanaRegistry instead.
        return hubProperties.enabledEnvironments
            .filterValues { properties -> properties.type.isDatabase }
            .mapValues { (environmentName, properties) ->
                require(properties.caFile == null) {
                    "Environment $environmentName sets ca-file, which only a Grafana, Harbor or Artifactory instance uses. " +
                        "Configure TLS for a database in its JDBC URL instead."
                }
                validateAuthentication(environmentName, properties, hubProperties)
                val settings = settingsByName.getValue(environmentName)
                val entraAccount = properties.entraAccount?.let(entraAccountRegistry::requireAccount)
                // Only a password can be locked; a refused Entra token asks for a new sign-in instead.
                val credentialGuard = CredentialGuard(environmentName, properties.type)
                    .takeIf { properties.authentication == AuthenticationMethod.PASSWORD }
                DatabaseEnvironment(
                    settings,
                    createDataSource(environmentName, properties, settings, credentialGuard),
                    entraAccount,
                    credentialGuard,
                )
            }
    }

    private fun validateAuthentication(
        environmentName: String,
        properties: EnvironmentProperties,
        hubProperties: HubProperties,
    ) {
        when (properties.authentication) {
            AuthenticationMethod.PASSWORD -> require(properties.entraAccount == null) {
                "Environment $environmentName names entra-account ${properties.entraAccount} but signs in with " +
                    "a password. Set authentication: ENTRA to sign in with that account."
            }

            AuthenticationMethod.ENTRA -> {
                require(properties.type in ENTRA_DATABASES) {
                    "Environment $environmentName is an ${properties.type} database, which cannot sign in with " +
                        "Microsoft Entra ID. Only POSTGRESQL and MSSQL environments can."
                }
                val definedAccounts = hubProperties.entraAccounts.keys.sorted().joinToString().ifEmpty { "none" }
                val accountName = requireNotNull(properties.entraAccount) {
                    "Environment $environmentName signs in with Microsoft Entra ID and needs entra-account. " +
                        "Accounts defined under mcp-hub.entra-accounts: $definedAccounts."
                }
                require(accountName in hubProperties.entraAccounts) {
                    "Environment $environmentName names entra-account $accountName, which is not defined under " +
                        "mcp-hub.entra-accounts. Defined accounts: $definedAccounts."
                }
                require(properties.password == null) {
                    "Environment $environmentName signs in with Microsoft Entra ID, so it takes no password."
                }
                // It would claim a database user the connection never signs in as.
                require(properties.type != EnvironmentType.MSSQL || properties.username == null) {
                    "Environment $environmentName signs in to Azure SQL with Microsoft Entra ID, which reads the user " +
                        "from the token, so it takes no username."
                }
            }
        }
    }

    private fun createDataSource(
        environmentName: String,
        properties: EnvironmentProperties,
        settings: EnvironmentSettings,
        credentialGuard: CredentialGuard?,
    ): HikariDataSource =
        // Connects with the first check, so an environment the user made unavailable is not connected to at all.
        HikariDataSource().apply {
            poolName = settings.name
            when (properties.authentication) {
                AuthenticationMethod.PASSWORD -> dataSource = requireNotNull(credentialGuard).guard(
                    DriverDataSource(
                        properties.url,
                        null,
                        Properties().apply { driverTimeouts(settings).forEach(::setProperty) },
                        properties.requireUsername(environmentName),
                        properties.requirePassword(environmentName),
                    ),
                )

                // The token changes every hour or so, so it cannot be a fixed password of the pool.
                AuthenticationMethod.ENTRA -> dataSource = EntraConnectionSource(
                    url = properties.url,
                    // Azure SQL takes the user from the token itself; PostgreSQL needs the role named.
                    username = if (properties.type == EnvironmentType.MSSQL) properties.username else properties.requireUsername(environmentName),
                    entraAccount = entraAccountRegistry.requireAccount(requireNotNull(properties.entraAccount)),
                    driverProperties = driverTimeouts(settings),
                    type = properties.type,
                )
            }

            // A database that cannot be reached must not stop the application from starting.
            // The pool keeps retrying on its own and ConnectionProbe reports what is wrong.
            initializationFailTimeout = -1

            maximumPoolSize = settings.pool.maximumSize
            minimumIdle = settings.pool.minimumIdle
            keepaliveTime = millis(settings.pool.keepaliveSeconds)
            validationTimeout = millis(settings.pool.validationTimeoutSeconds)
            connectionTimeout = millis(settings.connectTimeoutSeconds.toLong())
            validate()
        }

    /**
     * The two drivers disagree on both the property names and the unit: Oracle counts
     * milliseconds, PostgreSQL seconds. Values must be strings either way, because the driver
     * reads them through Properties.getProperty, which returns null for anything else.
     */
    private fun driverTimeouts(settings: EnvironmentSettings): Map<String, String> =
        when (settings.type) {
            EnvironmentType.ORACLE -> mapOf(
                "oracle.net.CONNECT_TIMEOUT" to millis(settings.connectTimeoutSeconds.toLong()).toString(),
                "oracle.jdbc.ReadTimeout" to millis(settings.socketReadTimeoutSeconds.toLong()).toString(),
            )

            EnvironmentType.POSTGRESQL -> mapOf(
                "connectTimeout" to settings.connectTimeoutSeconds.toString(),
                "socketTimeout" to settings.socketReadTimeoutSeconds.toString(),
            )

            // mssql-jdbc mixes the units: the login timeout is in seconds, the socket timeout in milliseconds.
            EnvironmentType.MSSQL -> mapOf(
                "loginTimeout" to settings.connectTimeoutSeconds.toString(),
                "socketTimeout" to millis(settings.socketReadTimeoutSeconds.toLong()).toString(),
            )

            // Unreachable: Grafana, Harbor, Artifactory, Jira and MCP environments never reach a connection pool.
            EnvironmentType.GRAFANA, EnvironmentType.HARBOR, EnvironmentType.ARTIFACTORY, EnvironmentType.JIRA, EnvironmentType.MCP ->
                error("${settings.name} is a ${settings.type} instance and has no JDBC connection.")
        }

    private fun millis(seconds: Long): Long = Duration.ofSeconds(seconds).toMillis()

    private companion object {
        /** Azure Database for PostgreSQL and Azure SQL Database accept an Entra access token. */
        val ENTRA_DATABASES = setOf(EnvironmentType.POSTGRESQL, EnvironmentType.MSSQL)
    }
}
