package cz.lubos.mcphub.jira

import cz.lubos.mcphub.support.FakeJira
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Base64

class JiraInstanceTest {

    private val jira = FakeJira()

    @AfterEach
    fun stop() = jira.close()

    @Test
    fun `the e-mail address and token are sent as basic authentication`() {
        jira.answer("GET", "/rest/api/2/myself", 200, MYSELF)

        jira.instance().checkReachable()

        val expected = "Basic " + Base64.getEncoder().encodeToString("${FakeJira.EMAIL}:${FakeJira.TOKEN}".toByteArray())
        assertThat(jira.requests.single().headers["Authorization"]).isEqualTo(expected)
        assertThat(jira.requests.single().uri.rawPath).isEqualTo("/rest/api/2/myself")
    }

    @Test
    fun `a refused token stops every further request until one more attempt is allowed`() {
        jira.answer("GET", "/rest/api/2/myself", 401, "")
        val instance = jira.instance()

        val first = assertThrows<IllegalStateException> { instance.checkReachable() }
        val second = assertThrows<IllegalStateException> { instance.get("/rest/api/2/issue/SHOP-1") }

        assertThat(first.message).contains("refused its credentials", "HTTP 401", "stopped signing in")
        assertThat(second.message).isEqualTo(first.message)
        assertThat(jira.requests).hasSize(1)
        assertThat(instance.credentialRefusal()).isNotNull()

        jira.answer("GET", "/rest/api/2/myself", 200, MYSELF)
        instance.allowOneSignInAttempt()
        instance.checkReachable()
        assertThat(instance.credentialRefusal()).isNull()
        assertThat(jira.requests).hasSize(2)
    }

    @Test
    fun `a CAPTCHA demand counts as a refusal and says how to clear it`() {
        jira.answer("GET", "/rest/api/2/myself", 403, "", mapOf("X-Seraph-LoginReason" to "AUTHENTICATION_DENIED"))

        val failure = assertThrows<IllegalStateException> { jira.instance().checkReachable() }

        assertThat(failure.message).contains("CAPTCHA", "sign in to Jira in a browser once")
    }

    @Test
    fun `a read refused for a moment is tried once more after the wait Jira asks for`() {
        jira.answer(
            "GET", "/rest/api/2/myself",
            FakeJira.Answer(429, ByteArray(0), mapOf("Retry-After" to "2")),
            FakeJira.Answer(200, MYSELF.toByteArray()),
        )

        jira.instance().checkReachable()

        assertThat(jira.pauses).containsExactly(Duration.ofSeconds(2))
        assertThat(jira.requests).hasSize(2)
    }

    @Test
    fun `a long wait and a change are not retried, and the answer says why and how long`() {
        jira.answer("GET", "/rest/api/2/myself", 429, "", mapOf("Retry-After" to "60", "RateLimit-Reason" to "jira-burst-based"))
        jira.answer("POST", "/rest/api/2/issue/SHOP-1/comment", 429, "", mapOf("Retry-After" to "1"))
        val instance = jira.instance()

        val read = assertThrows<IllegalStateException> { instance.checkReachable() }
        val write = assertThrows<IllegalStateException> { instance.write("POST", "/rest/api/2/issue/SHOP-1/comment", """{"body":"x"}""") }

        assertThat(read.message).isEqualTo("Jira limits the rate of requests (jira-burst-based) and answered HTTP 429; try again in 60 s.")
        assertThat(write.message).isEqualTo("Jira limits the rate of requests and answered HTTP 429; try again in 1 s.")
        assertThat(jira.pauses).isEmpty()
        assertThat(jira.requests).hasSize(2)
    }

    @Test
    fun `a refusal carries Jira's own reasons`() {
        jira.answer("PUT", "/rest/api/2/issue/SHOP-1", 400, """{"errorMessages":[],"errors":{"priority":"Specify a valid priority."}}""")

        val failure = assertThrows<IllegalStateException> { jira.instance().write("PUT", "/rest/api/2/issue/SHOP-1", "{}") }

        assertThat(failure.message).isEqualTo("Jira answered HTTP 400 on PUT /rest/api/2/issue/SHOP-1: priority: Specify a valid priority.")
    }

