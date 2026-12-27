package cz.lubos.mcphub.target

import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.support.loggedDuring
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path

class EnvironmentAvailabilityTest {

    @TempDir
    lateinit var folder: Path

    private val environments = mapOf(
        "SHOP_DEV" to environment("dev"),
        "SHOP_TEST" to environment("test", "shop"),
        "SHOP_PROD" to environment("prod", "shop"),
        "NOTES" to environment(),
        "ARCHIVE_DB" to environment("prod").copy(enabled = false),
    )
    private val hubProperties = HubProperties(
        environments = environments,
        profiles = mapOf("development" to listOf("dev", "test"), "production" to listOf("prod")),
    )

    @Test
    fun `without any of the new settings every environment is available and there is nothing to say`() {
        val availability = EnvironmentAvailability(HubProperties(environments = mapOf("NOTES" to environment())))

        assertThat(availability.isAvailable("NOTES")).isTrue()
        assertThat(availability.profiles).isEmpty()
        assertThat(availability.selectedProfile).isNull()
        assertThat(availability.notice).isNull()
    }

    @Test
    fun `a profile takes the environments with at least one of its tags`() {
        val availability = EnvironmentAvailability(hubProperties)

        availability.selectProfile("development")
        assertThat(availability.availableNames()).containsExactly("SHOP_DEV", "SHOP_TEST")

        availability.selectProfile("production")
        assertThat(availability.availableNames()).containsExactly("SHOP_PROD")

        availability.selectEveryEnvironment()
        assertThat(availability.availableNames()).containsExactly("SHOP_DEV", "SHOP_TEST", "SHOP_PROD", "NOTES")
    }

    @Test
    fun `a profile counts the environments it takes, also those disabled in the configuration`() {
        assertThat(EnvironmentAvailability(hubProperties).profiles)
            .containsExactly(Profile("development", listOf("dev", "test"), 2), Profile("production", listOf("prod"), 2))
    }

    @Test
    fun `the first reason in force is the one given`() {
        val availability = EnvironmentAvailability(hubProperties)
        availability.switchOff("SHOP_PROD")
        availability.switchOff("SHOP_DEV")

        availability.selectProfile("development")

        assertThat(availability.unavailability("ARCHIVE_DB")).isEqualTo(Unavailability.DisabledInConfiguration)
        assertThat(availability.unavailability("SHOP_PROD")).isEqualTo(Unavailability.OutsideProfile("development"))
        assertThat(availability.unavailability("NOTES")).isEqualTo(Unavailability.OutsideProfile("development"))
        assertThat(availability.unavailability("SHOP_DEV")).isEqualTo(Unavailability.SwitchedOff)
        assertThat(availability.unavailability("SHOP_TEST")).isNull()
    }

    @Test
    fun `an environment switched off stays off in another profile until it is switched on`() {
        val availability = EnvironmentAvailability(hubProperties)
        availability.switchOff("SHOP_PROD")
        availability.selectProfile("development")
        availability.selectProfile("production")

        assertThat(availability.unavailability("SHOP_PROD")).isEqualTo(Unavailability.SwitchedOff)

        availability.switchOn("SHOP_PROD")
        assertThat(availability.isAvailable("SHOP_PROD")).isTrue()
    }

    @Test
    fun `a refusal says why and who can change it`() {
        val availability = EnvironmentAvailability(hubProperties)
        availability.selectProfile("development")
        availability.switchOff("SHOP_DEV")

        fun refusalOf(name: String) = assertThrows<IllegalStateException> { availability.requireAvailable(name) }.message

        assertThat(refusalOf("ARCHIVE_DB")).contains("disabled in the configuration", "Only the user")
        assertThat(refusalOf("SHOP_PROD")).contains("not in the profile development", "Only the user", "http://localhost:8282/status")
        assertThat(refusalOf("SHOP_DEV")).contains("switched off", "Only the user", "http://localhost:8282/status")
        availability.requireAvailable("SHOP_TEST")
    }

    @Test
    fun `an environment disabled in the configuration cannot be switched on, nor one that does not exist`() {
        val availability = EnvironmentAvailability(hubProperties)

        assertThrows<IllegalArgumentException> { availability.switchOn("ARCHIVE_DB") }
        assertThrows<IllegalArgumentException> { availability.switchOff("NO_SUCH_DB") }
        assertThrows<IllegalArgumentException> { availability.selectProfile("no-such-profile") }
    }

