package cz.lubos.mcphub.entra

import cz.lubos.mcphub.config.EntraAccountProperties
import cz.lubos.mcphub.target.WaitingForUser
import java.net.URI
import java.time.Instant

/** An access token together with what the hub needs to know about it; the token itself is never rendered. */
class EntraToken(
    val accessToken: String,
    val expiresAt: Instant,
    /** The signed-in user as Entra names them, usually the user principal name. */
    val user: String,
    val tenantId: String,
) {
    override fun toString() = "EntraToken(user=$user, tenantId=$tenantId, expiresAt=$expiresAt)"
}

/**
 * What a token opens. One sign-in yields tokens for each: the first for the resource signed in to, the
 * others from the same refresh token, without signing in again.
 */
enum class EntraResource(val scope: String) {
    /** Azure Database for PostgreSQL and MySQL. */
    OPEN_SOURCE_DATABASES("https://ossrdbms-aad.database.windows.net/.default"),

    /** Azure SQL Database. */
    AZURE_SQL("https://database.windows.net/.default"),
}

/** Entra no longer accepts the sign-in, so only signing in again helps. */
class EntraSignInRequiredException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause), WaitingForUser

/**
 * The conversation with Entra ID for one account. Kept behind an interface because no test can sign
 * in to a real directory; everything above it is exercised with a stand-in.
 */
interface EntraTokenClient {

    fun authorizationUrl(redirectUri: String, state: String, codeChallenge: String, loginHint: String?): URI

    fun redeemCode(code: String, redirectUri: String, codeVerifier: String): EntraToken

    /**
     * A token for [resource] for the account signed in last, obtained with its refresh token. Throws
     * [EntraSignInRequiredException] when Entra refuses the refresh token.
     */
    fun refresh(resource: EntraResource = EntraResource.OPEN_SOURCE_DATABASES): EntraToken

    fun forget()
}

fun interface EntraTokenClientFactory {
    fun create(accountProperties: EntraAccountProperties): EntraTokenClient
}
