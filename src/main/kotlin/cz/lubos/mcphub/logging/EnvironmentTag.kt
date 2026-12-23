package cz.lubos.mcphub.logging

import org.slf4j.MDC

/**
 * The MDC key of the environment a log line belongs to. The console pattern in logback-spring.xml shows it
 * as [ORACLE_SALES_DB] after the application's name, and [RecentLog] files the line under it.
 */
const val ENVIRONMENT_MDC_KEY = "environment"

/**
 * Runs [block] with every line it logs on this thread tagged with [environment]; null leaves the lines
 * untagged. Threads the block starts itself do not inherit the tag.
 */
inline fun <T> taggedWithEnvironment(environment: String?, block: () -> T): T {
    if (environment == null) {
        return block()
    }
    MDC.put(ENVIRONMENT_MDC_KEY, environment)
    try {
        return block()
    } finally {
        MDC.remove(ENVIRONMENT_MDC_KEY)
    }
}
