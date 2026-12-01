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

class JiraToolsTest {

    private val jira = FakeJira()

    @TempDir
    lateinit var folder: Path

    @AfterEach
    fun stop() = jira.close()

    private fun tools() = JiraTools(
        JiraRegistry(HubProperties(environments = mapOf("JIRA" to jira.properties()))),
        AttachmentDirectory(JiraProperties(attachmentDir = folder.toString(), clientAttachmentDir = "D:/jira-files"), Clock.systemUTC()),
    )

    @Test
    fun `a search answers one line per issue with values as names and the token of the next page`() {
        jira.answer(
            "GET", "/rest/api/2/search/jql", 200,
            """{"issues":[{"id":"1","key":"SHOP-1","fields":{"summary":"Mark, then pay","status":{"name":"Done","id":"3","self":"x"},""" +
                """"labels":["a","b"],"assignee":null}}],"nextPageToken":"Ch0j","isLast":false}""",
        )
        jira.answer("POST", "/rest/api/2/search/approximate-count", 200, """{"count":991}""")

        val answer = tools().searchJiraIssues("JIRA", "project = SHOP", listOf("summary", "status", "labels", "assignee"), null, null)

        assertThat(answer).isEqualTo(
            """
            environment: JIRA
            readOnly: true
            rowCount: 1
            notes[2]: About 991 issues match in all.,More issues match; pass nextPageToken Ch0j for the next page.
            rows[1]{key,summary,status,labels,assignee}:
              SHOP-1,"Mark, then pay",Done,"a, b",null
            """.trimIndent(),
        )
        assertThat(jira.requestsTo("/rest/api/2/search/jql").single().uri.query)
            .isEqualTo("jql=project = SHOP&fields=summary,status,labels,assignee&maxResults=50")
        assertThat(jira.requestsTo("/rest/api/2/search/approximate-count").single().text).isEqualTo("""{"jql":"project = SHOP"}""")
    }

    @Test
    fun `similar issues come from Rovo's graph, asked about the site's Jira once`() {
        jira.answer("GET", "/_edge/tenant_info", 200, """{"cloudId":"c0000000-0000-4000-8000-000000000001"}""")
        jira.answer("GET", "/rest/api/2/issue/SHOP-6633", 200, """{"id":"84344","key":"SHOP-6633","fields":{"summary":"S"}}""")
        jira.answer(
            "POST", "/gateway/api/graphql",
            FakeJira.Answer(200, """{"data":{"tenantContexts":[{"activationIdByProduct":{"active":"a0000000-0000-4000-8000-000000000002"}}]}}""".toByteArray()),
            FakeJira.Answer(
                200,
                """{"data":{"graphInference_getSimilarJiraItems":{"items":[""".toByteArray() +
                    """{"key":"SHOP-6802","summary":"Draw the coupons in the export","score":0.83174193},""".toByteArray() +
                    """{"key":"SHOP-3122","summary":"Coupon symbols","score":0.8041062999999999}]}}}""".toByteArray(),
            ),
        )
        val tools = tools()

        val first = tools.findSimilarJiraIssues("JIRA", "shop-6633", 2)
        tools.findSimilarJiraIssues("JIRA", "SHOP-6633", null)

        assertThat(first).isEqualTo(
            """{"key":"SHOP-6633","similar":[{"key":"SHOP-6802","summary":"Draw the coupons in the export","score":0.83},""" +
                """{"key":"SHOP-3122","summary":"Coupon symbols","score":0.8}]}""",
        )
        assertThat(jira.requestsTo("/_edge/tenant_info")).hasSize(1)
        val graphQl = jira.requestsTo("/gateway/api/graphql")
        assertThat(graphQl).hasSize(3)
        assertThat(graphQl[1].text).contains(
            "\"operationName\":\"SimilarJiraItems\"",
            "\"jiraItemAri\":\"ari:cloud:jira:c0000000-0000-4000-8000-000000000001:issue/84344\"",
            "\"limit\":2",
        )
        assertThat(graphQl[1].headers["X-Query-Context"])
            .isEqualTo("ari:cloud:jira:c0000000-0000-4000-8000-000000000001:workspace/a0000000-0000-4000-8000-000000000002")
    }

    @Test
    fun `an error of the GraphQL gateway is reported with its own words`() {
        jira.answer("GET", "/_edge/tenant_info", 200, """{"cloudId":"c1"}""")
        jira.answer("POST", "/gateway/api/graphql", 200, """{"errors":[{"message":"Field 'tenantContexts' is not available"}],"data":null}""")

        val failure = assertThrows<IllegalStateException> { tools().findSimilarJiraIssues("JIRA", "SHOP-1", null) }

        assertThat(failure.message).isEqualTo("Atlassian's GraphQL gateway refused JiraActivation: Field 'tenantContexts' is not available")
    }

    @Test
    fun `a count that fails leaves the page and says so`() {
        jira.answer("GET", "/rest/api/2/search/jql", 200, """{"issues":[{"key":"SHOP-1","fields":{"summary":"S"}}],"isLast":true}""")
        jira.answer("POST", "/rest/api/2/search/approximate-count", 503, """{"errorMessages":["Search is unavailable"]}""")

        val answer = tools().searchJiraIssues("JIRA", "project = SHOP", listOf("summary"), null, null)

        assertThat(answer).contains(
            "How many issues match in all is not known: Jira answered HTTP 503 on POST /rest/api/2/search/approximate-count: Search is unavailable",
            "SHOP-1,S",
        )
    }

