package cz.lubos.mcphub.jira

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode

/**
 * Makes one answer of an issue as Jira gives it. Jira returns every field the site knows, most of them
 * empty, and wraps every value in links and icons; what is left here is the content, with users,
 * statuses, priorities and options written as their names and custom fields under their names.
 */
object JiraIssueAssembler {

    private val objectMapper = ObjectMapper()

    fun assemble(parts: JiraIssueParts, browseUrl: String): ObjectNode {
        val issue = parts.issue
        val fields = issue.path("fields")
        val parentKey = fields.path("parent").path("key").asText(null)
        val answer = objectMapper.createObjectNode()
        answer.put("key", issue.path("key").asText())
        answer.put("url", browseUrl)

        fields.properties()
            .filter { (fieldId, _) -> fieldId !in SECTION_FIELDS && fieldId !in DROPPED_FIELDS && fieldId != DESCRIPTION }
            .forEach { (fieldId, value) ->
                val fieldName = fieldName(fieldId, issue.path("names")) ?: return@forEach
                val simplified = fieldValue(fieldId, value) ?: return@forEach
                // The epic link of a company-managed project repeats the parent.
                if (fieldName == EPIC_LINK && simplified.asText() == parentKey) {
                    return@forEach
                }
                answer.set<JsonNode>(if (answer.has(fieldName)) "$fieldName ($fieldId)" else fieldName, simplified)
            }
        simplify(fields.path(DESCRIPTION))?.let { answer.set<JsonNode>(DESCRIPTION, it) }

        val subtasks = fields.path("subtasks").map(::issueSummary)
        val subtaskKeys = subtasks.map { it.path("key").asText() }.toSet()
        answer.section("subtasks", subtasks)
        answer.section("children", parts.children.filter { it.path("key").asText() !in subtaskKeys }.map(::childSummary))
        answer.section("links", fields.path("issuelinks").map(::link))
        answer.section("attachments", fields.path("attachment").map(::attachment))
        answer.section("remoteLinks", parts.remoteLinks.map(::remoteLink))
        answer.section("transitions", issue.path("transitions").map(::transition))
        answer.section("comments", parts.comments.map(::comment))
        answer.section("worklogs", parts.worklogs.map(::worklog))
        parts.changelog?.let { histories -> answer.section("changelog", histories.map(::history)) }
        if (parts.cutOff.isNotEmpty()) {
            answer.putArray("notes").add("Left out, being too many to read: ${parts.cutOff.joinToString()}.")
        }
        return answer
    }

    /**
     * Shortens one value to what a reader needs, or returns null when nothing is left of it. Also used
     * for the columns of a search, where every value has to fit on one line.
     */
    fun simplify(value: JsonNode): JsonNode? = when {
        value.isNull || value.isMissingNode -> null
        value.isTextual -> value.takeUnless { it.asText().isEmpty() || it.asText() == EMPTY_DEVELOPMENT }
        value.isArray -> objectMapper.createArrayNode().apply { value.forEach { item -> simplify(item)?.let(::add) } }.takeUnless { it.isEmpty }
        value.isObject -> simplifyObject(value)
        else -> value
    }

    private fun simplifyObject(value: JsonNode): JsonNode? = when {
        value.has("accountId") && value.has("displayName") -> value.path("displayName")
        value.has("projectTypeKey") -> value.path("key")
        value.has("boardId") && value.has("state") -> TextNode("${value.path("name").asText()} (${value.path("state").asText()})")
        value.has("value") && value.has("id") && !value.has("name") -> option(value)
        value.has("name") && value.fieldNames().asSequence().all { it == "name" || it in METADATA_KEYS } -> value.path("name")
        else -> objectMapper.createObjectNode().apply {
            value.properties()
                .filter { (key, _) -> key !in LINK_KEYS }
                .forEach { (key, item) -> simplify(item)?.let { set<JsonNode>(key, it) } }
        }.takeUnless { it.isEmpty }
    }

    /** A cascading select keeps its second level after the first. */
    private fun option(value: JsonNode): JsonNode {
        val child = value.path("child").path("value").asText(null)
        return TextNode(listOfNotNull(value.path("value").asText(), child).joinToString(" / "))
    }

    private fun fieldName(fieldId: String, names: JsonNode): String? {
        if (!fieldId.startsWith(CUSTOM_FIELD_PREFIX)) {
            return fieldId
        }
        val name = names.path(fieldId).asText(fieldId)
        return name.takeUnless { it in DROPPED_CUSTOM_FIELDS || it.startsWith(CHART_FIELD_PREFIX) }
    }

    private fun fieldValue(fieldId: String, value: JsonNode): JsonNode? = when (fieldId) {
        "parent" -> issueSummary(value).takeUnless { value.isMissingNode || value.isNull }
        // The same durations follow in seconds; the readable ones are enough.
        "timetracking" -> simplify(value)?.let { tracking ->
            (tracking as ObjectNode).apply { remove(tracking.fieldNames().asSequence().filter { it.endsWith("Seconds") }.toList()) }
                .takeUnless { it.isEmpty }
        }
        else -> simplify(value)
    }

    private fun issueSummary(issue: JsonNode): ObjectNode = objectMapper.createObjectNode().apply {
        put("key", issue.path("key").asText())
        putText("summary", issue.path("fields").path("summary"))
        simplify(issue.path("fields").path("status"))?.let { set<JsonNode>("status", it) }
    }

    private fun childSummary(issue: JsonNode): ObjectNode = objectMapper.createObjectNode().apply {
        put("key", issue.path("key").asText())
        putText("summary", issue.path("fields").path("summary"))
    }

