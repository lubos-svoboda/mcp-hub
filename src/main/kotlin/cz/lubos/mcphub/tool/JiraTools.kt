package cz.lubos.mcphub.tool

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import cz.lubos.mcphub.jira.AttachmentDirectory
import cz.lubos.mcphub.jira.JiraInstance
import cz.lubos.mcphub.jira.JiraIssueAssembler
import cz.lubos.mcphub.jira.JiraRegistry
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.McpToolParam
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Executors

/** Reads Jira through its REST API v2, whose text fields are plain wiki markup. */
@Component
class JiraTools(
    private val jiraRegistry: JiraRegistry,
    private val attachmentDirectory: AttachmentDirectory,
) {

    private val objectMapper = ObjectMapper()

    @McpTool(
        name = "get_jira_issue",
        description = "Reads up to $MAX_ISSUES_AT_ONCE Jira issues whole; returns one JSON object, or a list for " +
            "several keys. Each has key, url and the filled fields under their names (users, statuses, options " +
            "as names; text in Jira wiki markup from REST API v2), plus where present: links (relation reads " +
            "'this issue <relation> key', linkId), subtasks, children, attachments (id), remoteLinks, transitions " +
            "(id), comments (id, author, body; internal / visibleTo when restricted), worklogs, and with changelog " +
            "the history. Cut at the server's size limit; sections over 5000 entries are cut and named in notes.",
        annotations = McpTool.McpAnnotations(
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = true,
        ),
    )
    fun getJiraIssue(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT)
        environment: String,
        @McpToolParam(required = true, description = "Keys of the issues, for example [\"SHOP-1234\"], at most $MAX_ISSUES_AT_ONCE.")
        keys: List<String>,
        @McpToolParam(required = false, description = "true adds the history of changes, which can be long. false when left out.")
        changelog: Boolean?,
    ): String {
        val instance = jiraRegistry.requireInstance(environment)
        val issueKeys = keys.map(JiraInstance::requireIssueKey).distinct()
        require(issueKeys.size in 1..MAX_ISSUES_AT_ONCE) { "Name between 1 and $MAX_ISSUES_AT_ONCE issues." }
        val issues = Executors.newVirtualThreadPerTaskExecutor().use { executor ->
            issueKeys.map { issueKey ->
                CompletableFuture.supplyAsync({ JiraIssueAssembler.assemble(instance.issue(issueKey, changelog == true), instance.browseUrl(issueKey)) }, executor)
            }.map(::result)
        }
        val answer: JsonNode = issues.singleOrNull() ?: objectMapper.createArrayNode().addAll(issues)
        return narrow(instance, objectMapper.writeValueAsString(answer))
    }

    /** Keeps the failure's own message, which the wrapping exception would hide. */
    private fun <T> result(future: CompletableFuture<T>): T =
        try {
            future.join()
        } catch (failure: CompletionException) {
            throw failure.cause ?: failure
        }

    @McpTool(
        name = "search_jira_issues",
        description = "Finds Jira issues by JQL, e.g. parent = SHOP-1234, labels = x, text ~ \"words\", with ORDER " +
            "BY. Returns one page in TOON: column names once, one line per issue with key and the requested " +
            "fields as names. Notes give the approximate total (first page) and the nextPageToken when more " +
            "match. At most $MAX_SEARCH_LIMIT issues a page; read descriptions and comments with get_jira_issue.",
        annotations = McpTool.McpAnnotations(
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = true,
        ),
    )
    fun searchJiraIssues(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT)
        environment: String,
        @McpToolParam(required = true, description = "JQL query, for example project = SHOP AND status = \"In Progress\" ORDER BY updated DESC.")
        jql: String,
        @McpToolParam(
            required = false,
            description = "Field ids to return besides the key, for example summary, status, labels, " +
                "customfield_10020. $DEFAULT_SEARCH_FIELDS_TEXT when left out.",
        )
        fields: List<String>?,
        @McpToolParam(required = false, description = "Largest number of issues on the page, at most $MAX_SEARCH_LIMIT. $DEFAULT_SEARCH_LIMIT when left out.")
        limit: Int?,
        @McpToolParam(required = false, description = "nextPageToken from the notes of the previous page, for the next one.")
        nextPageToken: String?,
    ): String {
        val instance = jiraRegistry.requireInstance(environment)
        val pageLimit = limit ?: DEFAULT_SEARCH_LIMIT
        require(pageLimit in 1..MAX_SEARCH_LIMIT) { "The limit must be between 1 and $MAX_SEARCH_LIMIT." }
        val columns = fields?.map(String::trim)?.filter(String::isNotEmpty)?.takeIf(List<String>::isNotEmpty) ?: DEFAULT_SEARCH_FIELDS
        val token = nextPageToken?.takeIf(String::isNotBlank)
        // The first page says how many issues match in all, counted at the same time as the page is read.
        // The count only adds to the page, so its failure becomes a note rather than the answer.
        val (page, countNote) = Executors.newVirtualThreadPerTaskExecutor().use { executor ->
            val count = if (token == null) CompletableFuture.supplyAsync({ instance.approximateCount(jql) }, executor) else null
            val page = instance.search(jql, columns, pageLimit, token)
            page to count?.let { future ->
                runCatching { result(future) }.fold(
                    onSuccess = { "About $it issues match in all." },
                    onFailure = { failure -> "How many issues match in all is not known: ${failure.message}" },
                )
            }
        }
        val rows = page.path("issues").map { issue ->
            listOf(issue.path("key").asText()) + columns.map { field -> cell(issue.path("fields").path(field)) }
        }
        val next = page.path("nextPageToken").takeIf { it.isTextual && !page.path("isLast").asBoolean(true) }?.asText()
        val response = QueryResponse(
            environment = instance.name,
            readOnly = instance.readOnly,
            columns = listOf("key") + columns,
            rows = rows,
            rowCount = rows.size,
            notes = listOfNotNull(
                countNote,
                next?.let { "More issues match; pass nextPageToken $it for the next page." },
            ),
        )
        return narrow(instance, ToonEncoder.encode(response))
    }

    @McpTool(
        name = "list_jira_worklogs",
        description = "Lists the worklogs of one Jira issue, optionally of a period. Returns {key, totalHours, " +
            "worklogs: [{id, author, started, timeSpent, comment}]}; over 5000 worklogs are cut, with a note.",
        annotations = McpTool.McpAnnotations(
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = true,
        ),
    )
    fun listJiraWorklogs(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT)
        environment: String,
        @McpToolParam(required = true, description = JIRA_ISSUE_KEY)
        key: String,
        @McpToolParam(required = false, description = "Only work started at or after this time: $TIME_FORMAT")
        startedAfter: String?,
        @McpToolParam(required = false, description = "Only work started before this time: $TIME_FORMAT")
        startedBefore: String?,
    ): String {
        val instance = jiraRegistry.requireInstance(environment)
        val issueKey = JiraInstance.requireIssueKey(key)
        val worklogs = instance.worklogs(issueKey, instant(startedAfter), instant(startedBefore))
        val totalSeconds = worklogs.values.sumOf { it.path("timeSpentSeconds").asLong() }
        val answer = objectMapper.createObjectNode().apply {
            put("key", issueKey)
            put("totalHours", totalSeconds / SECONDS_PER_HOUR)
            if (!worklogs.complete) {
                put("note", "Only the first ${worklogs.values.size} worklogs were read, so totalHours counts those only; narrow the period.")
            }
            putArray("worklogs").addAll(worklogs.values.map(JiraIssueAssembler::worklog))
        }
        return narrow(instance, objectMapper.writeValueAsString(answer))
    }

    @McpTool(
        name = "find_similar_jira_issues",
        description = "Finds Jira issues alike in meaning to an existing issue, as Atlassian Rovo ranks them, " +
            "even when worded differently; use it for duplicates and earlier work. Returns {key, similar: [{key, " +
            "summary, score 0-1}]}, most alike first. Starts from an issue, not free text; uses Atlassian's " +
            "non-public GraphQL API, so it works only where Rovo is available.",
        annotations = McpTool.McpAnnotations(
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = true,
        ),
    )
    fun findSimilarJiraIssues(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT)
        environment: String,
        @McpToolParam(required = true, description = JIRA_ISSUE_KEY)
        key: String,
        @McpToolParam(required = false, description = "Largest number of issues, at most $MAX_SIMILAR. $DEFAULT_SIMILAR when left out.")
        limit: Int?,
    ): String {
        val instance = jiraRegistry.requireInstance(environment)
        val issueKey = JiraInstance.requireIssueKey(key)
        val similarLimit = limit ?: DEFAULT_SIMILAR
        require(similarLimit in 1..MAX_SIMILAR) { "The limit must be between 1 and $MAX_SIMILAR." }
        val answer = objectMapper.createObjectNode().apply {
            put("key", issueKey)
            putArray("similar").apply {
                instance.similarIssues(issueKey, similarLimit).forEach { item ->
                    addObject()
                        .put("key", item.path("key").asText())
                        .put("summary", item.path("summary").asText())
                        .put("score", Math.round(item.path("score").asDouble() * SCORE_PRECISION) / SCORE_PRECISION)
                }
            }
        }
        return narrow(instance, objectMapper.writeValueAsString(answer))
    }

    @McpTool(
        name = "download_jira_attachment",
        description = "Saves a Jira attachment (id from get_jira_issue) into the hub's attachment folder so it " +
            "can be read as a file. Returns {id, filename, size, mimeType, path}. Needs the folder configured; " +
            "refuses files above the size limit (50 MB by default); the file is deleted after 24 hours by default.",
        annotations = McpTool.McpAnnotations(
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = true,
        ),
    )
    fun downloadJiraAttachment(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT)
        environment: String,
        @McpToolParam(required = true, description = "Id of the attachment, as get_jira_issue reports it, for example 20001.")
        attachmentId: String,
    ): String {
        val instance = jiraRegistry.requireInstance(environment)
        val attachment = instance.attachment(attachmentId)
        val id = attachment.path("id").asText()
        val fileName = attachment.path("filename").asText()
        val file = attachmentDirectory.download(id, fileName, attachment.path("size").asLong()) { target ->
            instance.downloadAttachment(id, target)
        }
        return objectMapper.writeValueAsString(
            mapOf(
                "id" to id,
                "filename" to fileName,
                "size" to attachment.path("size").asLong(),
                "mimeType" to attachment.path("mimeType").asText(),
                "path" to attachmentDirectory.clientPath(file),
            ),
        )
    }

    @McpTool(
        name = "jira_api_request",
        description = "GET from any Jira REST endpoint the other tools do not cover; returns Jira's JSON as is. " +
            "Prefer /rest/api/2 paths (wiki markup, not ADF). E.g. /rest/api/2/user/search?query=<name> " +
            "(accountId), /rest/api/2/field, /rest/api/2/issueLinkType, /rest/api/2/project/<key>/components, " +
            "/rest/agile/1.0/board?projectKeyOrId=<key>. A body sends POST, only to issue/bulkfetch, " +
            "search/approximate-count and jql/parse. Cut at the server's size limit; narrow with jq.",
        annotations = McpTool.McpAnnotations(
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = true,
        ),
    )
    fun jiraApiRequest(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT)
        environment: String,
        @McpToolParam(
            required = true,
            description = "Endpoint path starting with a slash, including any query string. It is appended to " +
                "the configured address and cannot lead anywhere else.",
        )
        endpoint: String,
        @McpToolParam(required = false, description = JQ_EXPRESSION)
        jq: String?,
        @McpToolParam(
            required = false,
            description = "JSON body, for the endpoints that read through POST only, for example " +
                "{\"issueIdsOrKeys\": [\"SHOP-1\", \"SHOP-2\"], \"fields\": [\"summary\", \"status\"]} for bulkfetch.",
        )
        body: String?,
    ): String {
        val instance = jiraRegistry.requireInstance(environment)
        val answer = if (body.isNullOrBlank()) {
            instance.get(endpoint)
        } else {
            require(READING_POST_PATH.matches(endpoint.substringBefore('?').trimEnd('/'))) {
                "A body is sent as POST only to the endpoints that read through it: /rest/api/2/issue/bulkfetch, " +
                    "/rest/api/2/search/approximate-count and /rest/api/2/jql/parse. jira_api_write changes things."
            }
            instance.read("POST", endpoint, body)
        }
        return JsonNarrowing.narrow(answer, jq, instance.settings.maxResponseCharacters)
    }

    private fun narrow(instance: JiraInstance, answer: String): String =
        JsonNarrowing.narrow(answer, jqExpression = null, instance.settings.maxResponseCharacters)

    /** One line per issue, so a list becomes text joined by commas and anything nested its JSON. */
    private fun cell(value: JsonNode): String? {
        val simplified = JiraIssueAssembler.simplify(value) ?: return null
        return when {
            simplified.isValueNode -> simplified.asText()
            simplified.isArray && simplified.all(JsonNode::isValueNode) -> simplified.joinToString(", ", transform = JsonNode::asText)
            else -> objectMapper.writeValueAsString(simplified)
        }
    }

    private fun instant(text: String?): Instant? {
        val value = text?.trim()?.takeIf(String::isNotEmpty) ?: return null
        return try {
            if (value.length == DATE_LENGTH) LocalDate.parse(value).atStartOfDay().toInstant(ZoneOffset.UTC) else OffsetDateTime.parse(value).toInstant()
        } catch (failure: DateTimeParseException) {
            throw IllegalArgumentException("'$value' is not a time: $TIME_FORMAT", failure)
        }
    }

    private companion object {
        /** Each issue takes three or four requests at once, which keeps well within Jira's burst limits. */
        const val MAX_ISSUES_AT_ONCE = 10
        const val DEFAULT_SIMILAR = 10
        const val MAX_SIMILAR = 50

        /** Two decimal places tell the ranking apart; the eight Rovo gives only cost tokens. */
        const val SCORE_PRECISION = 100.0
        const val DEFAULT_SEARCH_LIMIT = 50
        const val MAX_SEARCH_LIMIT = 100
        val DEFAULT_SEARCH_FIELDS = listOf("summary", "status", "issuetype", "priority", "assignee", "updated")
        const val DEFAULT_SEARCH_FIELDS_TEXT = "summary, status, issuetype, priority, assignee and updated"
        const val TIME_FORMAT = "a date such as 2026-11-01 (midnight UTC) or a time with its offset such as 2026-11-01T09:00+01:00."
        const val DATE_LENGTH = 10
        const val SECONDS_PER_HOUR = 3600.0

        /** Endpoints that read although they take a POST; nothing else goes out as one from here. */
        val READING_POST_PATH = Regex("/rest/api/[23]/(issue/bulkfetch|search/approximate-count|jql/parse)")
    }
}
