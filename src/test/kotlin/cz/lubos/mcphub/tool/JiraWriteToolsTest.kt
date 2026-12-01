package cz.lubos.mcphub.tool

import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.config.JiraProperties
import cz.lubos.mcphub.jira.AttachmentDirectory
import cz.lubos.mcphub.jira.JiraRegistry
import cz.lubos.mcphub.support.FakeJira
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock

class JiraWriteToolsTest {

    private val jira = FakeJira()

    @TempDir
    lateinit var folder: Path

    @AfterEach
    fun stop() = jira.close()

    private fun tools(readOnly: Boolean = false): JiraWriteTools {
        val properties = HubProperties(
            environments = mapOf(
                "JIRA" to jira.properties(readOnly = readOnly, projects = if (readOnly) emptyList() else listOf("SHOP")),
                "JIRA_READER" to jira.properties(readOnly = true),
            ),
        )
        return JiraWriteTools(JiraRegistry(properties), AttachmentDirectory(JiraProperties(attachmentDir = folder.toString()), Clock.systemUTC()))
    }

    @Test
    fun `a read-only instance refuses before anything reaches Jira`() {
        val failure = assertThrows<IllegalArgumentException> { tools().commentJiraIssue("JIRA_READER", "SHOP-1", "add", "Hi", null) }

        assertThat(failure.message).isEqualTo("Jira instance JIRA_READER is read-only. Writable instances: JIRA.")
        assertThat(jira.requests).isEmpty()
    }

    @Test
    fun `an issue of another project is refused before anything reaches Jira`() {
        val failure = assertThrows<IllegalArgumentException> { tools().updateJiraIssue("JIRA", "OPS-1", "New", null, null, null, null, null, null, null, null, null) }

        assertThat(failure.message).isEqualTo("Jira instance JIRA changes issues of SHOP only, not of OPS.")
        assertThat(jira.requests).isEmpty()
    }

    @Test
    fun `a comment is added in wiki markup and its id returned`() {
        jira.answer("POST", "/rest/api/2/issue/SHOP-1/comment", 201, """{"id":"93001","body":"*Done*"}""")

        val answer = tools().commentJiraIssue("JIRA", "shop-1", "add", "*Done*", null)

        assertThat(answer).isEqualTo("Added comment 93001 to SHOP-1.")
        assertThat(jira.requests.single().text).isEqualTo("""{"body":"*Done*"}""")
    }

    @Test
    fun `an issue is created in a permitted project only`() {
        jira.answer("POST", "/rest/api/2/issue", 201, """{"id":"90100","key":"SHOP-7100"}""")
        val tools = tools()

        val answer = tools.createJiraIssue("JIRA", "shop", "Bug", "Broken", null, null, null, null, null, null, null)

        assertThat(answer).isEqualTo("""{"key":"SHOP-7100","url":"${jira.url}/browse/SHOP-7100"}""")
        assertThrows<IllegalArgumentException> { tools.createJiraIssue("JIRA", "OPS", "Bug", "Broken", null, null, null, null, null, null, null) }
        assertThat(jira.requests).hasSize(1)
    }

    @Test
    fun `a link may be removed when one of its issues is in a permitted project`() {
        jira.answer("GET", "/rest/api/2/issueLink/57215", 200, """{"id":"57215","inwardIssue":{"key":"OPS-3"},"outwardIssue":{"key":"SHOP-1"}}""")
        jira.answer("DELETE", "/rest/api/2/issueLink/57215", 204)

        val answer = tools().linkJiraIssues("JIRA", "unlink", null, null, null, "57215")

        assertThat(answer).isEqualTo("Removed link 57215 between OPS-3 and SHOP-1.")
    }

    @Test
    fun `an attachment of another issue is not deleted`() {
        jira.answer("GET", "/rest/api/2/issue/SHOP-1", 200, """{"fields":{"attachment":[{"id":"44891"}]}}""")

        val failure = assertThrows<IllegalArgumentException> { tools().deleteJiraAttachment("JIRA", "SHOP-1", "50000") }

        assertThat(failure.message).isEqualTo("SHOP-1 has no attachment 50000.")
        assertThat(jira.requests.map { it.method }).containsExactly("GET")
    }

    @Test
    fun `an uploaded file is deleted from the folder, and a file that failed to upload stays`() {
        val sent = Files.writeString(folder.resolve("sent.txt"), "hello")
        val kept = Files.writeString(folder.resolve("kept.txt"), "hello")
        jira.answer("POST", "/rest/api/2/issue/SHOP-1/attachments", 200, """[{"id":"50001","filename":"sent.txt","size":5}]""")
        jira.answer("POST", "/rest/api/2/issue/SHOP-2/attachments", 413, """{"errorMessages":["The file is too large."]}""")
        val tools = tools()

        val answer = tools.uploadJiraAttachment("JIRA", "SHOP-1", "sent.txt")
        assertThrows<IllegalStateException> { tools.uploadJiraAttachment("JIRA", "SHOP-2", "kept.txt") }

        assertThat(answer).isEqualTo("""[{"id":"50001","filename":"sent.txt","size":5}]""")
        assertThat(sent).doesNotExist()
        assertThat(kept).exists()
    }

