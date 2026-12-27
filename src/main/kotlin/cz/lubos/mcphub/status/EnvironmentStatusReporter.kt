package cz.lubos.mcphub.status

import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.database.DatabaseEnvironment
import cz.lubos.mcphub.database.PoolUsage
import cz.lubos.mcphub.entra.EntraAccount
import cz.lubos.mcphub.entra.EntraAccountRegistry
import cz.lubos.mcphub.entra.EntraAccountState
import cz.lubos.mcphub.entra.PgpassExport
import cz.lubos.mcphub.mcp.OfferedToolState
import cz.lubos.mcphub.mcp.RemoteMcpServer
import cz.lubos.mcphub.target.ConnectionProbe
import cz.lubos.mcphub.target.ConnectionState
import cz.lubos.mcphub.target.EnvironmentAvailability
import cz.lubos.mcphub.target.ProbeTarget
import cz.lubos.mcphub.target.TargetRegistry
import cz.lubos.mcphub.target.Unavailability
import org.springframework.stereotype.Component

data class EnvironmentView(
    val name: String,
    val description: String,
    val type: EnvironmentType,
    val state: ConnectionState,
    val since: String,
    val lastError: String?,
    /** Set while the environment is up but lacks something the tools need. */
    val note: String?,
    /** Null for an MCP server, where [tools] says how much a client can do. */
    val readOnly: Boolean?,
    /** How many tools of an MCP server are enabled; null for every other type and until the server was reached. */
    val tools: ToolCountView?,
    val pool: PoolUsage?,
    /** Present when the environment signs in with Microsoft Entra ID. */
    val entra: EntraAccountView?,
    /** Present once the database refused the credentials and the hub stopped signing in. */
    val credentialRefusal: CredentialRefusalView?,
    /** What an MCP server tells its clients about using its tools; null for every other type. */
    val instructions: String?,
    /** What the user says the environment belongs to, such as prod. */
    val tags: List<String>,
)

/** A configured environment clients cannot use. */
data class UnavailableEnvironmentView(
    val name: String,
    val description: String,
    val type: EnvironmentType,
    val tags: List<String>,
    val unavailability: Unavailability,
)

data class ToolCountView(
    val enabled: Int,
    /** Every tool the server offers, enabled or not. */
    val offered: Int,
)

data class CredentialRefusalView(
    val refusedAt: String,
    val reason: String,
)

data class EntraAccountView(
    val account: String,
    val state: EntraAccountState,
    val user: String?,
    val signedInSince: String?,
    val accessTokenValidUntil: String?,
    val lastRefresh: String?,
    val lastError: String?,
    /** Present when the account writes its token to a PostgreSQL password file. */
    val passwordFile: PasswordFileView?,
)

data class PasswordFileView(
    val path: String,
    val lastWritten: String?,
    val lastError: String?,
)

/** One description of what the hub is connected to, shared by the MCP tool and the status page. */
@Component
class EnvironmentStatusReporter(
    private val registries: List<TargetRegistry>,
    private val connectionProbe: ConnectionProbe,
    private val entraAccountRegistry: EntraAccountRegistry,
    private val pgpassExport: PgpassExport,
    private val hubProperties: HubProperties,
    private val environmentAvailability: EnvironmentAvailability,
) {

    /** The environments clients can use. */
    fun report(): List<EnvironmentView> =
        registries.flatMap(TargetRegistry::targets).filter { environmentAvailability.isAvailable(it.name) }.map(::describe)

    /** The others, in the order of the configuration. */
    fun unavailableEnvironments(): List<UnavailableEnvironmentView> =
        hubProperties.environments.mapNotNull { (name, environment) ->
            environmentAvailability.unavailability(name)?.let { unavailability ->
                UnavailableEnvironmentView(name, environment.description, environment.type, environment.tags, unavailability)
            }
        }

    fun entraAccounts(): List<EntraAccountView> = entraAccountRegistry.all().map(::describe)

    private fun describe(target: ProbeTarget): EnvironmentView {
        val status = checkNotNull(connectionProbe.statusOf(target.name)) {
            "No connection status was recorded for ${target.name}"
        }
        return EnvironmentView(
            name = target.name,
            description = target.description,
            type = target.type,
            state = status.connectionState,
            since = status.since.toString(),
            lastError = status.lastError,
            note = status.note,
            readOnly = target.readOnly,
            tools = (target as? RemoteMcpServer)?.tools?.let { offered ->
                ToolCountView(enabled = offered.count { it.state == OfferedToolState.Enabled }, offered = offered.size)
            },
            // Only a pooled target has a pool; everything else reports none rather than zeros.
            pool = when (target) {
                is DatabaseEnvironment -> target.poolUsage()
                else -> null
            },
            entra = (target as? DatabaseEnvironment)?.entraAccount?.let(::describe),
            credentialRefusal = target.credentialRefusal()?.let { refusal ->
                CredentialRefusalView(refusal.refusedAt.toString(), refusal.reason)
            },
            instructions = (target as? RemoteMcpServer)?.instructions,
            tags = target.tags,
        )
    }

    private fun describe(account: EntraAccount): EntraAccountView {
        val status = account.status()
        return EntraAccountView(
            account = account.name,
            state = status.state,
            user = status.user,
            signedInSince = status.signedInSince?.toString(),
            accessTokenValidUntil = status.accessTokenValidUntil?.toString(),
            lastRefresh = status.lastRefresh?.toString(),
            lastError = status.lastError,
            passwordFile = pgpassExport.status(account.name)?.let { file ->
                PasswordFileView(file.path, file.lastWritten?.toString(), file.lastError)
            },
        )
    }
}
