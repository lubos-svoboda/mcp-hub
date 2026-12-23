package cz.lubos.mcphub.tool

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import cz.lubos.mcphub.jira.AttachmentDirectory
import cz.lubos.mcphub.jira.IssueChange
import cz.lubos.mcphub.jira.JiraEdits
import cz.lubos.mcphub.jira.JiraInstance
import cz.lubos.mcphub.jira.JiraInstance.Companion.ATTACHMENT_ENDPOINT
import cz.lubos.mcphub.jira.JiraInstance.Companion.ISSUE_ENDPOINT
import cz.lubos.mcphub.jira.JiraInstance.Companion.ISSUE_LINK_ENDPOINT
import cz.lubos.mcphub.jira.JiraRegistry
import cz.lubos.mcphub.logging.KIND
import cz.lubos.mcphub.logging.WRITE
import cz.lubos.mcphub.logging.loggedContent
import org.slf4j.LoggerFactory
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.McpToolParam
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.OffsetDateTime

/**
 * Kept apart from the reading tools, like the database's writing tool. Every tool here changes Jira only
 * on an instance that is not read-only, and only in an issue of one of the instance's projects.
 */
@Component
class JiraWriteTools(
    private val jiraRegistry: JiraRegistry,
    private val attachmentDirectory: AttachmentDirectory,
) {

    private val logger = LoggerFactory.getLogger(this.javaClass)
    private val objectMapper = ObjectMapper()

    @McpTool(
        name = "create_jira_issue",
        description = "Creates a Jira issue (a sub-task when parent is given). Returns {key, url}. Description: " +
            WIKI_MARKUP + " Other fields go into fields by id; required ones per type: jira_api_request " +
            "/rest/api/2/issue/createmeta/<project>/issuetypes/<typeId>. " + WRITE_RULES,
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = false, openWorldHint = true),
    )
    fun createJiraIssue(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT) environment: String,
        @McpToolParam(required = true, description = "Project key, for example SHOP.") project: String,
        @McpToolParam(required = true, description = "Issue type by name or id, for example Story, Bug, Task or Sub-task.") issueType: String,
        @McpToolParam(required = true, description = "Summary, the issue's title.") summary: String,
        @McpToolParam(required = false, description = DESCRIPTION) description: String?,
        @McpToolParam(required = false, description = PRIORITY) priority: String?,
        @McpToolParam(required = false, description = PARENT) parent: String?,
        @McpToolParam(required = false, description = "Labels to set.") labels: List<String>?,
        @McpToolParam(required = false, description = "Component names to set.") components: List<String>?,
        @McpToolParam(required = false, description = ASSIGNEE) assigneeAccountId: String?,
        @McpToolParam(required = false, description = FIELDS) fields: String?,
    ): String {
        val projectKey = project.trim().uppercase()
        val instance = writableInstance(environment, projectKey)
        val change = IssueChange(
            summary = summary,
            description = description,
            priority = priority,
            parent = parent,
            assigneeAccountId = assigneeAccountId,
            addLabels = labels.orEmpty(),
            addComponents = components.orEmpty(),
            fields = fields,
        )
        val created = objectMapper.readTree(change(instance, "POST", ISSUE_ENDPOINT, JiraEdits.createIssue(projectKey, issueType, change)))
        val key = created.path("key").asText()
        return objectMapper.writeValueAsString(mapOf("key" to key, "url" to instance.browseUrl(key)))
    }

    @McpTool(
        name = "update_jira_issue",
        description = "Changes the given fields of one Jira issue; returns a confirmation. Labels and components " +
            "are added/removed one by one, others stay. A description replaces the old one whole, with no check " +
            "for changes made meanwhile: read the issue first. Description: " + WIKI_MARKUP + " Other fields go " +
            "into fields by id, e.g. {\"customfield_10020\": <sprintId>}, {\"assignee\": null}; allowed values: " +
            "jira_api_request /rest/api/2/issue/<key>/editmeta. " + WRITE_RULES,
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true, idempotentHint = true, openWorldHint = true),
    )
    fun updateJiraIssue(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT) environment: String,
        @McpToolParam(required = true, description = JIRA_ISSUE_KEY) key: String,
        @McpToolParam(required = false, description = "New summary.") summary: String?,
        @McpToolParam(required = false, description = DESCRIPTION) description: String?,
        @McpToolParam(required = false, description = PRIORITY) priority: String?,
        @McpToolParam(required = false, description = PARENT) parent: String?,
        @McpToolParam(required = false, description = ASSIGNEE) assigneeAccountId: String?,
        @McpToolParam(required = false, description = "Labels to add.") addLabels: List<String>?,
        @McpToolParam(required = false, description = "Labels to remove.") removeLabels: List<String>?,
        @McpToolParam(required = false, description = "Component names to add.") addComponents: List<String>?,
        @McpToolParam(required = false, description = "Component names to remove.") removeComponents: List<String>?,
        @McpToolParam(required = false, description = FIELDS) fields: String?,
    ): String {
        val issueKey = JiraInstance.requireIssueKey(key)
        val instance = writableInstance(environment, JiraInstance.projectOf(issueKey))
        val change = IssueChange(
            summary = summary,
            description = description,
            priority = priority,
            parent = parent,
            assigneeAccountId = assigneeAccountId,
            addLabels = addLabels.orEmpty(),
            removeLabels = removeLabels.orEmpty(),
            addComponents = addComponents.orEmpty(),
            removeComponents = removeComponents.orEmpty(),
            fields = fields,
        )
        change(instance, "PUT", "$ISSUE_ENDPOINT/$issueKey", JiraEdits.updateIssue(change))
        return "Updated $issueKey."
    }

    @McpTool(
        name = "transition_jira_issue",
        description = "Moves a Jira issue to another status; returns a confirmation. Only the transitions " +
            "get_jira_issue lists for the issue now work. Some need fields, e.g. {\"resolution\": {\"name\": " +
            "\"Done\"}}. " + WRITE_RULES,
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = false, openWorldHint = true),
    )
    fun transitionJiraIssue(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT) environment: String,
        @McpToolParam(required = true, description = JIRA_ISSUE_KEY) key: String,
        @McpToolParam(required = true, description = "Id of the transition, as get_jira_issue lists it, for example 31.") transitionId: String,
        @McpToolParam(required = false, description = "Fields the transition's screen asks for, as a JSON object keyed by field id.") fields: String?,
    ): String {
        val issueKey = JiraInstance.requireIssueKey(key)
        val instance = writableInstance(environment, JiraInstance.projectOf(issueKey))
        change(instance, "POST", "$ISSUE_ENDPOINT/$issueKey/transitions", JiraEdits.transition(transitionId, fields))
        return "Moved $issueKey through transition $transitionId."
    }

    @McpTool(
        name = "comment_jira_issue",
        description = "Adds (body), replaces (commentId, body) or deletes (commentId, cannot be undone) a comment " +
            "of a Jira issue; returns a confirmation with the comment's id. Body: " + WIKI_MARKUP + " The comment " +
            "is visible to everyone who sees the issue. " + WRITE_RULES,
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true, idempotentHint = false, openWorldHint = true),
    )
    fun commentJiraIssue(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT) environment: String,
        @McpToolParam(required = true, description = JIRA_ISSUE_KEY) key: String,
        @McpToolParam(required = true, description = "add, update or delete.") action: String,
        @McpToolParam(required = false, description = "Text of the comment in Jira wiki markup.") body: String?,
        @McpToolParam(required = false, description = "Id of the comment, as get_jira_issue lists it; for update and delete.") commentId: String?,
    ): String {
        val issueKey = JiraInstance.requireIssueKey(key)
        val instance = writableInstance(environment, JiraInstance.projectOf(issueKey))
        val comments = "$ISSUE_ENDPOINT/$issueKey/comment"
        return when (action(action, "add", "update", "delete")) {
            "add" -> {
                val created = objectMapper.readTree(change(instance, "POST", comments, JiraEdits.comment(body)))
                "Added comment ${created.path("id").asText()} to $issueKey."
            }
            "update" -> {
                val id = JiraInstance.requireNumericId(requireNotNull(commentId) { "update needs commentId." }, "comment id")
                change(instance, "PUT", "$comments/$id", JiraEdits.comment(body))
                "Changed comment $id of $issueKey."
            }
            else -> {
                val id = JiraInstance.requireNumericId(requireNotNull(commentId) { "delete needs commentId." }, "comment id")
                change(instance, "DELETE", "$comments/$id", null)
                "Deleted comment $id of $issueKey."
            }
        }
    }

    @McpTool(
        name = "link_jira_issues",
        description = "Links two Jira issues or removes a link; returns a confirmation. link reads as a sentence: " +
            "key SHOP-1, linkType Blocks, otherKey SHOP-2 means SHOP-1 blocks SHOP-2 (types: jira_api_request " +
            "/rest/api/2/issueLinkType). unlink takes the linkId get_jira_issue lists. key must be in the " +
            "instance's projects, otherKey may be in any. " + WRITE_RULES,
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true, idempotentHint = false, openWorldHint = true),
    )
    fun linkJiraIssues(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT) environment: String,
        @McpToolParam(required = true, description = "link or unlink.") action: String,
        @McpToolParam(required = false, description = "The issue the sentence starts with, for link.") key: String?,
        @McpToolParam(required = false, description = "Link type by name or id, for example Blocks or Relates; for link.") linkType: String?,
        @McpToolParam(required = false, description = "The other issue, for link.") otherKey: String?,
        @McpToolParam(required = false, description = "Id of the link to remove, for unlink.") linkId: String?,
    ): String =
        when (action(action, "link", "unlink")) {
            "link" -> {
                val issueKey = JiraInstance.requireIssueKey(requireNotNull(key) { "link needs key." })
                val other = JiraInstance.requireIssueKey(requireNotNull(otherKey) { "link needs otherKey." })
                val type = requireNotNull(linkType?.takeIf(String::isNotBlank)) { "link needs linkType." }
                val instance = writableInstance(environment, JiraInstance.projectOf(issueKey))
                change(instance, "POST", ISSUE_LINK_ENDPOINT, JiraEdits.link(type, issueKey, other))
                "Linked $issueKey ($type) to $other."
            }
            else -> {
                val id = JiraInstance.requireNumericId(requireNotNull(linkId) { "unlink needs linkId." }, "link id")
                val instance = writableInstance(environment)
                // A link belongs to two issues; it may be removed when one of them is in a permitted project.
                val link = instance.getJson("$ISSUE_LINK_ENDPOINT/$id")
                val keys = listOf("inwardIssue", "outwardIssue").map { link.path(it).path("key").asText() }
                writableInstance(environment, *keys.map(JiraInstance::projectOf).toTypedArray())
                change(instance, "DELETE", "$ISSUE_LINK_ENDPOINT/$id", null)
                "Removed link $id between ${keys.joinToString(" and ")}."
            }
        }

    @McpTool(
        name = "worklog_jira_issue",
        description = "Logs work on a Jira issue (add: timeSpent like 1d 2h 30m, started with its offset or now, " +
            "optional comment in Jira wiki markup) or deletes a worklog (delete: worklogId); returns a " +
            "confirmation with the worklog's id. Logged as the API token's account; Jira adjusts the remaining " +
            "estimate. " + WRITE_RULES,
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true, idempotentHint = false, openWorldHint = true),
    )
    fun worklogJiraIssue(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT) environment: String,
        @McpToolParam(required = true, description = JIRA_ISSUE_KEY) key: String,
        @McpToolParam(required = true, description = "add or delete.") action: String,
        @McpToolParam(required = false, description = "Time spent, for example 2h 30m; for add.") timeSpent: String?,
        @McpToolParam(required = false, description = "When the work started, with its offset, for example 2026-11-30T09:00+01:00; for add.") started: String?,
        @McpToolParam(required = false, description = "What the work was, in Jira wiki markup; for add.") comment: String?,
        @McpToolParam(required = false, description = "Id of the worklog, for delete.") worklogId: String?,
    ): String {
        val issueKey = JiraInstance.requireIssueKey(key)
        val instance = writableInstance(environment, JiraInstance.projectOf(issueKey))
        val worklogs = "$ISSUE_ENDPOINT/$issueKey/worklog"
        return when (action(action, "add", "delete")) {
            "add" -> {
                val body = JiraEdits.worklog(timeSpent, started, comment, OffsetDateTime.now(Clock.systemDefaultZone()))
                val created = objectMapper.readTree(change(instance, "POST", worklogs, body))
                "Logged ${created.path("timeSpent").asText()} on $issueKey as worklog ${created.path("id").asText()}."
            }
            else -> {
                val id = JiraInstance.requireNumericId(requireNotNull(worklogId) { "delete needs worklogId." }, "worklog id")
                change(instance, "DELETE", "$worklogs/$id", null)
                "Deleted worklog $id of $issueKey."
            }
        }
    }

    @McpTool(
        name = "upload_jira_attachment",
        description = "Attaches a file to a Jira issue and then deletes it from the hub's attachment folder " +
            "(a folder the user configured; put the file there first). Returns [{id, filename, size}]. Show an " +
            "image in a description or comment as !<filename>! or !<filename>|thumbnail!. Refuses paths outside " +
            "the folder and files above the size limit (50 MB by default). " + WRITE_RULES,
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = false, openWorldHint = true),
    )
    fun uploadJiraAttachment(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT) environment: String,
        @McpToolParam(required = true, description = JIRA_ISSUE_KEY) key: String,
        @McpToolParam(required = true, description = "The file, relative to the attachment folder or a full path inside it.") path: String,
    ): String {
        val issueKey = JiraInstance.requireIssueKey(key)
        val instance = writableInstance(environment, JiraInstance.projectOf(issueKey))
        val file = attachmentDirectory.fileToUpload(path)
        val uploaded = instance.uploadAttachment(issueKey, file, file.fileName.toString())
        val settings = instance.settings
        logger.atInfo().addKeyValue(KIND, WRITE).log(
            "Changed {}: attached {} to {}", instance.name, settings.loggedContent(file.fileName.toString()), settings.loggedContent(issueKey),
        )
        // Deleted only once Jira holds the file; a failed upload leaves it for another try.
        attachmentDirectory.delete(file)
        return objectMapper.writeValueAsString(
            uploaded.map { attachment ->
                mapOf("id" to attachment.path("id").asText(), "filename" to attachment.path("filename").asText(), "size" to attachment.path("size").asLong())
            },
        )
    }

    @McpTool(
        name = "delete_jira_attachment",
        description = "Deletes an attachment of a Jira issue, after checking it belongs to that issue; cannot be " +
            "undone. Returns a confirmation. Ids: get_jira_issue. " + WRITE_RULES,
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true, idempotentHint = true, openWorldHint = true),
    )
    fun deleteJiraAttachment(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT) environment: String,
        @McpToolParam(required = true, description = "Key of the issue the attachment belongs to, for example SHOP-1234.") key: String,
        @McpToolParam(required = true, description = "Id of the attachment, for example 20001.") attachmentId: String,
    ): String {
        val issueKey = JiraInstance.requireIssueKey(key)
        val id = JiraInstance.requireNumericId(attachmentId, "attachment id")
        val instance = writableInstance(environment, JiraInstance.projectOf(issueKey))
        // An attachment does not name its issue, so the issue is asked whether it holds it.
        val attachments = instance.getJson("$ISSUE_ENDPOINT/$issueKey?fields=attachment").path("fields").path("attachment")
        require(attachments.any { it.path("id").asText() == id }) { "$issueKey has no attachment $id." }
        change(instance, "DELETE", "$ATTACHMENT_ENDPOINT/$id", null)
        return "Deleted attachment $id of $issueKey."
    }

    @McpTool(
        name = "jira_api_write",
        description = "POST, PUT or DELETE to a Jira REST endpoint the other tools do not cover; returns Jira's " +
            "answer as is (empty for 204). Prefer /rest/api/2 paths (wiki markup). Only requests whose issues the " +
            "hub can tell are sent: /rest/api/2/issue/<key>…, /rest/agile/1.0/issue/<key>…, creating an issue, " +
            "issue links, and Agile moves listing issues in the body, e.g. POST /rest/agile/1.0/sprint/<id>/issue " +
            "{\"issues\": [\"SHOP-1\"]}. Anything else, or a path with \"..\" or escapes, is refused. " + WRITE_RULES,
        annotations = McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true, idempotentHint = false, openWorldHint = true),
    )
    fun jiraApiWrite(
        @McpToolParam(required = true, description = JIRA_ENVIRONMENT) environment: String,
        @McpToolParam(required = true, description = "POST, PUT or DELETE.") method: String,
        @McpToolParam(
            required = true,
            description = "Endpoint path starting with a slash, including any query string, for example /rest/api/2/issue/SHOP-1234/watchers.",
        )
        endpoint: String,
        @McpToolParam(required = false, description = "JSON request body, when the endpoint takes one.") body: String?,
    ): String {
        val upperCasedMethod = method.trim().uppercase()
        require(upperCasedMethod in listOf("POST", "PUT", "DELETE")) {
            "Use jira_api_request for reading; this tool only sends POST, PUT or DELETE."
        }
        val instance = writableInstance(environment)
        // Every group must hold a permitted project; within a group one is enough, as for the two ends of a link.
        projectGroupsChangedBy(instance, upperCasedMethod, endpoint, body).forEach { group -> writableInstance(environment, *group.toTypedArray()) }
        return change(instance, upperCasedMethod, endpoint, body)
    }

    /**
     * The projects a raw request changes, read from its path and body. A request whose issues cannot be
     * told is refused, so that no path, such as one naming an attachment or a sprint, gets past the projects.
     */
    private fun projectGroupsChangedBy(instance: JiraInstance, method: String, endpoint: String, body: String?): List<List<String>> {
        val path = endpoint.substringBefore('?').trimEnd('/')
        // A server resolving them would send /issue/SHOP-1/../../2/attachment/1 somewhere the check never saw.
        require(PATH_ESCAPES.none { path.contains(it, ignoreCase = true) }) {
            "The endpoint must not contain \"..\" or an escaped dot or slash, which would lead past the check of the projects."
        }
        // Read only where the body tells the issues; elsewhere it may be any JSON, such as the plain text a watcher is.
        val parsedBody by lazy { body?.let { JiraEdits.jsonObject(it, "body") } }
        val issuesInBody = { parsedBody?.path("issues")?.map(JsonNode::asText).orEmpty() }
        return when {
            ISSUE_COLLECTION_PATH.matches(path) && method == "POST" -> {
                val project = parsedBody?.path("fields")?.path("project")?.path("key")?.asText(null)
                listOf(listOf(requireNotNull(project) { "A new issue names its project by key in fields.project.key." }.uppercase()))
            }
            ISSUE_LINK_COLLECTION_PATH.matches(path) && method == "POST" -> {
                val link = requireNotNull(parsedBody) { "A new link names its issues in inwardIssue.key and outwardIssue.key." }
                listOf(listOf("inwardIssue", "outwardIssue").map { side -> JiraInstance.projectOf(link.path(side).path("key").asText("")) })
            }
            ISSUE_LINK_PATH.matches(path) -> {
                val link = instance.getJson("$ISSUE_LINK_ENDPOINT/${ISSUE_LINK_PATH.matchEntire(path)!!.groupValues[1]}")
                listOf(listOf("inwardIssue", "outwardIssue").map { side -> JiraInstance.projectOf(link.path(side).path("key").asText("")) })
            }
            AGILE_ISSUE_LIST_PATH.matches(path) -> {
                val issues = issuesInBody()
                require(issues.isNotEmpty()) { "The body names the issues to move in issues, for example {\"issues\": [\"SHOP-1234\"]}." }
                val epic = AGILE_ISSUE_LIST_PATH.matchEntire(path)!!.groupValues[2].takeIf { it.isNotEmpty() && it != "none" }
                (issues + listOfNotNull(epic)).map { listOf(JiraInstance.projectOf(it)) }
            }
            else -> {
                val key = ISSUE_PATH.matchEntire(path)?.groupValues?.get(1) ?: AGILE_ISSUE_PATH.matchEntire(path)?.groupValues?.get(1)
                require(key != null && !key.all(Char::isDigit) && key !in ISSUE_SUB_RESOURCES) { UNATTRIBUTABLE }
                listOf(listOf(JiraInstance.projectOf(key)))
            }
        }
    }

    /**
     * Refuses before anything reaches Jira. With several projects named, one permitted is enough: a link
     * may reach into a project the instance does not change.
     */
    private fun writableInstance(environment: String, vararg projects: String): JiraInstance {
        val instance = jiraRegistry.requireInstance(environment)
        if (instance.readOnly) {
            throw IllegalArgumentException(writableInstancesMessage(environment))
        }
        require(projects.isEmpty() || projects.any { it in instance.writableProjects }) {
            "Jira instance ${instance.name} changes issues of ${instance.writableProjects.sorted().joinToString()} only, " +
                "not of ${projects.distinct().joinToString()}."
        }
        return instance
    }

    private fun change(instance: JiraInstance, method: String, endpoint: String, body: String?): String {
        val answer = instance.write(method, endpoint, body)
        // The only trace a change leaves behind.
        val loggedEndpoint = instance.settings.loggedContent(endpoint.substringBefore('?'))
        logger.atInfo().addKeyValue(KIND, WRITE).addKeyValue("method", method).addKeyValue("endpoint", loggedEndpoint)
            .log("Changed {}: {} {}", instance.name, method, loggedEndpoint)
        return answer
    }

    private fun action(requested: String, vararg allowed: String): String {
        val action = requested.trim().lowercase()
        require(action in allowed) { "action must be ${allowed.joinToString(" or ")}, not '$requested'." }
        return action
    }

    private fun writableInstancesMessage(requestedName: String): String {
        val writableNames = jiraRegistry.all().filterNot(JiraInstance::readOnly).map { it.name }.sorted()
        if (writableNames.isEmpty()) {
            return "Jira instance $requestedName is read-only, and so is every other one on this server."
        }
        return "Jira instance $requestedName is read-only. Writable instances: ${writableNames.joinToString()}."
    }

    private companion object {
        const val WRITE_RULES = "Writable Jira instances only, and only issues of the instance's projects; " +
            "Jira notifies the issue's watchers."
        const val WIKI_MARKUP = "Jira wiki markup (REST API v2), not Markdown: h2., *bold*, {{mono}}, {code}..{code}, " +
            "* list, [text|url], [~accountid:<id>], !image.png!."
        const val DESCRIPTION = "Description in Jira wiki markup, not Markdown."
        const val PRIORITY = "Priority by name or id, for example 3. Medium."
        const val PARENT = "Key of the parent issue, for example an epic."
        const val ASSIGNEE = "accountId of the assignee; jira_api_request with /rest/api/2/user/search?query=<name> finds it."
        const val FIELDS = "Further fields as a JSON object keyed by field id, for example {\"customfield_10020\": 20} for a sprint."

        const val UNATTRIBUTABLE = "jira_api_write sends only requests whose issues it can tell, so that the " +
            "instance's projects hold: a path under /rest/api/2/issue/<key> or /rest/agile/1.0/issue/<key>, POST " +
            "/rest/api/2/issue, /rest/api/2/issueLink, and the Agile endpoints that move the issues listed in the " +
            "body (sprint, backlog, epic, rank). An issue is named by its key, not its numeric id; " +
            "delete_jira_attachment deletes an attachment."

        val PATH_ESCAPES = listOf("..", "%2e", "%2f", "%5c", "\\")

        val ISSUE_PATH = Regex("/rest/api/[23]/issue/([^/]+)(/.*)?")
        val ISSUE_COLLECTION_PATH = Regex("/rest/api/[23]/issue")
        val ISSUE_LINK_COLLECTION_PATH = Regex("/rest/api/[23]/issueLink")
        val ISSUE_LINK_PATH = Regex("/rest/api/[23]/issueLink/([0-9]+)")
        val AGILE_ISSUE_PATH = Regex("/rest/agile/1\\.0/issue/([^/]+)(/.*)?")

        /** Moves the issues listed in the body; the second group is the epic the issues move into. */
        val AGILE_ISSUE_LIST_PATH = Regex("/rest/agile/1\\.0/(sprint/[0-9]+/issue|backlog/issue|epic/([^/]+)/issue|issue/rank)")

        /** Collections under /issue that are not an issue, such as bulk creation, whose issues the path does not tell. */
        val ISSUE_SUB_RESOURCES = setOf("bulk", "archive", "unarchive", "createmeta", "picker", "properties", "watching", "bulkfetch", "rank")
    }
}
