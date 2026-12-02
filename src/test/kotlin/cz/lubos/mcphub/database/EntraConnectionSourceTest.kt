package cz.lubos.mcphub.database

import cz.lubos.mcphub.config.EntraAccountProperties
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.entra.EntraAccount
import cz.lubos.mcphub.entra.EntraResource
import cz.lubos.mcphub.support.FakeEntraTokenClient
import cz.lubos.mcphub.support.FakeEntraTokenClient.Companion.TENANT_ID
import cz.lubos.mcphub.support.FakeEntraTokenClient.Companion.USER
import cz.lubos.mcphub.support.MutableClock
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.sql.Connection
import java.sql.Driver
import java.sql.DriverManager
import java.sql.DriverPropertyInfo
import java.sql.SQLFeatureNotSupportedException
import java.util.Properties
import java.util.logging.Logger

/**
 * A real Azure SQL Database cannot take part in a test, so a driver standing in for it records what a
 * connection is opened with. What matters is how the token reaches the driver, which differs from PostgreSQL.
 */
class EntraConnectionSourceTest {

    private val clock = MutableClock()
    private val tokenClient = FakeEntraTokenClient(clock)
    private val account = EntraAccount("WORK", EntraAccountProperties(tenantId = TENANT_ID), tokenClient, "http://localhost:8282/status", clock)
        .apply { completeSignIn("code", "http://localhost:8282/entra/callback", "verifier") }
    private val driver = RecordingDriver().also(DriverManager::registerDriver)

    @AfterEach
    fun deregister() = DriverManager.deregisterDriver(driver)

    @Test
    fun `SQL Server gets the Azure SQL token as its access token, with no user or password`() {
        tokenClient.nextAccessToken = "azure-sql-token"

        EntraConnectionSource("jdbc:recording:mssql", null, account, mapOf("loginTimeout" to "5"), EnvironmentType.MSSQL).connection

        val properties = driver.properties.single()
        assertThat(properties.getProperty("accessToken")).isEqualTo("azure-sql-token")
        assertThat(properties.getProperty("applicationName")).isEqualTo("mcp-hub/$USER")
        assertThat(properties.getProperty("loginTimeout")).isEqualTo("5")
        assertThat(properties.getProperty("user")).isNull()
        assertThat(properties.getProperty("password")).isNull()
        assertThat(tokenClient.refreshedResources).containsExactly(EntraResource.AZURE_SQL)
    }

    @Test
    fun `PostgreSQL gets the token of the sign-in as the password of its role`() {
        EntraConnectionSource("jdbc:recording:postgres", "app_readers", account, emptyMap(), EnvironmentType.POSTGRESQL).connection

        val properties = driver.properties.single()
        assertThat(properties.getProperty("user")).isEqualTo("app_readers")
        assertThat(properties.getProperty("password")).isEqualTo("first-access-token")
        assertThat(properties.getProperty("accessToken")).isNull()
        assertThat(tokenClient.refreshedResources).isEmpty()
    }

    private class RecordingDriver : Driver {
        val properties = mutableListOf<Properties>()

        override fun connect(url: String, info: Properties): Connection? {
            if (!acceptsURL(url)) return null
            properties += info
            return java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Connection::class.java)) { _, _, _ -> null } as Connection
        }

        override fun acceptsURL(url: String) = url.startsWith("jdbc:recording:")
        override fun getPropertyInfo(url: String, info: Properties): Array<DriverPropertyInfo> = emptyArray()
        override fun getMajorVersion() = 1
        override fun getMinorVersion() = 0
        override fun jdbcCompliant() = false
        override fun getParentLogger(): Logger = throw SQLFeatureNotSupportedException()
    }
}
