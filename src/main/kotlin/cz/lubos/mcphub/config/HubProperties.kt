package cz.lubos.mcphub.config

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("mcp-hub")
data class HubProperties(
    val probe: ProbeProperties = ProbeProperties(),
    val defaults: EnvironmentDefaults = EnvironmentDefaults(),
    val environments: Map<String, EnvironmentProperties> = emptyMap(),
    val entraAccounts: Map<String, EntraAccountProperties> = emptyMap(),
    /** Where a browser reaches the status page; messages asking for an Entra sign-in point there. */
    val statusPageUrl: String = "http://localhost:8282/status",
    /** Host names the server answers to besides localhost, 127.0.0.1 and ::1, which it always answers to. */
    val additionalAllowedHosts: List<String> = emptyList(),
    /** Asks GitHub every few hours for the latest release, so the status page can point to a newer one. */
    val updateCheck: Boolean = true,
    val jira: JiraProperties = JiraProperties(),
    val log: LogProperties = LogProperties(),
    /** Names this hub in the titles of its pages, so the windows of several hubs can be told apart. */
    val name: String? = null,
    /** Groups of environments to choose from on the status page: under each name the tags it takes. */
    val profiles: Map<String, List<String>> = emptyMap(),
    /** Where the hub keeps what was chosen on the status page. Without it the choice ends with the hub. */
    val stateDir: String? = null,
) {
    /** The environments the hub works with; the others are only configured. */
    val enabledEnvironments: Map<String, EnvironmentProperties> get() = environments.filterValues(EnvironmentProperties::enabled)

    /** Of every environment, also a disabled one: a call that names it is logged by its settings too. */
    fun resolveSettings(): Map<String, EnvironmentSettings> =
        environments.mapValues { (name, environment) -> resolveEnvironment(name, environment) }

    private fun resolveEnvironment(name: String, environment: EnvironmentProperties): EnvironmentSettings {
        require(environment.headers.isEmpty() || environment.type == EnvironmentType.MCP) {
            "Environment $name is of type ${environment.type}, which takes no headers; only an MCP server does."
        }
        require(environment.tools.isEmpty() || environment.type == EnvironmentType.MCP) {
            "Environment $name is of type ${environment.type}, which takes no tools; only an MCP server does."
        }
        val maxRows = environment.maxRows ?: defaults.maxRows
        val maxTextValueCharacters = environment.maxTextValueCharacters ?: defaults.maxTextValueCharacters
        return EnvironmentSettings(
            name = name,
            description = environment.description,
            type = environment.type,
            schema = environment.schema,
            readOnly = environment.readOnly ?: true,
            // A default above the ceiling would never apply, so a configuration that only lowers max-rows keeps working.
            defaultRows = minOf(environment.defaultRows ?: defaults.defaultRows, maxRows),
            maxRows = maxRows,
            queryTimeoutSeconds = environment.queryTimeoutSeconds ?: defaults.queryTimeoutSeconds,
            maxResponseCharacters = environment.maxResponseCharacters ?: defaults.maxResponseCharacters,
            defaultTextValueCharacters = minOf(
                environment.defaultTextValueCharacters ?: defaults.defaultTextValueCharacters,
                maxTextValueCharacters,
            ),
            maxTextValueCharacters = maxTextValueCharacters,
            defaultFormat = environment.defaultFormat ?: defaults.defaultFormat,
            maxSourceLines = environment.maxSourceLines ?: defaults.maxSourceLines,
            connectTimeoutSeconds = environment.connectTimeoutSeconds ?: defaults.connectTimeoutSeconds,
            socketReadTimeoutSeconds = environment.socketReadTimeoutSeconds ?: defaults.socketReadTimeoutSeconds,
            logContent = environment.logContent ?: defaults.logContent,
            pool = resolvePool(environment.pool),
            entraAccount = environment.entraAccount,
            tags = environment.tags,
        )
    }

    private fun resolvePool(pool: PoolProperties) =
        PoolSettings(
            maximumSize = pool.maximumSize ?: defaults.pool.maximumSize,
            minimumIdle = pool.minimumIdle ?: defaults.pool.minimumIdle,
            keepaliveSeconds = pool.keepaliveSeconds ?: defaults.pool.keepaliveSeconds,
            validationTimeoutSeconds = pool.validationTimeoutSeconds ?: defaults.pool.validationTimeoutSeconds,
        )
}

data class ProbeProperties(
    val intervalSeconds: Long = 15,
)

