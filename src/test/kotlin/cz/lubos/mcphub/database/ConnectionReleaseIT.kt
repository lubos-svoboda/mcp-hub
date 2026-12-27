package cz.lubos.mcphub.database

import cz.lubos.mcphub.config.PoolProperties
import cz.lubos.mcphub.support.PostgresTestDatabase
import cz.lubos.mcphub.support.PostgresTestDatabase.ENVIRONMENT_NAME
import cz.lubos.mcphub.support.awaitIdle
import cz.lubos.mcphub.target.ConnectionProbe
import cz.lubos.mcphub.target.ConnectionState
import cz.lubos.mcphub.target.EnvironmentAvailability
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** An environment clients cannot use keeps no connection open, and works again once they can. */
@Tag("integration")
class ConnectionReleaseIT {

    @TempDir
    lateinit var folder: Path

    /** With an idle connection the pool would otherwise open again on its own. */
    private val hubProperties = PostgresTestDatabase.hubProperties().let { properties ->
        properties.copy(environments = properties.environments.mapValues { it.value.copy(pool = PoolProperties(minimumIdle = 1)) })
    }

    @Test
    fun `switching off closes the connections and lets a running query finish`() = withHub { registry, availability, probe ->
        probe.probeAll()
        val environment = registry.requireEnvironment(ENVIRONMENT_NAME)
        assertThat(environment.poolUsage()?.total).isPositive()

        environment.useConnection { connection ->
            availability.switchOff(ENVIRONMENT_NAME)
            connection.createStatement().use { statement ->
                assertThat(statement.executeQuery("select 1").next()).isTrue()
            }
        }
        waitUntil { environment.poolUsage()?.total == 0 }
        // The pool looks after its size on its own; it must not open a connection again.
        Thread.sleep(1_500)
        probe.probeAll()
        assertThat(environment.poolUsage()?.total).isZero()

        availability.switchOn(ENVIRONMENT_NAME)
        probe.awaitIdle()
        assertThat(probe.statusOf(ENVIRONMENT_NAME)?.connectionState).isEqualTo(ConnectionState.UP)
        environment.useConnection { assertThat(it.isValid(1)).isTrue() }
    }

    @Test
    fun `an environment switched off before the start is not connected to`() {
        withHub { _, availability, _ -> availability.switchOff(ENVIRONMENT_NAME) }

        withHub { registry, _, probe ->
            probe.probeAll()
            Thread.sleep(1_500)
            assertThat(registry.requireEnvironment(ENVIRONMENT_NAME).poolUsage()).describedAs("the pool never started").isNull()
        }
    }

    private fun withHub(test: (EnvironmentRegistry, EnvironmentAvailability, ConnectionProbe) -> Unit) {
        val properties = hubProperties.copy(stateDir = folder.toString())
        EnvironmentRegistry(properties).use { registry ->
            val availability = EnvironmentAvailability(properties)
            test(registry, availability, ConnectionProbe(listOf(registry), properties, availability))
        }
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) { "The condition was not met in time" }
            Thread.sleep(50)
        }
    }
}