    @Test
    fun `a profile that cannot mean anything stops the start`() {
        fun startWith(vararg profiles: Pair<String, List<String>>) =
            assertThrows<IllegalArgumentException> { EnvironmentAvailability(hubProperties.copy(profiles = mapOf(*profiles))) }

        assertThat(startWith("development" to listOf("dev", "tset"))).hasMessageContainingAll("development", "tset").message().doesNotContain("dev,")
        assertThat(startWith("empty" to emptyList())).hasMessageContaining("empty")
        assertThat(startWith("all" to listOf("dev"))).hasMessageContaining("all")
    }

    @Test
    fun `a change is logged with how many environments are available and reaches who asked for it`() {
        val availability = EnvironmentAvailability(hubProperties)
        var changes = 0
        availability.onChange { changes++ }

        val lines = loggedDuring { availability.selectProfile("development") }

        assertThat(lines).contains("Profile development selected: 2 of 5 environments available")
        assertThat(changes).isEqualTo(1)
    }

    @Test
    fun `the choice survives a restart, in a folder that did not exist before`() {
        val stateDir = folder.resolve("hub").resolve("stav žluťoučký")
        EnvironmentAvailability(keptIn(stateDir)).apply {
            selectProfile("development")
            switchOff("SHOP_DEV")
            assertThat(notice).isNull()
        }

        val restarted = EnvironmentAvailability(keptIn(stateDir))

        assertThat(restarted.selectedProfile?.name).isEqualTo("development")
        assertThat(restarted.unavailability("SHOP_DEV")).isEqualTo(Unavailability.SwitchedOff)
        assertThat(restarted.notice).isNull()
        assertThat(Files.list(stateDir).use { files -> files.map { it.fileName.toString() }.toList() }).containsExactly("availability.json")
    }

    @Test
    fun `the first start in an empty or missing folder says nothing`() {
        val lines = loggedDuring {
            assertThat(EnvironmentAvailability(keptIn(folder)).notice).isNull()
            assertThat(EnvironmentAvailability(keptIn(folder.resolve("missing"))).notice).isNull()
        }

        assertThat(lines).isEmpty()
        assertThat(folder.resolve("missing")).doesNotExist()
    }

    @Test
    fun `a choice that cannot be kept holds until the restart and says so`() {
        val withoutFolder = EnvironmentAvailability(hubProperties).apply { switchOff("NOTES") }
        val occupied = Files.writeString(folder.resolve("occupied"), "a file where the folder should be")
        val unwritable = EnvironmentAvailability(keptIn(occupied)).apply { switchOff("NOTES") }

        assertThat(withoutFolder.isAvailable("NOTES")).isFalse()
        assertThat(withoutFolder.notice).contains("until the hub restarts", "state-dir")
        assertThat(unwritable.isAvailable("NOTES")).isFalse()
        assertThat(unwritable.notice).contains("until the hub restarts", "could not be saved")
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "{", "[]", "not JSON"])
    fun `a damaged file does not stop the start and is reported`(content: String) {
        Files.writeString(folder.resolve("availability.json"), content)

        val availability = EnvironmentAvailability(keptIn(folder))

        assertThat(availability.availableNames()).containsExactly("SHOP_DEV", "SHOP_TEST", "SHOP_PROD", "NOTES")
        assertThat(availability.notice).contains("could not be read")

        availability.switchOff("NOTES")
        assertThat(availability.notice).isNull()
        assertThat(EnvironmentAvailability(keptIn(folder)).isAvailable("NOTES")).isFalse()
    }

    @Test
    fun `a selected profile that left the configuration gives way to every environment, the switches stay`() {
        EnvironmentAvailability(keptIn(folder)).apply {
            selectProfile("production")
            switchOff("NOTES")
        }

        val restarted = EnvironmentAvailability(keptIn(folder).copy(profiles = emptyMap()))

        assertThat(restarted.selectedProfile).isNull()
        assertThat(restarted.notice).contains("production", "no longer in the configuration")
        assertThat(restarted.availableNames()).containsExactly("SHOP_DEV", "SHOP_TEST", "SHOP_PROD")
    }

    @Test
    fun `a switch of an environment that left the configuration does no harm`() {
        EnvironmentAvailability(keptIn(folder)).switchOff("NOTES")

        val restarted = EnvironmentAvailability(keptIn(folder).copy(environments = environments - "NOTES"))

        assertThat(restarted.isAvailable("SHOP_DEV")).isTrue()
        assertThat(restarted.notice).isNull()
    }

    private fun EnvironmentAvailability.availableNames() = environments.keys.filter(::isAvailable)

    private fun keptIn(stateDir: Path) = hubProperties.copy(stateDir = stateDir.toString())

    private fun environment(vararg tags: String) = EnvironmentProperties(
        description = "Test environment",
        type = EnvironmentType.GRAFANA,
        url = "https://environment.example.internal",
        tags = listOf(*tags),
    )
}