    @Test
    fun `a later page is not counted again`() {
        jira.answer("GET", "/rest/api/2/search/jql", 200, """{"issues":[],"isLast":true}""")

        val answer = tools().searchJiraIssues("JIRA", "project = SHOP", null, 10, "Ch0j")

        assertThat(answer).contains("notes[0]:")
        assertThat(jira.requests.map { it.uri.rawPath }).containsExactly("/rest/api/2/search/jql")
    }

    @Test
    fun `several issues are read at once and answered as a list in the order given`() {
        listOf("SHOP-1", "SHOP-2").forEach { key ->
            jira.answer("GET", "/rest/api/2/issue/$key", 200, """{"key":"$key","fields":{"summary":"Issue $key"}}""")
            jira.answer("GET", "/rest/api/2/issue/$key/remotelink", 200, "[]")
        }
        jira.answer("GET", "/rest/api/2/search/jql", 200, """{"issues":[],"isLast":true}""")
        val tools = tools()

        val several = tools.getJiraIssue("JIRA", listOf("shop-2", "SHOP-1", "SHOP-2"), null)
        val one = tools.getJiraIssue("JIRA", listOf("SHOP-1"), null)

        assertThat(several).isEqualTo(
            """[{"key":"SHOP-2","url":"${jira.url}/browse/SHOP-2","summary":"Issue SHOP-2"},""" +
                """{"key":"SHOP-1","url":"${jira.url}/browse/SHOP-1","summary":"Issue SHOP-1"}]""",
        )
        assertThat(one).isEqualTo("""{"key":"SHOP-1","url":"${jira.url}/browse/SHOP-1","summary":"Issue SHOP-1"}""")
    }

    @Test
    fun `a body goes out as POST only to the endpoints that read through one`() {
        jira.answer("POST", "/rest/api/2/issue/bulkfetch", 200, """{"issues":[{"key":"SHOP-1"}]}""")
        val tools = tools()

        val answer = tools.jiraApiRequest("JIRA", "/rest/api/2/issue/bulkfetch", ".issues[].key", """{"issueIdsOrKeys":["SHOP-1"]}""")
        val refused = assertThrows<IllegalArgumentException> {
            tools.jiraApiRequest("JIRA", "/rest/api/2/issue/SHOP-1/comment", null, """{"body":"x"}""")
        }

        assertThat(answer).isEqualTo("\"SHOP-1\"")
        assertThat(refused.message).startsWith("A body is sent as POST only to the endpoints that read through it")
        assertThat(jira.requests.map { "${it.method} ${it.uri.rawPath}" }).containsExactly("POST /rest/api/2/issue/bulkfetch")
    }

    @Test
    fun `a download lands in the folder and is reported under the clients' path`() {
        jira.answer("GET", "/rest/api/2/attachment/44891", 200, """{"id":"44891","filename":"basket.png","size":3,"mimeType":"image/png"}""")
        jira.answer("GET", "/rest/api/2/attachment/content/44891", FakeJira.Answer(200, byteArrayOf(1, 2, 3)))

        val answer = tools().downloadJiraAttachment("JIRA", "44891")

        assertThat(answer).isEqualTo("""{"id":"44891","filename":"basket.png","size":3,"mimeType":"image/png","path":"D:/jira-files/downloads/44891-basket.png"}""")
        assertThat(Files.readAllBytes(folder.resolve("downloads/44891-basket.png"))).containsExactly(1, 2, 3)
    }

    @Test
    fun `worklogs are listed with their total in hours`() {
        jira.answer(
            "GET", "/rest/api/2/issue/SHOP-1/worklog", 200,
            """{"startAt":0,"maxResults":100,"total":2,"worklogs":[""" +
                """{"id":"1","author":{"accountId":"a","displayName":"Alex Example"},"started":"2026-11-02T12:00:00.000+0100","timeSpent":"2h","timeSpentSeconds":7200},""" +
                """{"id":"2","author":{"accountId":"a","displayName":"Alex Example"},"started":"2026-11-03T08:00:00.000+0100","timeSpent":"30m","timeSpentSeconds":1800,"comment":"Review"}]}""",
        )

        val answer = tools().listJiraWorklogs("JIRA", "SHOP-1", "2026-11-01", "2026-11-30T00:00+01:00")

        assertThat(answer).isEqualTo(
            """{"key":"SHOP-1","totalHours":2.5,"worklogs":[""" +
                """{"id":"1","author":"Alex Example","started":"2026-11-02T12:00:00.000+0100","timeSpent":"2h"},""" +
                """{"id":"2","author":"Alex Example","started":"2026-11-03T08:00:00.000+0100","timeSpent":"30m","comment":"Review"}]}""",
        )
        assertThat(jira.requests.single().uri.query)
            .isEqualTo("startAt=0&maxResults=100&startedAfter=1793491200000&startedBefore=1795993200000")
    }
}