data class EnvironmentDefaults(
    /** Rows a query returns unless the call asks for another number, up to [maxRows]. */
    val defaultRows: Int = 500,
    val maxRows: Int = 5_000,
    val queryTimeoutSeconds: Int = 60,
    val maxResponseCharacters: Int = 100_000,
    /** Length a text value is shortened to unless the call asks for another, up to [maxTextValueCharacters]. */
    val defaultTextValueCharacters: Int = 200,
    val maxTextValueCharacters: Int = 4_000,
    /** Format of a query answer unless the call asks for another. */
    val defaultFormat: QueryFormat = QueryFormat.JSON,
    /** Source is paged by line, the unit ALL_SOURCE itself is stored in. */
    val maxSourceLines: Int = 1_000,
    val connectTimeoutSeconds: Int = 10,
    val socketReadTimeoutSeconds: Int = 120,
    /**
     * Whether the log has the content of the calls: their arguments, the errors and what a write changed.
     * Without it the log has only the size of each.
     */
    val logContent: Boolean = true,
    val pool: PoolDefaults = PoolDefaults(),
)

data class PoolDefaults(
    val maximumSize: Int = 5,
    val minimumIdle: Int = 1,
    val keepaliveSeconds: Long = 120,
    val validationTimeoutSeconds: Long = 5,
)

enum class EnvironmentType {
    ORACLE,
    POSTGRESQL,
    GRAFANA,
    HARBOR,
    ARTIFACTORY,
    JIRA,

    /** Microsoft SQL Server and Azure SQL Database, which speak the same protocol and SQL. */
    MSSQL,

    /** Another MCP server, whose tools the hub publishes as its own and passes the calls on. */
    MCP,
    ;

    val isDatabase: Boolean get() = this == ORACLE || this == POSTGRESQL || this == MSSQL
}

enum class QueryFormat {
    JSON,

    /** Token-Oriented Object Notation: the column names once, then one comma-separated line per row. */
    TOON,
    ;

    companion object {
        /** A missing request takes the environment's default. */
        fun requested(format: String?, default: QueryFormat): QueryFormat =
            format?.let { requested ->
                entries.firstOrNull { it.name.equals(requested, ignoreCase = true) }
                    ?: throw IllegalArgumentException("format must be json or toon, not $requested.")
            } ?: default
    }
}

enum class AuthenticationMethod {
    PASSWORD,

    /** A Microsoft Entra ID access token instead of a password, obtained by signing in on the status page. */
    ENTRA,
}

/**
 * One identity signed in to Microsoft Entra ID. Every environment naming it shares the sign-in,
 * so several databases reached as the same person need only one.
 */
data class EntraAccountProperties(
    /** The directory the account belongs to; a sign-in into any other is refused. */
    val tenantId: String,
    /** The application signing in. The default is the public client of the Azure CLI, known to every tenant. */
    val clientId: String = AZURE_CLI_CLIENT_ID,
    /** When set, a sign-in by anybody else is refused, so one account cannot stand in for another. */
    val expectedUser: String? = null,
    /**
     * Optional PostgreSQL password file the account's current token is written to, so that psql, an IDE
     * or another client reaches the same databases without a sign-in of its own. Off when left out.
     */
    val pgpassFile: String? = null,
) {
    companion object {
        const val AZURE_CLI_CLIENT_ID = "04b07795-8ddb-461a-bbee-02f9e1bf7b46"
    }
}

/**
 * The folder Jira attachments pass through, shared by every Jira environment. Without [attachmentDir]
 * the attachment tools are off and everything else works.
 */
data class JiraProperties(
    /** Where the hub reads files to upload and writes downloaded ones; inside a container, the path there. */
    val attachmentDir: String? = null,
    /**
     * The same folder as the clients see it, when they see it under another path, as a client on the
     * host does while the hub runs in Docker. Paths in answers use it, and paths under it are accepted.
     */
    val clientAttachmentDir: String? = null,
    /** Neither a download nor an upload may be larger. */
    val maxAttachmentBytes: Long = 50L * 1024 * 1024,
    /** Downloaded files older than this are deleted; nothing tells the hub when a client is done reading one. */
    val downloadRetentionHours: Long = 24,
)

/**
 * How many lines of the log the hub keeps in memory for the status pages. Older lines, and every line
 * from before the last start, are in the container's log only.
 */
data class LogProperties(
    /** The whole log, shown on its own page. */
    val lines: Int = 50_000,
    /** Each environment's lines, shown on its detail; kept apart so a busy environment cannot push out a quiet one's. */
    val environmentLines: Int = 5_000,
)

