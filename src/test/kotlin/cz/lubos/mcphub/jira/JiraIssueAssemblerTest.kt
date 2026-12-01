package cz.lubos.mcphub.jira

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The issue is an answer of Jira Cloud's GET /rest/api/2/issue/{key}?fields=*all&expand=names,transitions,
 * trimmed and with names, texts and ids replaced.
 */
class JiraIssueAssemblerTest {

    private val objectMapper = ObjectMapper()
    private val issue = objectMapper.readTree(javaClass.getResource("/jira/issue.json"))

    private fun assembled(
        children: List<String> = emptyList(),
        changelog: List<String>? = null,
        remoteLinks: List<String> = emptyList(),
    ) = JiraIssueAssembler.assemble(
        JiraIssueParts(
            issue = issue,
            comments = issue.path("fields").path("comment").path("comments").toList(),
            worklogs = issue.path("fields").path("worklog").path("worklogs").toList(),
            remoteLinks = remoteLinks.map(objectMapper::readTree),
            children = children.map(objectMapper::readTree),
            changelog = changelog?.map(objectMapper::readTree),
        ),
        "https://example.atlassian.net/browse/SHOP-6633",
    )

    @Test
    fun `values are written as their names and custom fields under theirs`() {
        val answer = assembled()

        assertThat(answer.path("key").asText()).isEqualTo("SHOP-6633")
        assertThat(answer.path("url").asText()).isEqualTo("https://example.atlassian.net/browse/SHOP-6633")
        assertThat(answer.path("status").asText()).isEqualTo("Done")
        assertThat(answer.path("priority").asText()).isEqualTo("3. Medium")
        assertThat(answer.path("issuetype").asText()).isEqualTo("Story")
        assertThat(answer.path("assignee").asText()).isEqualTo("Alex Example")
        assertThat(answer.path("project").asText()).isEqualTo("SHOP")
        assertThat(answer.path("components").map { it.asText() }).containsExactly("Checkout")
        assertThat(answer.path("fixVersions").map { it.asText() }).containsExactly("26.22.0")
        assertThat(answer.path("Documentation status").asText()).isEqualTo("Not handed over")
        assertThat(answer.path("Team").asText()).isEqualTo("Checkout team")
        assertThat(answer.path("Sprint").map { it.asText() }).containsExactly("Shop Sprint 20 (closed)", "Shop Sprint 21 (active)")
        assertThat(answer.path("parent").toString()).isEqualTo("""{"key":"SHOP-5528","summary":"Checkout redesign","status":"In Progress"}""")
        assertThat(answer.path("timetracking").toString())
            .isEqualTo("""{"originalEstimate":"2d","remainingEstimate":"1d 2h 15m","timeSpent":"5h 45m"}""")
        assertThat(answer.path("description").asText()).startsWith("h2. Goal\nMark the *coupons*")
    }

    @Test
    fun `empty fields, counters, duplicates and fields meaning nothing to a reader are left out`() {
        val answer = assembled()

        assertThat(answer.fieldNames().asSequence().toList()).doesNotContain(
            "lastViewed", "versions", "environment", "duedate", "Epic Type", "Rank", "Development",
            "Epic Color", "Issue color", "Epic Status", "Epic Template Description",
            "Epic Link", "[CHART] Date of First Response", "votes", "watches", "progress", "workratio",
            "timespent", "aggregatetimespent", "statusCategory", "creator", "comment", "worklog", "attachment",
            "issuelinks", "subtasks", "self", "expand",
        )
        assertThat(answer.toString()).doesNotContain("iconUrl", "avatarUrls", "\"self\"", "accountId", "emailAddress")
    }

    @Test
    fun `links read as a sentence about the issue in both directions`() {
        val links = assembled().path("links")

        assertThat(links.toString()).isEqualTo(
            """[{"key":"SHOP-6497","summary":"Show the delivery date in the basket","status":"Done","relation":"blocks","type":"Blocks","linkId":"57215"},""" +
                """{"key":"SHOP-6634","summary":"Draw the coupons as their own layer","status":"Testing","relation":"relates to","type":"Relates","linkId":"57301"}]""",
        )
    }

    @Test
    fun `comments, worklogs, attachments and transitions are shortened to what they say`() {
        val answer = assembled()

        assertThat(answer.path("comments").toString()).isEqualTo(
            """[{"id":"92974","author":"Robin Sample","created":"2026-10-23T10:51:26.994+0200",""" +
                """"body":"Looks good, see [the merge request|https://git.example.internal/shop/-/merge_requests/10189]."}]""",
        )
        assertThat(answer.path("worklogs").toString())
            .isEqualTo("""[{"id":"173639","author":"Alex Example","started":"2026-10-29T12:00:00.000+0100","timeSpent":"2h"}]""")
        assertThat(answer.path("attachments").toString()).isEqualTo(
            """[{"id":"44891","filename":"basket.png","size":375048,"mimeType":"image/png","created":"2026-10-19T20:57:24.085+0200","author":"Alex Example"}]""",
        )
        assertThat(answer.path("transitions").toString()).isEqualTo("""[{"id":"2","name":"Testing","to":"Testing"}]""")
    }

