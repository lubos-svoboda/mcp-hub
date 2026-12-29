package cz.lubos.mcphub.entra

import cz.lubos.mcphub.config.EntraAccountProperties
import cz.lubos.mcphub.support.FakeEntraTokenClient
import cz.lubos.mcphub.support.FakeEntraTokenClient.Companion.TENANT_ID
import cz.lubos.mcphub.support.FakeEntraTokenClient.Companion.USER
import cz.lubos.mcphub.support.MutableClock
import cz.lubos.mcphub.support.loggedDuring
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.time.Duration

class EntraAccountTest {

    private val clock = MutableClock()
    private val tokenClient = FakeEntraTokenClient(clock)

    @Test
    fun `an account nobody signed in to refuses at once and says where to sign in`() {
        val account = account()

        val failure = assertThrows<EntraSignInRequiredException> { account.accessToken() }

        assertThat(failure.message).isEqualTo("Entra account WORK is not signed in; sign in at http://localhost:8282/status.")
        assertThat(account.status().state).isEqualTo(EntraAccountState.SIGNED_OUT)
    }

    @Test
    fun `a sign-in records who signed in and until when the token holds`() {
        val account = account()

        account.completeSignIn("code", REDIRECT_URI, "verifier")

        val status = account.status()
        assertThat(status.state).isEqualTo(EntraAccountState.SIGNED_IN)
        assertThat(status.user).isEqualTo(USER)
        assertThat(status.signedInSince).isEqualTo(clock.now)
        assertThat(status.accessTokenValidUntil).isEqualTo(clock.now.plus(Duration.ofMinutes(60)))
        assertThat(tokenClient.redeemedCodeVerifier).isEqualTo("verifier")
    }

    /** Azure SQL accepts tokens for another resource than Azure PostgreSQL; the same sign-in yields both. */
    @Test
    fun `a token for Azure SQL comes from the sign-in already made and is kept apart`() {
        val account = signedIn()
        tokenClient.nextAccessToken = "azure-sql-token"

        val azureSql = account.accessToken(EntraResource.AZURE_SQL)
        val again = account.accessToken(EntraResource.AZURE_SQL)

        assertThat(azureSql.accessToken).isEqualTo("azure-sql-token")
        assertThat(again.accessToken).isEqualTo("azure-sql-token")
        assertThat(account.accessToken().accessToken).isEqualTo("first-access-token")
        assertThat(tokenClient.refreshedResources).containsExactly(EntraResource.AZURE_SQL)
    }

    /** An account used for Azure SQL alone never renews the token of the sign-in, so the status shows the one in use. */
    @Test
    fun `the status shows until when the longest held token lasts`() {
        val account = signedIn()
        clock.advance(Duration.ofMinutes(56))

        account.accessToken(EntraResource.AZURE_SQL)

        assertThat(account.status().accessTokenValidUntil).isEqualTo(clock.now.plus(Duration.ofMinutes(60)))
    }

    @Test
    fun `a first token for Azure SQL that Entra cannot issue says so`() {
        val account = signedIn()
        tokenClient.refreshFailure = IOException("login.microsoftonline.com unreachable")

        val failure = assertThrows<IllegalStateException> { account.accessToken(EntraResource.AZURE_SQL) }

        assertThat(failure.message).isEqualTo("Entra account WORK could not get an access token for AZURE_SQL: login.microsoftonline.com unreachable")
    }

    @Test
    fun `signing out forgets the tokens of every resource`() {
        val account = signedIn()
        account.accessToken(EntraResource.AZURE_SQL)

        account.signOut()

        assertThrows<EntraSignInRequiredException> { account.accessToken(EntraResource.AZURE_SQL) }
    }

    @Test
    fun `a fresh token is reused and one about to expire is renewed`() {
        val account = signedIn()

        clock.advance(Duration.ofMinutes(50))
        assertThat(account.accessToken().accessToken).isEqualTo("first-access-token")
        assertThat(tokenClient.refreshCount).isZero()

        tokenClient.nextAccessToken = "second-access-token"
        clock.advance(Duration.ofMinutes(6))
        assertThat(account.accessToken().accessToken).isEqualTo("second-access-token")
        assertThat(tokenClient.refreshCount).isEqualTo(1)
        assertThat(account.status().lastRefresh).isEqualTo(clock.now)
        assertThat(account.status().accessTokenValidUntil).isEqualTo(clock.now.plus(Duration.ofMinutes(60)))
    }

