package cz.lubos.mcphub.jira

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.OffsetDateTime

class JiraEditsTest {

    @Test
    fun `a new issue carries its project, type, text and lists`() {
        val body = JiraEdits.createIssue(
            "shop",
            "Story",
            IssueChange(
                summary = "Mark the coupons",
                description = "h2. Goal",
                priority = "3. Medium",
                parent = "SHOP-5528",
                addLabels = listOf("26.23.0"),
                addComponents = listOf("Checkout"),
                fields = """{"customfield_10020": 2510}""",
            ),
        )

        assertThat(body).isEqualTo(
            """{"fields":{"customfield_10020":2510,"summary":"Mark the coupons","description":"h2. Goal",""" +
                """"priority":{"name":"3. Medium"},"parent":{"key":"SHOP-5528"},"project":{"key":"SHOP"},""" +
                """"issuetype":{"name":"Story"},"labels":["26.23.0"],"components":[{"name":"Checkout"}]}}""",
        )
    }

    @Test
    fun `labels and components are added and removed one by one, never replaced`() {
        val body = JiraEdits.updateIssue(
            IssueChange(
                summary = "New title",
                addLabels = listOf("a"),
                removeLabels = listOf("b"),
                removeComponents = listOf("Checkout"),
            ),
        )

        assertThat(body).isEqualTo(
            """{"fields":{"summary":"New title"},"update":{"labels":[{"add":"a"},{"remove":"b"}],"components":[{"remove":{"name":"Checkout"}}]}}""",
        )
    }

    @Test
    fun `an update that changes nothing is refused`() {
        assertThat(assertThrows<IllegalArgumentException> { JiraEdits.updateIssue(IssueChange()) }.message)
            .isEqualTo("Name at least one thing to change.")
    }

    @Test
    fun `a type given as a number is an id`() {
        assertThat(JiraEdits.createIssue("SHOP", "10002", IssueChange(summary = "S"))).contains(""""issuetype":{"id":"10002"}""")
    }

    @Test
    fun `fields must be a JSON object`() {
        assertThat(assertThrows<IllegalArgumentException> { JiraEdits.updateIssue(IssueChange(fields = "[1]")) }.message)
            .startsWith("fields must be a JSON object keyed by field id")
        assertThat(assertThrows<IllegalArgumentException> { JiraEdits.updateIssue(IssueChange(fields = "{")) }.message)
            .startsWith("fields is not valid JSON")
    }

    @Test
    fun `a link names the issue its outward phrase starts from as the inward issue`() {
        assertThat(JiraEdits.link("Blocks", "SHOP-1", "shop-2"))
            .isEqualTo("""{"type":{"name":"Blocks"},"inwardIssue":{"key":"SHOP-1"},"outwardIssue":{"key":"SHOP-2"}}""")
    }

    @Test
    fun `a worklog's start is written the way Jira reads it, and now when left out`() {
        val now = OffsetDateTime.parse("2026-11-30T10:15:30.5+01:00")

        assertThat(JiraEdits.worklog("2h", "2026-11-30T09:00+01:00", "Review", now))
            .isEqualTo("""{"timeSpent":"2h","started":"2026-11-30T09:00:00.000+0100","comment":"Review"}""")
        assertThat(JiraEdits.worklog("30m", null, null, now)).isEqualTo("""{"timeSpent":"30m","started":"2026-11-30T10:15:30.500+0100"}""")
    }

    @Test
    fun `a start without an offset is refused, because the hub's zone may not be the user's`() {
        val failure = assertThrows<IllegalArgumentException> { JiraEdits.worklog("2h", "2026-11-30T09:00", null, OffsetDateTime.now()) }

        assertThat(failure.message).startsWith("started must be a time with its offset")
    }

    @Test
    fun `a transition is chosen by its id and may carry fields`() {
        assertThat(JiraEdits.transition("31", """{"resolution":{"name":"Done"}}"""))
            .isEqualTo("""{"transition":{"id":"31"},"fields":{"resolution":{"name":"Done"}}}""")
    }
}