    @Test
    fun `an issue is read with its remote links and children at once, and comments beyond the first page are read too`() {
        jira.answer(
            "GET", "/rest/api/2/issue/SHOP-1", 200,
            """{"key":"SHOP-1","fields":{"summary":"S","comment":{"comments":[{"id":"1"}],"maxResults":1,"total":3,"startAt":0},""" +
                """"worklog":{"worklogs":[{"id":"7"}],"maxResults":20,"total":1,"startAt":0}},"transitions":[]}""",
        )
        jira.answer("GET", "/rest/api/2/issue/SHOP-1/remotelink", 200, """[{"id":5,"object":{"title":"MR","url":"https://git/1"}}]""")
        jira.answer("GET", "/rest/api/2/search/jql", 200, """{"issues":[{"key":"SHOP-2","fields":{"summary":"Child"}}],"isLast":true}""")
        jira.answer(
            "GET", "/rest/api/2/issue/SHOP-1/comment",
            FakeJira.Answer(200, """{"comments":[{"id":"1"},{"id":"2"}],"startAt":0,"maxResults":2,"total":3}""".toByteArray()),
            FakeJira.Answer(200, """{"comments":[{"id":"3"}],"startAt":2,"maxResults":2,"total":3}""".toByteArray()),
        )

        val parts = jira.instance().issue("SHOP-1", withChangelog = false)

        assertThat(parts.comments.map { it.path("id").asText() }).containsExactly("1", "2", "3")
        assertThat(parts.worklogs.map { it.path("id").asText() }).containsExactly("7")
        assertThat(parts.remoteLinks).hasSize(1)
        assertThat(parts.children.map { it.path("key").asText() }).containsExactly("SHOP-2")
        assertThat(parts.changelog).isNull()
        assertThat(jira.requestsTo("/rest/api/2/issue/SHOP-1").single().uri.rawQuery).isEqualTo("fields=*all&expand=names,transitions")
        assertThat(jira.requestsTo("/rest/api/2/search/jql").single().uri.query).startsWith("jql=parent = SHOP-1&fields=summary")
        assertThat(jira.requestsTo("/rest/api/2/issue/SHOP-1/comment").map { it.uri.query })
            .containsExactly("startAt=0&maxResults=100", "startAt=2&maxResults=100")
        assertThat(jira.requestsTo("/rest/api/2/issue/SHOP-1/worklog")).isEmpty()
    }

    @Test
    fun `the history is read page by page when asked for`() {
        jira.answer("GET", "/rest/api/2/issue/SHOP-1", 200, """{"key":"SHOP-1","fields":{}}""")
        jira.answer("GET", "/rest/api/2/issue/SHOP-1/remotelink", 200, "[]")
        jira.answer("GET", "/rest/api/2/search/jql", 200, """{"issues":[],"isLast":true}""")
        jira.answer(
            "GET", "/rest/api/2/issue/SHOP-1/changelog",
            FakeJira.Answer(200, """{"values":[{"id":"1"}],"startAt":0,"isLast":false}""".toByteArray()),
            FakeJira.Answer(200, """{"values":[{"id":"2"}],"startAt":1,"isLast":true}""".toByteArray()),
        )

        val parts = jira.instance().issue("SHOP-1", withChangelog = true)

        assertThat(parts.changelog?.map { it.path("id").asText() }).containsExactly("1", "2")
    }

    @Test
    fun `a search sends the query encoded and the token of the page`() {
        jira.answer("GET", "/rest/api/2/search/jql", 200, """{"issues":[],"isLast":true}""")

        jira.instance().search("project = SHOP AND summary ~ \"a&b\"", listOf("summary", "status"), 10, "token+1")

        assertThat(jira.requests.single().uri.rawQuery).isEqualTo(
            "jql=project%20%3D%20SHOP%20AND%20summary%20%7E%20%22a%26b%22&fields=summary%2Cstatus&maxResults=10&nextPageToken=token%2B1",
        )
    }