    @Test
    fun `a refused refresh token asks for a new sign-in and keeps the reason`() {
        val account = signedIn()
        tokenClient.refreshFailure = EntraSignInRequiredException("Entra asks for a new sign-in (invalid_grant): expired")
        clock.advance(Duration.ofMinutes(58))

        val failure = assertThrows<EntraSignInRequiredException> { account.accessToken() }

        assertThat(failure.message).startsWith("Entra account WORK must sign in again at http://localhost:8282/status.")
        assertThat(failure.message).contains("invalid_grant")
        assertThat(account.status().state).isEqualTo(EntraAccountState.SIGN_IN_REQUIRED)
        assertThrows<EntraSignInRequiredException> { account.requireSignedIn() }
    }

    /** Entra may be out of reach for a moment; that alone must not cut off an account whose token still holds. */
    @Test
    fun `an unreachable Entra keeps the valid token in use and fails only once it has expired`() {
        val account = signedIn()
        tokenClient.refreshFailure = IOException("Connection reset")
        clock.advance(Duration.ofMinutes(57))

        assertThat(account.accessToken().accessToken).isEqualTo("first-access-token")
        assertThat(account.status().state).isEqualTo(EntraAccountState.SIGNED_IN)
        assertThat(account.status().lastError).contains("Connection reset")

        clock.advance(Duration.ofMinutes(4))
        val failure = assertThrows<IllegalStateException> { account.accessToken() }
        assertThat(failure.message).contains("expired access token")
    }

    @Test
    fun `an outage of Entra is logged once and its end once, however often a connection asks`() {
        val account = signedIn()
        clock.advance(Duration.ofMinutes(61))

        val lines = loggedDuring {
            repeat(2) {
                tokenClient.refreshFailure = IOException("login.microsoftonline.com unreachable")
                repeat(5) { assertThrows<IllegalStateException> { account.accessToken() } }
                tokenClient.refreshFailure = null
                account.accessToken()
                clock.advance(Duration.ofMinutes(61))
            }
        }

        val failed = "Entra account WORK could not renew its OPEN_SOURCE_DATABASES access token: login.microsoftonline.com unreachable"
        val recovered = "Entra account WORK renews its OPEN_SOURCE_DATABASES access token again"
        assertThat(lines).containsExactly(failed, recovered, failed, recovered)
    }

    @Test
    fun `a sign-in into another tenant is refused and forgotten`() {
        val account = account()
        tokenClient.tenantId = "11111111-1111-1111-1111-111111111111"

        val failure = assertThrows<IllegalArgumentException> { account.completeSignIn("code", REDIRECT_URI, "verifier") }

        assertThat(failure.message).contains("tenant 11111111-1111-1111-1111-111111111111")
        assertThat(account.status().state).isEqualTo(EntraAccountState.SIGNED_OUT)
        assertThat(tokenClient.forgetCount).isEqualTo(1)
        assertThrows<EntraSignInRequiredException> { account.accessToken() }
    }

    @Test
    fun `only the expected user may sign in, whatever the case of the name`() {
        val account = account(expectedUser = "You@Example.com")
        account.completeSignIn("code", REDIRECT_URI, "verifier")
        assertThat(account.status().state).isEqualTo(EntraAccountState.SIGNED_IN)

        tokenClient.user = "someone.else@example.com"
        val failure = assertThrows<IllegalArgumentException> { account.completeSignIn("code", REDIRECT_URI, "verifier") }

        assertThat(failure.message).contains("someone.else@example.com").contains("You@Example.com")
        assertThat(account.status().state).isEqualTo(EntraAccountState.SIGNED_OUT)
    }

    @Test
    fun `signing out forgets the tokens`() {
        val account = signedIn()

        account.signOut()

        assertThat(account.status().state).isEqualTo(EntraAccountState.SIGNED_OUT)
        assertThat(tokenClient.forgetCount).isEqualTo(1)
        assertThrows<EntraSignInRequiredException> { account.accessToken() }
    }

    @Test
    fun `neither the token nor the status renders the access token`() {
        val account = signedIn()

        assertThat(account.accessToken().toString()).doesNotContain("first-access-token")
        assertThat(account.status().toString()).doesNotContain("first-access-token")
    }

    private fun signedIn() = account().also { it.completeSignIn("code", REDIRECT_URI, "verifier") }

    private fun account(expectedUser: String? = null) =
        EntraAccount(
            "WORK",
            EntraAccountProperties(tenantId = TENANT_ID, expectedUser = expectedUser),
            tokenClient,
            "http://localhost:8282/status",
            clock,
        )

    private companion object {
        const val REDIRECT_URI = "http://localhost:8282/"
    }
}
