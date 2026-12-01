package cz.lubos.mcphub.tool

// Shared parameter descriptions, so that every tool names its environment the same way.

internal const val DATABASE_ENVIRONMENT =
    "Name of a database environment, exactly as list_environments reports it (type ORACLE or POSTGRESQL)."

internal const val GRAFANA_ENVIRONMENT =
    "Name of a Grafana instance, exactly as list_environments reports it (type GRAFANA)."

internal const val JQ_EXPRESSION =
    "Optional jq expression applied to the JSON answer before it is returned, so that only the " +
        "part needed comes back."

internal const val HARBOR_ENVIRONMENT =
    "Name of a Harbor registry, exactly as list_environments reports it (type HARBOR)."

internal const val ARTIFACTORY_ENVIRONMENT =
    "Name of an Artifactory, exactly as list_environments reports it (type ARTIFACTORY)."

internal const val JIRA_ENVIRONMENT =
    "Name of a Jira instance, exactly as list_environments reports it (type JIRA)."

internal const val JIRA_ISSUE_KEY = "Key of the issue, for example SHOP-1234."