    @Test
    fun `a raw change is checked against the projects wherever the request names them`() {
        jira.answer("POST", "/rest/api/2/issue/SHOP-1/watchers", 204)
        val tools = tools()

        tools.jiraApiWrite("JIRA", "post", "/rest/api/2/issue/SHOP-1/watchers", "\"712020:x\"")

        assertThat(assertThrows<IllegalArgumentException> { tools.jiraApiWrite("JIRA", "DELETE", "/rest/api/3/issue/OPS-1", null) }.message)
            .isEqualTo("Jira instance JIRA changes issues of SHOP only, not of OPS.")
        assertThat(assertThrows<IllegalArgumentException> { tools.jiraApiWrite("JIRA", "PUT", "/rest/api/2/issue/84344", "{}") }.message)
            .startsWith("jira_api_write sends only requests whose issues it can tell")
        assertThat(
            assertThrows<IllegalArgumentException> {
                tools.jiraApiWrite("JIRA", "POST", "/rest/api/2/issue", """{"fields":{"project":{"key":"OPS"},"summary":"x"}}""")
            }.message,
        ).isEqualTo("Jira instance JIRA changes issues of SHOP only, not of OPS.")
        assertThat(
            assertThrows<IllegalArgumentException> {
                tools.jiraApiWrite("JIRA", "POST", "/rest/api/2/issueLink", """{"type":{"name":"Blocks"},"inwardIssue":{"key":"OPS-1"},"outwardIssue":{"key":"OPS-2"}}""")
            }.message,
        ).isEqualTo("Jira instance JIRA changes issues of SHOP only, not of OPS.")
        assertThat(assertThrows<IllegalArgumentException> { tools.jiraApiWrite("JIRA", "GET", "/rest/api/2/myself", null) }.message)
            .startsWith("Use jira_api_request for reading")
        assertThat(jira.requests.map { "${it.method} ${it.uri.rawPath}" }).containsExactly("POST /rest/api/2/issue/SHOP-1/watchers")
    }

    @Test
    fun `a raw change whose issues the request does not tell is refused`() {
        val tools = tools()

        listOf(
            "PUT" to "/rest/api/2/filter/10100",
            "DELETE" to "/rest/api/2/attachment/44891",
            "POST" to "/rest/api/2/issue/bulk",
            "PUT" to "/rest/agile/1.0/sprint/2510",
        ).forEach { (method, endpoint) ->
            assertThat(assertThrows<IllegalArgumentException> { tools.jiraApiWrite("JIRA", method, endpoint, "{}") }.message)
                .describedAs(endpoint)
                .startsWith("jira_api_write sends only requests whose issues it can tell")
        }
        assertThat(jira.requests).isEmpty()
    }

    @Test
    fun `a raw change whose path could lead past the check is refused`() {
        val tools = tools()

        listOf(
            "/rest/api/2/issue/SHOP-1/../../2/attachment/44891",
            "/rest/api/2/issue/SHOP-1/%2E%2E/%2e%2e/2/attachment/44891",
            "/rest/api/2/issue/SHOP-1%2F..%2Fattachment",
        ).forEach { endpoint ->
            assertThat(assertThrows<IllegalArgumentException> { tools.jiraApiWrite("JIRA", "DELETE", endpoint, null) }.message)
                .describedAs(endpoint)
                .startsWith("The endpoint must not contain \"..\"")
        }
        assertThat(jira.requests).isEmpty()
    }

    @Test
    fun `a raw link removal is checked against the issues the link joins`() {
        jira.answer("GET", "/rest/api/2/issueLink/57215", 200, """{"id":"57215","inwardIssue":{"key":"OPS-3"},"outwardIssue":{"key":"OPS-4"}}""")

        val failure = assertThrows<IllegalArgumentException> { tools().jiraApiWrite("JIRA", "DELETE", "/rest/api/2/issueLink/57215", null) }

        assertThat(failure.message).isEqualTo("Jira instance JIRA changes issues of SHOP only, not of OPS.")
        assertThat(jira.requests.map { it.method }).containsExactly("GET")
    }

    @Test
    fun `issues moved through the Agile API must all be in permitted projects`() {
        jira.answer("POST", "/rest/agile/1.0/sprint/2510/issue", 204)
        val tools = tools()

        tools.jiraApiWrite("JIRA", "POST", "/rest/agile/1.0/sprint/2510/issue", """{"issues":["SHOP-1","SHOP-2"]}""")
        val mixed = assertThrows<IllegalArgumentException> {
            tools.jiraApiWrite("JIRA", "POST", "/rest/agile/1.0/sprint/2510/issue", """{"issues":["SHOP-1","OPS-2"]}""")
        }
        val intoForeignEpic = assertThrows<IllegalArgumentException> {
            tools.jiraApiWrite("JIRA", "POST", "/rest/agile/1.0/epic/OPS-9/issue", """{"issues":["SHOP-1"]}""")
        }

        assertThat(mixed.message).isEqualTo("Jira instance JIRA changes issues of SHOP only, not of OPS.")
        assertThat(intoForeignEpic.message).isEqualTo("Jira instance JIRA changes issues of SHOP only, not of OPS.")
        assertThat(jira.requests).hasSize(1)
    }
}
