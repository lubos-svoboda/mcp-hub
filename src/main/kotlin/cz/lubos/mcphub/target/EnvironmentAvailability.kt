package cz.lubos.mcphub.target

import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.logging.taggedWithEnvironment
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** A named group of environments: those with at least one of its [tags]. */
data class Profile(
    val name: String,
    val tags: List<String>,
    /** How many configured environments belong to it, whether switched off or not. */
    val environmentCount: Int,
)

/** Why clients cannot use an environment. */
sealed interface Unavailability {
    data object DisabledInConfiguration : Unavailability
    data class OutsideProfile(val profileName: String) : Unavailability
    data object SwitchedOff : Unavailability
}

/**
 * The single owner of which environments clients can use. An environment has to be enabled in the configuration,
 * belong to the selected profile and not be switched off. The profile and the switches are chosen on the status
 * page, hold for every client and survive a restart when the hub has a `state-dir`.
 */
@Component
class EnvironmentAvailability(hubProperties: HubProperties) {

    private val logger = LoggerFactory.getLogger(this.javaClass)
    private val environments: Map<String, EnvironmentProperties> = hubProperties.environments
    private val statusPageUrl = hubProperties.statusPageUrl
    private val choiceFile = hubProperties.stateDir?.let { AvailabilityChoiceFile(Path.of(it)) }
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    val profiles: List<Profile> = hubProperties.profiles.map { (name, tags) -> createProfile(name, tags) }

    /** What the user should know about the choice, such as that it will not outlive a restart. */
    val notice: String? get() = currentNotice

    @Volatile
    private var currentNotice: String? = null

    @Volatile
    private var choice: AvailabilityChoice = readChoice()

    /** Null while every environment is offered. */
    val selectedProfile: Profile? get() = profiles.firstOrNull { it.name == choice.profile }

    /** Null for an environment clients can use, and for a name no environment has. */
    fun unavailability(environmentName: String): Unavailability? {
        val environment = environments[environmentName] ?: return null
        val profile = selectedProfile
        return when {
            !environment.enabled -> Unavailability.DisabledInConfiguration
            profile != null && !environment.hasTagOf(profile.tags) -> Unavailability.OutsideProfile(profile.name)
            environmentName in choice.switchedOff -> Unavailability.SwitchedOff
            else -> null
        }
    }

    fun isAvailable(environmentName: String): Boolean = unavailability(environmentName) == null

    /** Fails with the reason and with who can change it. */
    fun requireAvailable(environmentName: String) {
        val refusal = when (val unavailability = unavailability(environmentName)) {
            null -> return
            Unavailability.DisabledInConfiguration ->
                "is disabled in the configuration of this server. Only the user can enable it there."
            is Unavailability.OutsideProfile ->
                "is not in the profile ${unavailability.profileName} the user selected. Only the user can select another one, at $statusPageUrl."
            Unavailability.SwitchedOff ->
                "is switched off. Only the user can switch it on, at $statusPageUrl."
        }
        throw IllegalStateException("Environment $environmentName $refusal")
    }

    /** [listener] runs after every change, before the change is confirmed to the user. */
    fun onChange(listener: () -> Unit) {
        listeners += listener
    }

    @Synchronized
    fun selectProfile(profileName: String) {
        require(profiles.any { it.name == profileName }) { "Unknown profile '$profileName'." }
        change(choice.copy(profile = profileName))
        logger.info("Profile {} selected: {} of {} environments available", profileName, availableCount(), environments.size)
    }

    @Synchronized
    fun selectEveryEnvironment() {
        change(choice.copy(profile = null))
        logger.info("Profile {} selected: {} of {} environments available", ALL_ENVIRONMENTS, availableCount(), environments.size)
    }

    @Synchronized
    fun switchOn(environmentName: String) {
        requireSwitchable(environmentName)
        change(choice.copy(switchedOff = choice.switchedOff - environmentName))
        taggedWithEnvironment(environmentName) { logger.info("Switched on") }
    }

    @Synchronized
    fun switchOff(environmentName: String) {
        requireSwitchable(environmentName)
        change(choice.copy(switchedOff = choice.switchedOff + environmentName))
        taggedWithEnvironment(environmentName) { logger.info("Switched off") }
    }

    private fun change(newChoice: AvailabilityChoice) {
        choice = newChoice
        currentNotice = remember(newChoice)
        listeners.forEach { listener -> listener() }
    }

    private fun requireSwitchable(environmentName: String) {
        val environment = requireNotNull(environments[environmentName]) { "Unknown environment '$environmentName'." }
        require(environment.enabled) { "Environment $environmentName is disabled in the configuration." }
    }

    private fun availableCount(): Int = environments.keys.count(::isAvailable)

    private fun createProfile(name: String, tags: List<String>): Profile {
        require(!name.equals(ALL_ENVIRONMENTS, ignoreCase = true)) {
            "The profile name $name stands for every environment; choose another one."
        }
        require(tags.isNotEmpty()) { "Profile $name needs at least one tag." }
        val unknownTags = tags.filter { tag -> environments.values.none { tag in it.tags } }
        require(unknownTags.isEmpty()) { "Profile $name names the tag ${unknownTags.joinToString()}, which no environment has." }
        return Profile(name, tags, environments.values.count { it.hasTagOf(tags) })
    }

    private fun EnvironmentProperties.hasTagOf(profileTags: List<String>): Boolean = tags.any(profileTags::contains)

    /** A choice that cannot be read or no longer fits the configuration must not keep the hub from starting. */
    private fun readChoice(): AvailabilityChoice {
        val saved = try {
            choiceFile?.read() ?: AvailabilityChoice()
        } catch (failure: IOException) {
            warn("The saved profile and switches could not be read, so every environment is available: ${describe(failure)}")
            return AvailabilityChoice()
        }
        if (saved.profile != null && profiles.none { it.name == saved.profile }) {
            warn("The selected profile ${saved.profile} is no longer in the configuration, so $ALL_ENVIRONMENTS applies.")
            return saved.copy(profile = null)
        }
        return saved
    }

    private fun warn(message: String) {
        currentNotice = message
        logger.warn(message)
    }

    /** Returns what to tell the user when the choice lasts only until the hub restarts, null when it is kept. */
    private fun remember(newChoice: AvailabilityChoice): String? {
        if (choiceFile == null) {
            return "The choice lasts until the hub restarts, because state-dir is not set."
        }
        return try {
            choiceFile.write(newChoice)
            null
        } catch (failure: IOException) {
            "The choice lasts until the hub restarts, because it could not be saved: ${describe(failure)}".also(logger::warn)
        }
    }

    private fun describe(failure: IOException) = "${failure.javaClass.simpleName}: ${failure.message}"

    companion object {
        /** What the status page calls the choice of every environment. */
        const val ALL_ENVIRONMENTS = "All"
    }
}
