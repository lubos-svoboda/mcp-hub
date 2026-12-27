package cz.lubos.mcphub.config

import org.springframework.boot.context.properties.source.ConfigurationProperty
import org.springframework.boot.context.properties.source.ConfigurationPropertyName
import org.springframework.boot.context.properties.source.ConfigurationPropertySources
import org.springframework.boot.context.properties.source.IterableConfigurationPropertySource
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.util.PlaceholderResolutionException

private val HUB_SETTINGS = ConfigurationPropertyName.of("mcp-hub")
private val ENVIRONMENTS = HUB_SETTINGS.append("environments")

/** What Spring binds to false. */
private val FALSE_VALUES = setOf("false", "off", "no", "0")

/**
 * Stops the start when a setting of the hub refers to a variable that is not defined. Spring would keep the
 * reference as it is written, so a server would get the text `${NAME}` as the password. An environment that is
 * not enabled is left out, as nothing uses its settings.
 */
internal fun requireEveryVariableDefined(environment: ConfigurableEnvironment) {
    val settings = hubSettings(environment)
    val disabledEnvironments = disabledEnvironments(environment, settings)
    val missing = settings
        .filterNot { setting -> disabledEnvironments.any { it.isAncestorOf(setting.name) } }
        .mapNotNull { setting -> undefinedVariable(environment, setting.value.toString()) }
        .distinct()
    check(missing.isEmpty()) {
        "The configuration refers to ${missing.joinToString()}, which is not defined. Add it to secrets.env or to the environment variables."
    }
}

/** Every setting once, with the value of the source that wins. */
private fun hubSettings(environment: ConfigurableEnvironment): List<ConfigurationProperty> =
    ConfigurationPropertySources.from(environment.propertySources)
        .filterIsInstance<IterableConfigurationPropertySource>()
        .flatMap { source -> source.filter(HUB_SETTINGS::isAncestorOf).mapNotNull(source::getConfigurationProperty) }
        .distinctBy { it.name }

private fun disabledEnvironments(environment: ConfigurableEnvironment, settings: List<ConfigurationProperty>): List<ConfigurationPropertyName> =
    settings
        .filter { it.name.numberOfElements == ENVIRONMENTS.numberOfElements + 2 && ENVIRONMENTS.isAncestorOf(it.name) }
        .filter { it.name.isLastElement("enabled") && environment.resolvePlaceholders(it.value.toString()).trim().lowercase() in FALSE_VALUES }
        .map { it.name.parent }

private fun ConfigurationPropertyName.isLastElement(element: String) =
    getLastElement(ConfigurationPropertyName.Form.UNIFORM) == element

/** A reference inside the value of a variable is left alone: it may be a password that only looks like one. */
private fun undefinedVariable(environment: ConfigurableEnvironment, setting: String): String? =
    try {
        environment.resolveRequiredPlaceholders(setting)
        null
    } catch (failure: PlaceholderResolutionException) {
        failure.placeholder.takeIf { "\${$it" in setting }
    }