    @Test
    fun `a comment a service desk keeps from the customer is marked internal`() {
        val answer = JiraIssueAssembler.assemble(
            JiraIssueParts(
                issue = issue,
                comments = listOf(
                    objectMapper.readTree("""{"id":"1","body":"For the customer","created":"c","updated":"c","jsdPublic":true}"""),
                    objectMapper.readTree("""{"id":"2","body":"Between us","created":"c","updated":"c","jsdPublic":false}"""),
                ),
                worklogs = emptyList(),
                remoteLinks = emptyList(),
                children = emptyList(),
                changelog = null,
            ),
            "https://example.atlassian.net/browse/SHOP-6633",
        )

        assertThat(answer.path("comments").toString()).isEqualTo(
            """[{"id":"1","created":"c","body":"For the customer"},{"id":"2","created":"c","internal":true,"body":"Between us"}]""",
        )
    }

    @Test
    fun `a comment restricted to a role says to whom`() {
        val answer = JiraIssueAssembler.assemble(
            JiraIssueParts(
                issue = issue,
                comments = listOf(
                    objectMapper.readTree("""{"id":"3","body":"Only us","created":"c","updated":"c","visibility":{"type":"role","value":"Developers","identifier":"Developers"}}"""),
                ),
                worklogs = emptyList(),
                remoteLinks = emptyList(),
                children = emptyList(),
                changelog = null,
            ),
            "https://example.atlassian.net/browse/SHOP-6633",
        )

        assertThat(answer.path("comments").toString()).isEqualTo("""[{"id":"3","created":"c","visibleTo":"role Developers","body":"Only us"}]""")
    }

    @Test
    fun `sections read only in part are named in the notes`() {
        val answer = JiraIssueAssembler.assemble(
            JiraIssueParts(
                issue = issue,
                comments = emptyList(),
                worklogs = emptyList(),
                remoteLinks = emptyList(),
                children = emptyList(),
                changelog = null,
                cutOff = listOf("children after the first 5000"),
            ),
            "https://example.atlassian.net/browse/SHOP-6633",
        )

        assertThat(answer.path("notes").toString()).isEqualTo("""["Left out, being too many to read: children after the first 5000."]""")
    }

    @Test
    fun `children, remote links and the history appear only when there are any`() {
        val bare = assembled()
        assertThat(bare.has("children")).isFalse()
        assertThat(bare.has("remoteLinks")).isFalse()
        assertThat(bare.has("changelog")).isFalse()

        val full = assembled(
            children = listOf("""{"id":"90001","key":"SHOP-7001","fields":{"summary":"Follow-up"}}"""),
            remoteLinks = listOf(
                """{"id":63549,"self":"x","application":{},"relationship":"mentioned on","object":{"url":"https://git.example.internal/shop/-/merge_requests/10189","title":"Merge request","status":{"resolved":false,"icon":{}}}}""",
            ),
            changelog = listOf(
                """{"id":"834018","author":{"accountId":"a","displayName":"Alex Example"},"created":"2026-10-19T20:48:20.025+0200",""" +
                    """"items":[{"field":"Sprint","fieldtype":"custom","fieldId":"customfield_10020","from":"","fromString":"","to":"2408","toString":"Shop Sprint 18"}]}""",
            ),
        )

        assertThat(full.path("children").toString()).isEqualTo("""[{"key":"SHOP-7001","summary":"Follow-up"}]""")
        assertThat(full.path("remoteLinks").toString()).isEqualTo(
            """[{"id":"63549","relationship":"mentioned on","title":"Merge request","url":"https://git.example.internal/shop/-/merge_requests/10189"}]""",
        )
        assertThat(full.path("changelog").toString()).isEqualTo(
            """[{"author":"Alex Example","created":"2026-10-19T20:48:20.025+0200","items":[{"field":"Sprint","to":"Shop Sprint 18"}]}]""",
        )
    }

    @Test
    fun `a child that is also a subtask is listed once, as the subtask`() {
        val withSubtask = issue.deepCopy<com.fasterxml.jackson.databind.node.ObjectNode>().apply {
            (path("fields") as com.fasterxml.jackson.databind.node.ObjectNode).set<com.fasterxml.jackson.databind.JsonNode>(
                "subtasks",
                objectMapper.readTree("""[{"id":"90002","key":"SHOP-7002","fields":{"summary":"Write the test","status":{"name":"To Do","id":"1"}}}]"""),
            )
        }
        val answer = JiraIssueAssembler.assemble(
            JiraIssueParts(
                issue = withSubtask,
                comments = emptyList(),
                worklogs = emptyList(),
                remoteLinks = emptyList(),
                children = listOf(objectMapper.readTree("""{"id":"90002","key":"SHOP-7002","fields":{"summary":"Write the test"}}""")),
                changelog = null,
            ),
            "https://example.atlassian.net/browse/SHOP-6633",
        )

        assertThat(answer.path("subtasks").toString()).isEqualTo("""[{"key":"SHOP-7002","summary":"Write the test","status":"To Do"}]""")
        assertThat(answer.has("children")).isFalse()
    }
}
