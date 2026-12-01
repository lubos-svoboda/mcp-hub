package cz.lubos.mcphub.jira

import cz.lubos.mcphub.config.AuthenticationMethod
import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class JiraRegistryTest {

    private val complete = EnvironmentProperties(
        description = "Issues of the shop",
        type = EnvironmentType.JIRA,
        url = "https://example.atlassian.net/",
        username = "alex@example.com",
        token = "token",
    )

    @Test
    fun `a complete Jira environment becomes an instance and nothing else does`() {
        val registry = JiraRegistry(
            HubProperties(
                environments = mapOf(
                    "JIRA" to complete,
                    "ARTIFACTORY" to EnvironmentProperties("Images", EnvironmentType.ARTIFACTORY, "https://artifactory.example.internal/", token = "t"),
                ),
            ),
        )

        assertThat(registry.names).containsExactly("JIRA")
        assertThat(registry.requireInstance("JIRA").readOnly).isTrue()
    }

    @Test
    fun `the e-mail address and the token are required`() {
        assertThat(failureFor(complete.copy(username = null))).contains("needs a username: the e-mail address")
        assertThat(failureFor(complete.copy(token = null))).contains("needs a token")
    }

    @Test
    fun `a writable Jira environment needs the projects it may change, written in any case`() {
        assertThat(failureFor(complete.copy(readOnly = false))).contains("needs projects")

        val registry = JiraRegistry(HubProperties(environments = mapOf("JIRA" to complete.copy(readOnly = false, projects = listOf(" shop ", "Ops")))))

        assertThat(registry.requireInstance("JIRA").writableProjects).containsExactlyInAnyOrder("SHOP", "OPS")
    }

    @Test
    fun `project, which nothing would enforce for Jira, is refused`() {
        assertThat(failureFor(complete.copy(project = "SHOP"))).contains("takes projects, not project")
    }

    @Test
    fun `a Jira environment cannot sign in with Microsoft Entra ID`() {
        assertThat(failureFor(complete.copy(authentication = AuthenticationMethod.ENTRA, entraAccount = "WORK")))
            .contains("signs in with its own token only")
    }

    private fun failureFor(properties: EnvironmentProperties): String? =
        runCatching { JiraRegistry(HubProperties(environments = mapOf("JIRA" to properties))) }
            .exceptionOrNull()?.message
}
