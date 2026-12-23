package cz.lubos.mcphub.logging

import cz.lubos.mcphub.config.EnvironmentSettings

/**
 * What the log gets of a [value] a client sent or the environment answered: the value itself, or its size
 * alone in an environment with `log-content: false`.
 */
fun EnvironmentSettings.loggedContent(value: String): String = if (logContent) value else sizeOf(value)

/** Says how large [value] is without giving any of it away. */
fun sizeOf(value: Any?): String = when (value) {
    is CharSequence -> "<${value.length} characters>"
    is Collection<*> -> "<${value.size} items>"
    is Map<*, *> -> "<${value.size} fields>"
    else -> "<${value?.javaClass?.simpleName?.lowercase() ?: "null"}>"
}