/**
 * One configured environment of any kind. A null value among the overridable settings means
 * "not overridden" and is filled in from [EnvironmentDefaults]; it never means "unknown".
 *
 * Which credential fields are required depends on [type], so they are nullable here and checked
 * where the environment is built: a database needs a username and a password, Grafana a token.
 */
data class EnvironmentProperties(
    val description: String,
    /** Required: it selects how the environment is reached, so it is never guessed from the name. */
    val type: EnvironmentType,
    val url: String,
    val username: String? = null,
    val password: String? = null,
    val token: String? = null,
    /**
     * PEM file with the certificates the HTTPS endpoint of anything but a database is trusted by, replacing
     * the JVM's default authorities for that instance only. Databases configure TLS in their URL.
     */
    val caFile: String? = null,
    /** Restricts catalog lookups to one owner. Null means every schema the account can see. */
    val schema: String? = null,
    /** The Harbor project the tools work in and the probe checks the token against; required for HARBOR only. */
    val project: String? = null,
    /** Keys of the Jira projects the writing tools may change; required for a writable JIRA environment only. */
    val projects: List<String> = emptyList(),
    /** Sent with every request to an MCP server, which tells what it asks for, such as a key; for MCP only. */
    val headers: Map<String, String> = emptyMap(),
    /**
     * The tools of an MCP server the hub publishes, by the names the server gives them, where * stands for any
     * characters; for MCP only. None is published without it.
     */
    val tools: List<String> = emptyList(),
    /** Left out, the environment is read-only. An MCP server takes [tools] instead. */
    val readOnly: Boolean? = null,
    val defaultRows: Int? = null,
    val maxRows: Int? = null,
    val queryTimeoutSeconds: Int? = null,
    val maxResponseCharacters: Int? = null,
    val defaultTextValueCharacters: Int? = null,
    val maxTextValueCharacters: Int? = null,
    val defaultFormat: QueryFormat? = null,
    val maxSourceLines: Int? = null,
    val connectTimeoutSeconds: Int? = null,
    val socketReadTimeoutSeconds: Int? = null,
    val logContent: Boolean? = null,
    val pool: PoolProperties = PoolProperties(),
    val authentication: AuthenticationMethod = AuthenticationMethod.PASSWORD,
    /** The entry under `mcp-hub.entra-accounts` to sign in with; required with [AuthenticationMethod.ENTRA] only. */
    val entraAccount: String? = null,
    /** False keeps the environment in the configuration without using it; its variables need not be defined then. */
    val enabled: Boolean = true,
    /** What the environment belongs to, such as prod; profiles are made of them. */
    val tags: List<String> = emptyList(),
) {
    fun requireUsername(environmentName: String): String = checkNotNull(username) {
        "Environment $environmentName is a $type database and needs a username."
    }

    fun requirePassword(environmentName: String): String = checkNotNull(password) {
        "Environment $environmentName is a $type database and needs a password."
    }

    fun requireToken(environmentName: String): String = checkNotNull(token) {
        "Environment $environmentName is a $type instance and needs a token."
    }

    fun requireProject(environmentName: String): String = checkNotNull(project) {
        "Environment $environmentName is a Harbor registry and needs the project its tools work in."
    }

    override fun toString() =
        "EnvironmentProperties(description=$description, type=$type, readOnly=$readOnly, authentication=$authentication)"
}

data class PoolProperties(
    val maximumSize: Int? = null,
    val minimumIdle: Int? = null,
    val keepaliveSeconds: Long? = null,
    val validationTimeoutSeconds: Long? = null,
)

/**
 * Fully resolved environment. Deliberately carries no URL and no credentials, so
 * neither can reach a tool response, a status report or a log line.
 */
data class EnvironmentSettings(
    val name: String,
    val description: String,
    val type: EnvironmentType,
    val schema: String?,
    val readOnly: Boolean,
    val defaultRows: Int,
    val maxRows: Int,
    val queryTimeoutSeconds: Int,
    val maxResponseCharacters: Int,
    val defaultTextValueCharacters: Int,
    val maxTextValueCharacters: Int,
    val defaultFormat: QueryFormat,
    val maxSourceLines: Int,
    val connectTimeoutSeconds: Int,
    val socketReadTimeoutSeconds: Int,
    val logContent: Boolean,
    val pool: PoolSettings,
    val entraAccount: String?,
    val tags: List<String>,
)

data class PoolSettings(
    val maximumSize: Int,
    val minimumIdle: Int,
    val keepaliveSeconds: Long,
    val validationTimeoutSeconds: Long,
)
