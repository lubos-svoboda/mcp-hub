package cz.lubos.mcphub.jira

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** What one change of an issue sets, as the writing tools take it. */
data class IssueChange(
    val summary: String? = null,
    val description: String? = null,
    val priority: String? = null,
    val parent: String? = null,
    val assigneeAccountId: String? = null,
    val addLabels: List<String> = emptyList(),
    val removeLabels: List<String> = emptyList(),
    val addComponents: List<String> = emptyList(),
    val removeComponents: List<String> = emptyList(),
    /** Any further fields as a JSON object keyed by field id. */
    val fields: String? = null,
)

/** Builds the request bodies of the REST API v2 for the writing tools; text stays wiki markup. */
object JiraEdits {

    private val objectMapper = ObjectMapper()

    /** Jira reads a worklog's start only in this form, for example 2026-10-29T12:00:00.000+0100. */
    private val JIRA_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ")

    fun createIssue(project: String, issueType: String, change: IssueChange): String {
        require(!change.summary.isNullOrBlank()) { "A new issue needs a summary." }
        require(change.removeLabels.isEmpty() && change.removeComponents.isEmpty()) {
            "A new issue has nothing to remove; name its labels and components to add only."
        }
        val fields = setFields(change).apply {
            putObject("project").put("key", project.trim().uppercase())
            set<JsonNode>("issuetype", nameOrId(issueType))
            if (change.addLabels.isNotEmpty()) {
                putArray("labels").apply { change.addLabels.forEach(::add) }
            }
            if (change.addComponents.isNotEmpty()) {
                putArray("components").apply { change.addComponents.forEach { addObject().put("name", it) } }
            }
        }
        return objectMapper.writeValueAsString(objectMapper.createObjectNode().set<JsonNode>("fields", fields))
    }

    /**
     * Labels and components are added and removed one by one rather than replaced, so that values someone
     * else set stay.
     */
    fun updateIssue(change: IssueChange): String {
        val fields = setFields(change)
        val update = objectMapper.createObjectNode().apply {
            operations("labels", change.addLabels, change.removeLabels) { label -> objectMapper.valueToTree(label) }
            operations("components", change.addComponents, change.removeComponents) { component ->
                objectMapper.createObjectNode().put("name", component)
            }
        }
        require(!fields.isEmpty || !update.isEmpty) { "Name at least one thing to change." }
        return objectMapper.writeValueAsString(
            objectMapper.createObjectNode().apply {
                if (!fields.isEmpty) set<JsonNode>("fields", fields)
                if (!update.isEmpty) set<JsonNode>("update", update)
            },
        )
    }

    fun transition(transitionId: String, fields: String?): String =
        objectMapper.writeValueAsString(
            objectMapper.createObjectNode().apply {
                putObject("transition").put("id", JiraInstance.requireNumericId(transitionId, "transition id"))
                fields?.let { set<JsonNode>("fields", jsonObject(it, "fields")) }
            },
        )

    fun comment(body: String?): String {
        require(!body.isNullOrBlank()) { "A comment needs a body." }
        return objectMapper.writeValueAsString(mapOf("body" to body))
    }

    /** Reads as "[issueKey] <outward phrase of the type> [otherKey]", for example MAK-1 blocks MAK-2. */
    fun link(linkType: String, issueKey: String, otherKey: String): String =
        objectMapper.writeValueAsString(
            objectMapper.createObjectNode().apply {
                set<JsonNode>("type", nameOrId(linkType))
                // Jira names the issue the outward phrase starts from inwardIssue (checked on Jira Cloud:
                // a link where one issue blocks another has the blocking one as inwardIssue).
                putObject("inwardIssue").put("key", JiraInstance.requireIssueKey(issueKey))
                putObject("outwardIssue").put("key", JiraInstance.requireIssueKey(otherKey))
            },
        )

    fun worklog(timeSpent: String?, started: String?, comment: String?, now: OffsetDateTime): String {
        require(!timeSpent.isNullOrBlank()) { "A worklog needs the time spent, for example 2h 30m." }
        return objectMapper.writeValueAsString(
            objectMapper.createObjectNode().apply {
                put("timeSpent", timeSpent.trim())
                put("started", jiraTime(started, now))
                comment?.takeIf(String::isNotBlank)?.let { put("comment", it) }
            },
        )
    }

    /** A start without an offset would be read in the hub's zone, which in a container is UTC, so one is required. */
    fun jiraTime(started: String?, now: OffsetDateTime): String {
        val value = started?.trim()?.takeIf(String::isNotEmpty) ?: return JIRA_TIME.format(now)
        return try {
            JIRA_TIME.format(OffsetDateTime.parse(value))
        } catch (failure: DateTimeParseException) {
            throw IllegalArgumentException("started must be a time with its offset, for example 2026-11-30T09:00+01:00, not '$value'.", failure)
        }
    }

    fun jsonObject(text: String, what: String): ObjectNode {
        val parsed = try {
            objectMapper.readTree(text)
        } catch (failure: JsonProcessingException) {
            throw IllegalArgumentException("$what is not valid JSON: ${failure.originalMessage}", failure)
        }
        require(parsed is ObjectNode) { "$what must be a JSON object keyed by field id, for example {\"customfield_10020\": 2510}." }
        return parsed
    }

    private fun setFields(change: IssueChange): ObjectNode = objectMapper.createObjectNode().apply {
        change.fields?.let { extra -> setAll<JsonNode>(jsonObject(extra, "fields")) }
        change.summary?.let { put("summary", it) }
        change.description?.let { put("description", it) }
        change.priority?.let { set<JsonNode>("priority", nameOrId(it)) }
        change.parent?.let { putObject("parent").put("key", JiraInstance.requireIssueKey(it)) }
        change.assigneeAccountId?.let { putObject("assignee").put("accountId", it) }
    }

    private fun ObjectNode.operations(field: String, add: List<String>, remove: List<String>, value: (String) -> JsonNode) {
        if (add.isEmpty() && remove.isEmpty()) {
            return
        }
        putArray(field).apply {
            add.forEach { addObject().set<JsonNode>("add", value(it)) }
            remove.forEach { addObject().set<JsonNode>("remove", value(it)) }
        }
    }

    /** Jira takes an issue type, priority or link type by id or by name. */
    private fun nameOrId(value: String): ObjectNode {
        val trimmed = value.trim()
        return objectMapper.createObjectNode().put(if (trimmed.all(Char::isDigit)) "id" else "name", trimmed)
    }
}
