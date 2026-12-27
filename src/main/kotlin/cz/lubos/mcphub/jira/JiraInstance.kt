package cz.lubos.mcphub.jira

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import cz.lubos.mcphub.config.EnvironmentSettings
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.database.CredentialRefusal
import cz.lubos.mcphub.http.HttpApi
import cz.lubos.mcphub.target.ProbeTarget
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * A Jira Cloud site reached through its REST API v2, which takes and gives text fields as plain wiki
 * markup rather than as Atlassian Document Format, signed in with an e-mail address and an API token.
 */
class JiraInstance(
    val settings: EnvironmentSettings,
    baseUrl: String,
    email: String,
    token: String,
    /** Keys of the projects the writing tools may change; empty for a read-only instance. */
    val writableProjects: Set<String>,
    httpClient: HttpClient,
    private val clock: Clock = Clock.systemUTC(),
    private val pause: (Duration) -> Unit = { Thread.sleep(it) },
) : ProbeTarget {

    override val name: String get() = settings.name
    override val description: String get() = settings.description
    override val type: EnvironmentType get() = settings.type
    override val readOnly: Boolean get() = settings.readOnly
    override val tags: List<String> get() = settings.tags

    private val api = HttpApi(
        serviceName = "Jira",
        baseUrl = baseUrl,
        authorization = "Basic " + Base64.getEncoder().encodeToString("$email:$token".toByteArray(StandardCharsets.UTF_8)),
        httpClient = httpClient,
        requestTimeout = Duration.ofSeconds(settings.socketReadTimeoutSeconds.toLong()),
    )
    private val objectMapper = ObjectMapper()

    @Volatile
    private var refusal: CredentialRefusal? = null

    /** Until a request has succeeded, requests go one at a time, so wrong credentials cost one failed sign-in. */
    @Volatile
    private var credentialsAccepted = false

    private val signInLock = ReentrantLock()

    fun browseUrl(issueKey: String): String = "${api.baseUri}/browse/$issueKey"

    /** Asks who the token belongs to, which a wrong token cannot answer. */
    override fun checkReachable(): String? {
        get(MYSELF_ENDPOINT)
        return null
    }

    override fun credentialRefusal(): CredentialRefusal? = refusal

    override fun allowOneSignInAttempt() {
        signInLock.withLock { refusal = null }
    }

    fun get(endpoint: String): String = text("GET", endpoint, null)

    fun getJson(endpoint: String): JsonNode = objectMapper.readTree(get(endpoint))

    /** Sends a change; the answer is empty when Jira answers 204, as it does for most edits. */
    fun write(method: String, endpoint: String, body: String?): String = text(method, endpoint, body)

    /**
     * The issue with every field, the names of its custom fields and the transitions available now; its
     * remote links, its children and, when asked for, its history are read at the same time.
     */
    fun issue(issueKey: String, withChangelog: Boolean): JiraIssueParts =
        Executors.newVirtualThreadPerTaskExecutor().use { executor ->
            val issue = executor.supply { getJson("$ISSUE_ENDPOINT/$issueKey?fields=*all&expand=names,transitions") }
            val remoteLinks = executor.supply { getJson("$ISSUE_ENDPOINT/$issueKey/remotelink") }
            val children = executor.supply { searchAll("parent = $issueKey", listOf("summary")) }
            val changelog = if (withChangelog) executor.supply { pagedValues("$ISSUE_ENDPOINT/$issueKey/changelog", "values") } else null
            val issueNode = issue.result()
            // The issue carries the first comments and worklogs only; the rest is read when it reports more.
            val comments = executor.supply { complete(issueNode.path("fields").path("comment"), "comments", "$ISSUE_ENDPOINT/$issueKey/comment") }
            val worklogs = executor.supply { complete(issueNode.path("fields").path("worklog"), "worklogs", "$ISSUE_ENDPOINT/$issueKey/worklog") }
            val sections = linkedMapOf(
                "comments" to comments.result(),
                "worklogs" to worklogs.result(),
                "children" to children.result(),
            ).apply { changelog?.let { put("changelog", it.result()) } }
            JiraIssueParts(
                issue = issueNode,
                comments = sections.getValue("comments").values,
                worklogs = sections.getValue("worklogs").values,
                remoteLinks = remoteLinks.result().toList(),
                children = sections.getValue("children").values,
                changelog = sections["changelog"]?.values,
                cutOff = sections.filterValues { !it.complete }.map { (section, paged) -> "$section after the first ${paged.values.size}" },
            )
        }

    /** One page of issues; [nextPageToken] comes from the previous page. */
    fun search(jql: String, fields: List<String>, limit: Int, nextPageToken: String?): JsonNode =
        getJson(searchEndpoint(jql, fields, limit, nextPageToken))

    /**
     * How many issues a query matches, which a page of the search no longer says. Jira counts from an
     * index that may lag a few seconds behind the issues themselves.
     */
    fun approximateCount(jql: String): Long =
        objectMapper.readTree(read("POST", APPROXIMATE_COUNT_ENDPOINT, objectMapper.writeValueAsString(mapOf("jql" to jql)))).path("count").asLong()

    /** For the few endpoints that read but take their question as the body of a POST. */
    fun read(method: String, endpoint: String, body: String?): String = text(method, endpoint, body)

    /**
     * Issues alike in meaning, as Rovo's graph inference ranks them, most alike first. The REST API has no
     * such search; this is the GraphQL query `twg jira workitem similar` sends, which takes the API token
     * too (measured on Jira Cloud). The answer carries the key, the summary and a score from 0 to 1.
     */
    fun similarIssues(issueKey: String, limit: Int): List<JsonNode> {
        val workspace = workspaceContext()
        val issueId = getJson("$ISSUE_ENDPOINT/$issueKey?fields=summary").path("id").asText()
        val answer = graphQl(
            SIMILAR_ITEMS_QUERY,
            mapOf("input" to mapOf("jiraItemAri" to "ari:cloud:jira:${workspace.cloudId}:issue/$issueId", "limit" to limit)),
            mapOf("X-Query-Context" to "ari:cloud:jira:${workspace.cloudId}:workspace/${workspace.activationId}"),
        )
        return answer.path("graphInference_getSimilarJiraItems").path("items").toList()
    }

    /**
     * Which site and which Jira the graph is asked about. Both stay the same for as long as the site
     * exists, so they are asked for once and kept.
     */
    private fun workspaceContext(): WorkspaceContext =
        workspace ?: run {
            val cloudId = getJson(TENANT_INFO_ENDPOINT).path("cloudId").asText()
            val activationId = graphQl(ACTIVATION_QUERY, mapOf("cloudIds" to listOf(cloudId)))
                .path("tenantContexts").path(0).path("activationIdByProduct").path("active").asText()
            check(cloudId.isNotEmpty() && activationId.isNotEmpty()) { "Jira did not tell which site and which Jira it is." }
            WorkspaceContext(cloudId, activationId).also { workspace = it }
        }

    /** GraphQL answers its own errors with HTTP 200, so they are looked for in the answer. */
    private fun graphQl(query: String, variables: Map<String, Any>, headers: Map<String, String> = emptyMap()): JsonNode {
        val operation = OPERATION_NAME.find(query)?.groupValues?.get(1)
        val body = objectMapper.writeValueAsString(mapOf("operationName" to operation, "query" to query, "variables" to variables))
        val answer = objectMapper.readTree(text("POST", GRAPHQL_ENDPOINT, body, headers))
        val errors = answer.path("errors").map { it.path("message").asText() }
        check(errors.isEmpty() || answer.path("data").let { it.isObject && !it.isEmpty }) {
            "Atlassian's GraphQL gateway refused $operation: ${errors.joinToString("; ")}"
        }
        return answer.path("data")
    }

    private data class WorkspaceContext(val cloudId: String, val activationId: String)

    @Volatile
    private var workspace: WorkspaceContext? = null

    fun worklogs(issueKey: String, startedAfter: Instant?, startedBefore: Instant?): PagedValues {
        val filter = buildString {
            startedAfter?.let { append("&startedAfter=").append(it.toEpochMilli()) }
            startedBefore?.let { append("&startedBefore=").append(it.toEpochMilli()) }
        }
        return pagedValues("$ISSUE_ENDPOINT/$issueKey/worklog", "worklogs", filter)
    }

    fun attachment(attachmentId: String): JsonNode = getJson("$ATTACHMENT_ENDPOINT/${requireAttachmentId(attachmentId)}")

    /**
     * Without redirect=false Jira answers with a redirect to Atlassian's media service, which is another
     * host; the credentials are never sent there (measured on Jira Cloud).
     */
    fun downloadAttachment(attachmentId: String, target: Path) {
        val endpoint = "$ATTACHMENT_ENDPOINT/content/${requireAttachmentId(attachmentId)}?redirect=false"
        // Decoded leniently: an error page in another charset must not hide the status behind a decoding error.
        val errorText = { response: HttpResponse<Path> ->
            String(Files.readAllBytes(response.body()), StandardCharsets.UTF_8).also { Files.deleteIfExists(response.body()) }
        }
        guarded("GET", endpoint, errorText) {
            // Truncated, because a read refused for a moment is sent again into the same file.
            val intoTarget = HttpResponse.BodyHandlers.ofFile(target, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
            api.exchange("GET", endpoint, null, HttpApi.JSON, emptyMap(), intoTarget)
        }
    }

    fun uploadAttachment(issueKey: String, file: Path, fileName: String): JsonNode {
        val endpoint = "$ISSUE_ENDPOINT/$issueKey/attachments"
        val boundary = "mcp-hub-" + UUID.randomUUID()
        val head = "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; ${contentDispositionFileName(fileName)}\r\n" +
            "Content-Type: application/octet-stream\r\n\r\n"
        val body = HttpRequest.BodyPublishers.concat(
            HttpRequest.BodyPublishers.ofString(head, StandardCharsets.UTF_8),
            HttpRequest.BodyPublishers.ofFile(file),
            HttpRequest.BodyPublishers.ofString("\r\n--$boundary--\r\n"),
        )
        val response = guarded("POST", endpoint, errorText = { it.body() }) {
            // Jira refuses an attachment without this header, as protection against cross-site requests.
            api.exchange(
                "POST", endpoint, body, "multipart/form-data; boundary=$boundary",
                mapOf("X-Atlassian-Token" to "no-check"), HttpResponse.BodyHandlers.ofString(),
            )
        }
        return objectMapper.readTree(response.body())
    }

    /**
     * The name twice: plain for servers that read only filename, and as filename* (RFC 5987) in UTF-8 for
     * those that read a name beyond ASCII from it. Quotes and line breaks are left out of the plain one, so
     * a file name cannot end the header early.
     */
    private fun contentDispositionFileName(fileName: String): String {
        val plain = fileName.filterNot { it == '"' || it == '\\' || it.isISOControl() }
        return "filename=\"$plain\"; filename*=UTF-8''${encode(fileName)}"
    }

    private fun text(method: String, endpoint: String, body: String?, headers: Map<String, String> = emptyMap()): String =
        guarded(method, endpoint, errorText = { it.body() }) { api.send(method, endpoint, body, headers = headers) }.body()

    /**
     * Every request passes here. Once Jira refuses the credentials nothing more is sent, because Jira
     * Cloud answers a run of failed sign-ins with a CAPTCHA that only a browser sign-in clears.
     */
    private fun <T> guarded(
        method: String,
        endpoint: String,
        errorText: (HttpResponse<T>) -> String,
        send: () -> HttpResponse<T>,
    ): HttpResponse<T> {
        requireNotRefused()
        val response = if (credentialsAccepted) {
            sendPacing(method, send)
        } else {
            signInLock.withLock {
                requireNotRefused()
                sendPacing(method, send)
            }
        }
        refusalReason(response, endpoint)?.let { reason ->
            credentialsAccepted = false
            val newRefusal = CredentialRefusal(clock.instant(), reason)
            refusal = newRefusal
            throw IllegalStateException(describe(newRefusal))
        }
        credentialsAccepted = true
        val status = response.statusCode()
        check(status != 429) { rateLimitMessage(response) }
        check(status in 200..299) { "Jira answered HTTP $status on $method $endpoint: ${jiraMessage(errorText(response))}" }
        return response
    }

    /** A read refused for a moment is tried once more; a change never is, so it cannot happen twice. */
    private fun <T> sendPacing(method: String, send: () -> HttpResponse<T>): HttpResponse<T> {
        val response = send()
        val waitSeconds = retryAfterSeconds(response)
        if (response.statusCode() != 429 || method != "GET" || waitSeconds == null || waitSeconds > MAX_RETRY_WAIT_SECONDS) {
            return response
        }
        pause(Duration.ofSeconds(waitSeconds))
        return send()
    }

    private fun requireNotRefused() {
        refusal?.let { throw IllegalStateException(describe(it)) }
    }

    /**
     * Only the REST API's 401 says the token is wrong. Atlassian's GraphQL gateway authorises on its own and
     * may answer 401 for a product the account cannot use, which must not stop every other tool.
     */
    private fun refusalReason(response: HttpResponse<*>, endpoint: String): String? {
        val loginReason = response.headers().firstValue("X-Seraph-LoginReason").orElse("")
        return when {
            "AUTHENTICATION_DENIED" in loginReason ->
                "Jira asks for a CAPTCHA after failed sign-ins (X-Seraph-LoginReason: $loginReason); sign in to Jira in a browser once to clear it"
            response.statusCode() == 401 && endpoint.startsWith(REST_API_PREFIX) ->
                "Jira refused the e-mail address and API token (HTTP 401): the token may have expired or been revoked"
            else -> null
        }
    }

    private fun describe(refusal: CredentialRefusal) =
        "Environment $name refused its credentials at ${refusal.refusedAt}: ${refusal.reason}. The hub stopped " +
            "signing in so that Jira does not lock the account behind a CAPTCHA. Correct the credentials and " +
            "restart the hub, or press Try once at this environment on the status page."

    private fun rateLimitMessage(response: HttpResponse<*>): String {
        val reason = response.headers().firstValue("RateLimit-Reason").map { " ($it)" }.orElse("")
        val wait = retryAfterSeconds(response)?.let { "in $it s" } ?: "later"
        return "Jira limits the rate of requests$reason and answered HTTP 429; try again $wait."
    }

    private fun retryAfterSeconds(response: HttpResponse<*>): Long? =
        response.headers().firstValue("Retry-After").map { it.trim().toLongOrNull() }.orElse(null)

    /** Jira explains a refusal in errorMessages and per field in errors. */
    private fun jiraMessage(body: String): String {
        val error = runCatching { objectMapper.readTree(body) }.getOrNull()
        val messages = error?.path("errorMessages")?.map(JsonNode::asText).orEmpty() +
            error?.path("errors")?.properties()?.map { (field, message) -> "$field: ${message.asText()}" }.orEmpty()
        return messages.joinToString("; ").ifEmpty { body.take(500) }
    }

    private fun searchEndpoint(jql: String, fields: List<String>, limit: Int, nextPageToken: String?): String = buildString {
        append(SEARCH_ENDPOINT).append("?jql=").append(encode(jql))
        append("&fields=").append(encode(fields.joinToString(",")))
        append("&maxResults=").append(limit)
        nextPageToken?.let { append("&nextPageToken=").append(encode(it)) }
    }

    private fun searchAll(jql: String, fields: List<String>): PagedValues {
        val issues = mutableListOf<JsonNode>()
        var nextPageToken: String? = null
        repeat(MAX_PAGES) {
            val page = search(jql, fields, PAGE_SIZE, nextPageToken)
            issues.addAll(page.path("issues"))
            nextPageToken = page.path("nextPageToken").takeIf(JsonNode::isTextual)?.asText()
            if (page.path("isLast").asBoolean(true) || nextPageToken == null) {
                return PagedValues(issues, complete = true)
            }
        }
        return PagedValues(issues, complete = false)
    }

    /** Pages through an endpoint that counts with startAt, maxResults and total or isLast. */
    private fun pagedValues(endpoint: String, valuesField: String, filter: String = ""): PagedValues {
        val values = mutableListOf<JsonNode>()
        repeat(MAX_PAGES) {
            val page = getJson("$endpoint?startAt=${values.size}&maxResults=$PAGE_SIZE$filter")
            val pageValues = page.path(valuesField).toList()
            values += pageValues
            val total = page.path("total").takeIf(JsonNode::isNumber)?.asInt()
            val last = page.path("isLast").asBoolean(false) || pageValues.isEmpty() || (total != null && values.size >= total)
            if (last) {
                return PagedValues(values, complete = true)
            }
        }
        return PagedValues(values, complete = false)
    }

    private fun complete(embedded: JsonNode, valuesField: String, endpoint: String): PagedValues {
        val values = embedded.path(valuesField).toList()
        return if (embedded.path("total").asInt(values.size) > values.size) pagedValues(endpoint, valuesField) else PagedValues(values, complete = true)
    }

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")

    private fun <T> ExecutorService.supply(work: () -> T): CompletableFuture<T> = CompletableFuture.supplyAsync(work, this)

    /** Keeps the failure's own message, which the wrapping exception would hide. */
    private fun <T> CompletableFuture<T>.result(): T =
        try {
            join()
        } catch (failure: CompletionException) {
            throw failure.cause ?: failure
        }

    companion object {
        const val ISSUE_ENDPOINT = "/rest/api/2/issue"
        const val ISSUE_LINK_ENDPOINT = "/rest/api/2/issueLink"
        const val ATTACHMENT_ENDPOINT = "/rest/api/2/attachment"
        private const val MYSELF_ENDPOINT = "/rest/api/2/myself"
        private const val REST_API_PREFIX = "/rest/"

        /** The older /rest/api/2/search answers HTTP 410 Gone (measured on Jira Cloud). */
        private const val SEARCH_ENDPOINT = "/rest/api/2/search/jql"
        private const val APPROXIMATE_COUNT_ENDPOINT = "/rest/api/2/search/approximate-count"
        private const val TENANT_INFO_ENDPOINT = "/_edge/tenant_info"
        private const val GRAPHQL_ENDPOINT = "/gateway/api/graphql"
        private val OPERATION_NAME = Regex("query (\\w+)")

        private const val ACTIVATION_QUERY =
            "query JiraActivation(\$cloudIds: [ID!]) { tenantContexts(cloudIds: \$cloudIds) { activationIdByProduct(product: \"jira\") { active } } }"
        private const val SIMILAR_ITEMS_QUERY =
            "query SimilarJiraItems(\$input: GraphInferenceGetSimilarJiraItemsInput!) { " +
                "graphInference_getSimilarJiraItems(input: \$input) { items { key summary score } } }"
        private const val PAGE_SIZE = 100
        private const val MAX_PAGES = 50
        private const val MAX_RETRY_WAIT_SECONDS = 5L

        private val ISSUE_KEY = Regex("[A-Z][A-Z0-9_]*-[1-9][0-9]*")
        private val NUMERIC_ID = Regex("[1-9][0-9]*")

        /** A key rather than a numeric id, so that the project it belongs to can be read from it. */
        fun requireIssueKey(issueKey: String): String {
            val normalized = issueKey.trim().uppercase()
            require(ISSUE_KEY.matches(normalized)) { "An issue is named by its key, for example SHOP-1234, not '$issueKey'." }
            return normalized
        }

        fun projectOf(issueKey: String): String = requireIssueKey(issueKey).substringBeforeLast('-')

        fun requireNumericId(value: String, what: String): String {
            val trimmed = value.trim()
            require(NUMERIC_ID.matches(trimmed)) { "The $what is a number, for example 10234, not '$value'." }
            return trimmed
        }

        private fun requireAttachmentId(attachmentId: String) = requireNumericId(attachmentId, "attachment id")
    }
}

/** What [JiraInstance.issue] read, before [JiraIssueAssembler] makes one answer of it. */
data class JiraIssueParts(
    val issue: JsonNode,
    val comments: List<JsonNode>,
    val worklogs: List<JsonNode>,
    val remoteLinks: List<JsonNode>,
    val children: List<JsonNode>,
    val changelog: List<JsonNode>?,
    /** Sections read only in part because they hold more than the hub pages through, for example "children after the first 5000". */
    val cutOff: List<String> = emptyList(),
)

/** Values read page by page; not [complete] when the hub stopped paging before the last page. */
data class PagedValues(
    val values: List<JsonNode>,
    val complete: Boolean,
)
