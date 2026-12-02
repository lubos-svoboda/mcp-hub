package cz.lubos.mcphub.tool

// Shared parameter descriptions, so that every tool names its environment the same way.

internal const val DATABASE_ENVIRONMENT =
    "Name of a database environment, exactly as list_environments reports it (type ORACLE, POSTGRESQL or MSSQL)."

internal const val GRAFANA_ENVIRONMENT =
    "Name of a Grafana instance, exactly as list_environments reports it (type GRAFANA)."

internal const val JQ_EXPRESSION =
    "Optional jq filter the hub applies to the JSON answer before returning it, so that only the part " +
        "needed comes back; several results come back one per line. The jq 1.6 language (jackson-jq), with " +
        "the date functions in UTC: todate, fromdate, gmtime, mktime, strftime(fmt), strptime(fmt), now, " +
        "e.g. .[0] | todate or .[0] | strftime(\"%Y-%m-%d %H:00\"). Not available: \$ENV and env, input, " +
        "debug, tostream and fromstream, IN, INDEX, and jq 1.7 additions such as abs, pick, trim."

internal const val HARBOR_ENVIRONMENT =
    "Name of a Harbor registry, exactly as list_environments reports it (type HARBOR)."

internal const val ARTIFACTORY_ENVIRONMENT =
    "Name of an Artifactory, exactly as list_environments reports it (type ARTIFACTORY)."

internal const val JIRA_ENVIRONMENT =
    "Name of a Jira instance, exactly as list_environments reports it (type JIRA)."

internal const val JIRA_ISSUE_KEY = "Key of the issue, for example SHOP-1234."
