package cz.lubos.mcphub.logging

import org.slf4j.MDC

/**
 * The MDC key of the MCP session a tool call came from, its ID shortened. The console pattern in logback-spring.xml
 * shows it as [7f3a2b9e] after the environment; the line logged when the session connects has the whole ID.
 */
const val SESSION_MDC_KEY = "session"

/** The MDC key of the folder the client of a tool call works in. The console leaves it out; the log page shows it. */
const val FOLDER_MDC_KEY = "folder"

/**
 * Runs [block] with every line it logs on this thread tagged with [session] and [folder]; a null leaves that tag out.
 * Threads the block starts itself do not inherit the tags.
 */
inline fun <T> taggedWithSession(session: String?, folder: String?, block: () -> T): T {
    val previousSession = MDC.get(SESSION_MDC_KEY)
    val previousFolder = MDC.get(FOLDER_MDC_KEY)
    putOrRemove(SESSION_MDC_KEY, session)
    putOrRemove(FOLDER_MDC_KEY, folder)
    try {
        return block()
    } finally {
        putOrRemove(SESSION_MDC_KEY, previousSession)
        putOrRemove(FOLDER_MDC_KEY, previousFolder)
    }
}

@PublishedApi
internal fun putOrRemove(key: String, value: String?) {
    if (value == null) MDC.remove(key) else MDC.put(key, value)
}
