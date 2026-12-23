package cz.lubos.mcphub.jira

import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentSettings
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.http.HttpApi
import cz.lubos.mcphub.http.HttpTargetRegistry
import org.springframework.stereotype.Component

@Component
class JiraRegistry(hubProperties: HubProperties) :
    HttpTargetRegistry<JiraInstance>(hubProperties, EnvironmentType.JIRA, "Jira instance", "instances") {

    override fun create(environmentName: String, properties: EnvironmentProperties, settings: EnvironmentSettings): JiraInstance {
        // Copied from a Harbor entry, it would look like a limit that nothing enforces; projects is the one that is.
        require(properties.project == null) {
            "Environment $environmentName is a Jira instance, which takes projects, not project."
        }
        val projects = properties.projects.map { it.trim().uppercase() }.filter(String::isNotEmpty).toSet()
        require(properties.readOnly != false || projects.isNotEmpty()) {
            "Environment $environmentName is a writable Jira instance and needs projects: the keys of the " +
                "projects its writing tools may change, for example [SHOP]."
        }
        return JiraInstance(
            settings = settings,
            baseUrl = properties.url,
            email = requireNotNull(properties.username) {
                "Environment $environmentName is a Jira instance and needs a username: the e-mail address the API token belongs to."
            },
            token = properties.requireToken(environmentName),
            writableProjects = projects,
            httpClient = HttpApi.createHttpClient(properties.caFile, settings.connectTimeoutSeconds),
        )
    }
}