    /** Reads as a sentence about this issue: it "blocks" the other one, or "is blocked by" it. */
    private fun link(link: JsonNode): ObjectNode {
        val outward = link.has("outwardIssue")
        val other = if (outward) link.path("outwardIssue") else link.path("inwardIssue")
        return issueSummary(other).apply {
            put("relation", link.path("type").path(if (outward) "outward" else "inward").asText())
            put("type", link.path("type").path("name").asText())
            put("linkId", link.path("id").asText())
        }
    }

    private fun attachment(attachment: JsonNode): ObjectNode = objectMapper.createObjectNode().apply {
        put("id", attachment.path("id").asText())
        putText("filename", attachment.path("filename"))
        set<JsonNode>("size", attachment.path("size"))
        putText("mimeType", attachment.path("mimeType"))
        putText("created", attachment.path("created"))
        simplify(attachment.path("author"))?.let { set<JsonNode>("author", it) }
    }

    private fun remoteLink(remoteLink: JsonNode): ObjectNode = objectMapper.createObjectNode().apply {
        put("id", remoteLink.path("id").asText())
        putText("relationship", remoteLink.path("relationship"))
        putText("title", remoteLink.path("object").path("title"))
        putText("url", remoteLink.path("object").path("url"))
    }

    private fun transition(transition: JsonNode): ObjectNode = objectMapper.createObjectNode().apply {
        put("id", transition.path("id").asText())
        putText("name", transition.path("name"))
        putText("to", transition.path("to").path("name"))
    }

    private fun comment(comment: JsonNode): ObjectNode = objectMapper.createObjectNode().apply {
        put("id", comment.path("id").asText())
        simplify(comment.path("author"))?.let { set<JsonNode>("author", it) }
        putText("created", comment.path("created"))
        if (comment.path("updated").asText() != comment.path("created").asText()) {
            putText("updated", comment.path("updated"))
        }
        // A service desk shows the customer only public comments; outside a service desk Jira leaves the flag out.
        if (comment.path("jsdPublic").isBoolean && !comment.path("jsdPublic").asBoolean()) {
            put("internal", true)
        }
        // A comment restricted to a role or a group says so, so that it is not quoted to anyone else.
        comment.path("visibility").takeIf(JsonNode::isObject)?.let { visibility ->
            put("visibleTo", "${visibility.path("type").asText()} ${visibility.path("value").asText(visibility.path("identifier").asText())}")
        }
        putText("body", comment.path("body"))
    }

    fun worklog(worklog: JsonNode): ObjectNode = objectMapper.createObjectNode().apply {
        put("id", worklog.path("id").asText())
        simplify(worklog.path("author"))?.let { set<JsonNode>("author", it) }
        putText("started", worklog.path("started"))
        putText("timeSpent", worklog.path("timeSpent"))
        putText("comment", worklog.path("comment"))
    }

    private fun history(history: JsonNode): ObjectNode = objectMapper.createObjectNode().apply {
        simplify(history.path("author"))?.let { set<JsonNode>("author", it) }
        putText("created", history.path("created"))
        set<ArrayNode>("items", objectMapper.createArrayNode().apply {
            history.path("items").forEach { item ->
                addObject().apply {
                    putText("field", item.path("field"))
                    putText("from", item.path("fromString"))
                    putText("to", item.path("toString"))
                }
            }
        })
    }

    private fun ObjectNode.putText(field: String, value: JsonNode) {
        if (value.isTextual && value.asText().isNotEmpty()) {
            put(field, value.asText())
        }
    }

    private fun ObjectNode.section(field: String, items: List<JsonNode>) {
        if (items.isNotEmpty()) {
            set<ArrayNode>(field, objectMapper.createArrayNode().addAll(items))
        }
    }

    private const val DESCRIPTION = "description"
    private const val CUSTOM_FIELD_PREFIX = "customfield_"
    private const val EPIC_LINK = "Epic Link"
    private const val CHART_FIELD_PREFIX = "[CHART]"

    /** The Development field of an issue without branches or commits, as Jira Cloud returns it. */
    private const val EMPTY_DEVELOPMENT = "{}"

    /** Answered in sections of their own, each item shortened to what it says. */
    private val SECTION_FIELDS = setOf("comment", "worklog", "attachment", "issuelinks", "subtasks")

    /** Counters, derived sums and duplicates of other fields. */
    private val DROPPED_FIELDS = setOf(
        "votes", "watches", "progress", "aggregateprogress", "workratio", "aggregatetimeestimate",
        "aggregatetimeoriginalestimate", "aggregatetimespent", "timeestimate", "timeoriginalestimate", "timespent",
        "statusCategory", "statuscategorychangedate", "lastViewed", "creator", "issuerestriction", "thumbnail",
    )

    /**
     * Custom fields every Jira Cloud site has, which mean nothing to a reader. The epic fields are left
     * over from before epics became parents: a board colour, an empty description template and an epic
     * status that does not follow the issue's own (measured on Jira Cloud).
     */
    private val DROPPED_CUSTOM_FIELDS = setOf("Rank", "Development", "Epic Color", "Issue color", "Epic Status", "Epic Template Description")

    /** Keys that only point somewhere else or draw something. */
    private val LINK_KEYS = setOf("self", "avatarUrls", "iconUrl", "expand", "thumbnail")

    /** What an object such as a status, priority, version or team carries beside its name. */
    private val METADATA_KEYS = setOf(
        "self", "id", "iconUrl", "description", "statusCategory", "subtask", "avatarId", "hierarchyLevel",
        "archived", "released", "releaseDate", "entityId", "scope", "title", "avatarUrl", "isVisible", "isVerified", "isShared",
    )
}
