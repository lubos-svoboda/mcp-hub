package cz.lubos.mcphub.entra

import cz.lubos.mcphub.config.EntraAccountProperties
import org.slf4j.LoggerFactory
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

enum class EntraAccountState {
    SIGNED_OUT,
    SIGNED_IN,

    /** Entra refused the refresh token, for example after its sign-in frequency ran out. */
    SIGN_IN_REQUIRED,
}

data class EntraAccountStatus(
    val state: EntraAccountState,
    val user: String? = null,
    val signedInSince: Instant? = null,
    val accessTokenValidUntil: Instant? = null,
    val lastRefresh: Instant? = null,
    val lastError: String? = null,
)

/**
 * One signed-in identity and its current access token. Every new database connection asks for the
 * token here; an established connection keeps working after the token expires, because the server
 * checks the token only when a connection signs in.
 */
class EntraAccount(
    val name: String,
    private val properties: EntraAccountProperties,
    private val tokenClient: EntraTokenClient,
    private val statusPageUrl: String,
    private val clock: Clock = Clock.systemUTC(),
) {

    private val logger = LoggerFactory.getLogger(this.javaClass)
    private val lock = Any()

    /** One token per resource; the sign-in brings the first, the others are fetched when first asked for. */
    private val tokens = ConcurrentHashMap<EntraResource, EntraToken>()

    /**
     * Resources whose renewal failed last time. Every waiting connection tries again, so only the first failure
     * and the recovery are logged. Guarded by [lock].
     */
    private val failingRenewals = mutableSetOf<EntraResource>()

    @Volatile
    private var status = EntraAccountStatus(EntraAccountState.SIGNED_OUT)

    fun status(): EntraAccountStatus = status

    fun authorizationUrl(redirectUri: String, state: String, codeChallenge: String): URI =
        tokenClient.authorizationUrl(redirectUri, state, codeChallenge, properties.expectedUser)

    fun completeSignIn(code: String, redirectUri: String, codeVerifier: String) {
        synchronized(lock) {
            val signedIn = try {
                tokenClient.redeemCode(code, redirectUri, codeVerifier)
            } catch (failure: Exception) {
                status = status.copy(lastError = "Sign-in failed: ${failure.message}")
                throw failure
            }
            refuseUnexpected(signedIn)

            tokens.clear()
            failingRenewals.clear()
            tokens[EntraResource.OPEN_SOURCE_DATABASES] = signedIn
            status = EntraAccountStatus(
                state = EntraAccountState.SIGNED_IN,
                user = signedIn.user,
                signedInSince = clock.instant(),
                accessTokenValidUntil = signedIn.expiresAt,
            )
            logger.info("Entra account {} signed in as {} in tenant {}", name, signedIn.user, signedIn.tenantId)
        }
    }

    fun recordSignInFailure(reason: String) {
        status = status.copy(lastError = "Sign-in failed: $reason")
        logger.warn("Entra account {} could not sign in: {}", name, reason)
    }

    /** Fails at once when nobody is signed in, so a caller does not wait for a pool that cannot connect. */
    fun requireSignedIn() {
        if (tokens.isEmpty()) {
            throw EntraSignInRequiredException(signInRequiredMessage())
        }
    }

    /**
     * The token a new connection to [resource] signs in with, renewed shortly before it runs out. A
     * resource asked for the first time gets its token from the sign-in already made.
     */
    fun accessToken(resource: EntraResource = EntraResource.OPEN_SOURCE_DATABASES): EntraToken {
        tokens[resource]?.takeIf(::isFresh)?.let { return it }
        synchronized(lock) {
            if (tokens.isEmpty()) {
                throw EntraSignInRequiredException(signInRequiredMessage())
            }
            val current = tokens[resource]
            if (current != null && isFresh(current)) {
                return current
            }
            return renew(resource, current)
        }
    }

    fun signOut() {
        synchronized(lock) {
            tokenClient.forget()
            tokens.clear()
            status = EntraAccountStatus(EntraAccountState.SIGNED_OUT)
            logger.info("Entra account {} signed out", name)
        }
    }

    private fun renew(resource: EntraResource, current: EntraToken?): EntraToken =
        try {
            tokenClient.refresh(resource).also { renewed ->
                tokens[resource] = renewed
                status = status.copy(
                    // The token that lasts longest, so that an account used for one resource only shows that one's.
                    accessTokenValidUntil = tokens.values.maxOf(EntraToken::expiresAt),
                    lastRefresh = clock.instant(),
                    lastError = null,
                )
                if (failingRenewals.remove(resource)) {
                    logger.info("Entra account {} renews its {} access token again", name, resource)
                }
                logger.debug("Entra account {} renewed its {} access token until {}", name, resource, renewed.expiresAt)
            }
        } catch (failure: EntraSignInRequiredException) {
            tokens.clear()
            status = status.copy(
                state = EntraAccountState.SIGN_IN_REQUIRED,
                accessTokenValidUntil = null,
                lastError = failure.message,
            )
            logger.warn("Entra account {} must sign in again: {}", name, failure.message)
            throw EntraSignInRequiredException(signInRequiredMessage(), failure)
        } catch (failure: Exception) {
            // Entra may be unreachable for a moment; the token still in hand serves until it expires.
            status = status.copy(lastError = "Refresh failed: ${failure.message}")
            if (failingRenewals.add(resource)) {
                logger.warn("Entra account {} could not renew its {} access token: {}", name, resource, failure.message)
            }
            when {
                current != null && current.expiresAt.isAfter(clock.instant()) -> current
                current == null -> throw IllegalStateException(
                    "Entra account $name could not get an access token for $resource: ${failure.message}",
                    failure,
                )
                else -> throw IllegalStateException("Entra account $name could not renew its expired access token: ${failure.message}", failure)
            }
        }

    private fun refuseUnexpected(signedIn: EntraToken) {
        val reason = when {
            !signedIn.tenantId.equals(properties.tenantId, ignoreCase = true) ->
                "the sign-in belongs to tenant ${signedIn.tenantId}, not to ${properties.tenantId}"
            properties.expectedUser != null && !signedIn.user.equals(properties.expectedUser, ignoreCase = true) ->
                "${signedIn.user} signed in, but the account expects ${properties.expectedUser}"
            else -> return
        }
        tokenClient.forget()
        tokens.clear()
        status = EntraAccountStatus(EntraAccountState.SIGNED_OUT, lastError = "Sign-in refused: $reason")
        logger.warn("Entra account {} refused a sign-in: {}", name, reason)
        throw IllegalArgumentException("Entra account $name refused the sign-in: $reason.")
    }

    private fun isFresh(candidate: EntraToken) = candidate.expiresAt.isAfter(clock.instant().plus(RENEWAL_MARGIN))

    private fun signInRequiredMessage(): String {
        val reason = status.lastError?.let { " Last error: $it" } ?: ""
        return when (status.state) {
            EntraAccountState.SIGN_IN_REQUIRED -> "Entra account $name must sign in again at $statusPageUrl.$reason"
            else -> "Entra account $name is not signed in; sign in at $statusPageUrl."
        }
    }

    private companion object {
        /** A connection may take seconds to sign in; a token about to expire could run out on the way. */
        val RENEWAL_MARGIN: Duration = Duration.ofMinutes(5)
    }
}
