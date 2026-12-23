package cz.lubos.mcphub.mcp

/**
 * The tools of an MCP server its environment lists under `tools`, each by the name the server gives it. A `*`
 * stands for any characters, so `find_*` enables every tool starting with find_ and `*` alone all of them.
 */
class EnabledTools(entries: List<String>) {

    private val patterns = entries.map { entry -> Regex(entry.split(WILDCARD).joinToString(".*", transform = Regex::escape)) }

    fun enables(toolName: String): Boolean = patterns.any { it.matches(toolName) }

    private companion object {
        const val WILDCARD = "*"
    }
}
