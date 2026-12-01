package cz.lubos.mcphub.support

import com.sun.net.httpserver.HttpServer
import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.jira.JiraInstance
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Jira itself cannot run in a test, so a local server stands in for it. Each answer is chosen by the
 * request's method and path; a path not given answers 404 the way Jira does.
 */
class FakeJira : AutoCloseable {

    data class Answer(val status: Int, val body: ByteArray, val headers: Map<String, String> = emptyMap())

    data class Request(val method: String, val uri: URI, val headers: Map<String, String?>, val body: ByteArray) {
        val text: String get() = body.decodeToString()
    }

    val requests = CopyOnWriteArrayList<Request>()
    val pauses = CopyOnWriteArrayList<Duration>()
    private val answers = mutableMapOf<String, ArrayDeque<Answer>>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    val url: String get() = "http://127.0.0.1:${server.address.port}"

    init {
        server.createContext("/") { exchange ->
            val request = Request(
                method = exchange.requestMethod,
                uri = exchange.requestURI,
                headers = HEADERS.associateWith { exchange.requestHeaders.getFirst(it) },
                body = exchange.requestBody.readAllBytes(),
            )
            requests += request
            val answer = synchronized(answers) {
                val queue = answers["${request.method} ${request.uri.rawPath}"]
                // The last answer of a path repeats, so a test names only what changes.
                if (queue == null) null else if (queue.size > 1) queue.removeFirst() else queue.first()
            } ?: Answer(404, """{"errorMessages":["Issue does not exist or you do not have permission to see it."],"errors":{}}""".toByteArray())
            answer.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
            exchange.responseHeaders.add("Content-Type", "application/json;charset=UTF-8")
            if (answer.status == 204) {
                exchange.sendResponseHeaders(204, -1)
                exchange.close()
            } else {
                exchange.sendResponseHeaders(answer.status, answer.body.size.toLong())
                exchange.responseBody.use { it.write(answer.body) }
            }
        }
        server.executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()
        server.start()
    }

    /** Answers in turn; the last one keeps answering. */
    fun answer(method: String, path: String, vararg answers: Answer) {
        synchronized(this.answers) { this.answers[method + " " + path] = ArrayDeque(answers.toList()) }
    }

    fun answer(method: String, path: String, status: Int, body: String = "", headers: Map<String, String> = emptyMap()) =
        answer(method, path, Answer(status, body.toByteArray(), headers))

    fun requestsTo(path: String): List<Request> = requests.filter { it.uri.rawPath == path }

    fun instance(readOnly: Boolean = true, projects: Set<String> = emptySet()): JiraInstance =
        JiraInstance(
            settings = HubProperties(
                environments = mapOf(NAME to EnvironmentProperties(description = "Test Jira", type = EnvironmentType.JIRA, url = url, readOnly = readOnly)),
            ).resolveSettings().getValue(NAME),
            baseUrl = "$url/",
            email = EMAIL,
            token = TOKEN,
            writableProjects = projects,
            httpClient = HttpClient.newHttpClient(),
            pause = { pauses += it },
        )

    fun properties(readOnly: Boolean = true, projects: List<String> = emptyList()) =
        EnvironmentProperties(
            description = "Test Jira",
            type = EnvironmentType.JIRA,
            url = url,
            username = EMAIL,
            token = TOKEN,
            readOnly = readOnly,
            projects = projects,
        )

    override fun close() = server.stop(0)

    companion object {
        const val NAME = "JIRA_TEST"
        const val EMAIL = "alex@example.com"
        const val TOKEN = "test-token"
        private val HEADERS = listOf("Authorization", "Accept", "Content-Type", "X-Atlassian-Token", "X-Query-Context")
    }
}