    @Test
    fun `an attachment is downloaded from Jira itself, not through the redirect to the media service`(@TempDir directory: Path) {
        jira.answer("GET", "/rest/api/2/attachment/content/20001", FakeJira.Answer(200, byteArrayOf(1, 2, 3)))
        val target = directory.resolve("file.part")

        jira.instance().downloadAttachment("20001", target)

        assertThat(Files.readAllBytes(target)).containsExactly(1, 2, 3)
        assertThat(jira.requests.single().uri.rawQuery).isEqualTo("redirect=false")
    }

    @Test
    fun `a download retried after a moment's refusal holds the file alone, not the refusal before it`(@TempDir directory: Path) {
        jira.answer(
            "GET", "/rest/api/2/attachment/content/20001",
            FakeJira.Answer(429, ByteArray(100) { 'x'.code.toByte() }, mapOf("Retry-After" to "1")),
            FakeJira.Answer(200, byteArrayOf(1, 2, 3)),
        )
        val target = Files.createFile(directory.resolve("file.part"))

        jira.instance().downloadAttachment("20001", target)

        assertThat(Files.readAllBytes(target)).containsExactly(1, 2, 3)
    }

    @Test
    fun `a 401 of the GraphQL gateway fails that call alone and leaves the credentials trusted`() {
        jira.answer("GET", "/_edge/tenant_info", 200, """{"cloudId":"c1"}""")
        jira.answer("POST", "/gateway/api/graphql", 401, """{"message":"Unauthorized"}""")
        jira.answer("GET", "/rest/api/2/myself", 200, MYSELF)
        val instance = jira.instance()

        val failure = assertThrows<IllegalStateException> { instance.similarIssues("SHOP-1", 5) }
        instance.checkReachable()

        assertThat(failure.message).startsWith("Jira answered HTTP 401 on POST /gateway/api/graphql")
        assertThat(instance.credentialRefusal()).isNull()
    }

    @Test
    fun `an upload names the file in UTF-8 too, for names beyond ASCII`(@TempDir directory: Path) {
        jira.answer("POST", "/rest/api/2/issue/SHOP-1/attachments", 200, """[{"id":"50002"}]""")
        val file = Files.writeString(directory.resolve("plan.png"), "x")

        jira.instance().uploadAttachment("SHOP-1", file, "Návrh \"trasy\".png")

        assertThat(jira.requests.single().text)
            .contains("filename=\"Návrh trasy.png\"; filename*=UTF-8''N%C3%A1vrh%20%22trasy%22.png\r\n")
    }

    @Test
    fun `a failed download explains itself and leaves no file`(@TempDir directory: Path) {
        val target = directory.resolve("file.part")

        val failure = assertThrows<IllegalStateException> { jira.instance().downloadAttachment("20001", target) }

        assertThat(failure.message).contains("HTTP 404", "Issue does not exist")
        assertThat(target).doesNotExist()
    }

    @Test
    fun `an upload is a multipart form with the header Jira asks for`(@TempDir directory: Path) {
        jira.answer("POST", "/rest/api/2/issue/SHOP-1/attachments", 200, """[{"id":"50001","filename":"report.txt","size":5}]""")
        val file = Files.writeString(directory.resolve("report.txt"), "hello")

        val uploaded = jira.instance().uploadAttachment("SHOP-1", file, "report.txt")

        val request = jira.requests.single()
        assertThat(request.headers["X-Atlassian-Token"]).isEqualTo("no-check")
        assertThat(request.headers["Content-Type"]).startsWith("multipart/form-data; boundary=")
        assertThat(request.text).contains("Content-Disposition: form-data; name=\"file\"; filename=\"report.txt\"", "\r\n\r\nhello\r\n--")
        assertThat(uploaded.path(0).path("id").asText()).isEqualTo("50001")
    }

    @Test
    fun `an issue is named by its key`() {
        assertThat(JiraInstance.requireIssueKey(" shop-12 ")).isEqualTo("SHOP-12")
        assertThat(JiraInstance.projectOf("SHOP_2-5")).isEqualTo("SHOP_2")
        assertThat(assertThrows<IllegalArgumentException> { JiraInstance.requireIssueKey("50101") }.message)
            .isEqualTo("An issue is named by its key, for example SHOP-1234, not '50101'.")
    }

    private companion object {
        const val MYSELF = """{"accountId":"712020:00000000-0000-4000-8000-000000000001","displayName":"Alex Example","active":true}"""
    }
}
