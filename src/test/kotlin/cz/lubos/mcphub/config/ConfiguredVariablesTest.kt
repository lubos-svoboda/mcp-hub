package cz.lubos.mcphub.config

import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment

class ConfiguredVariablesTest {

    private val headerSetting = "mcp-hub.environments.NOTES.headers.X-Api-Key"
    private val passwordSetting = "mcp-hub.environments.ORACLE_SALES_DB.password"

    @Test
    fun `variables that are not defined stop the start and are named`() {
        val environment = environment(headerSetting to "Bearer \${TEST_NOTES_API_KEY}", passwordSetting to "\${TEST_SALES_PASSWORD}")

        assertThatThrownBy { requireEveryVariableDefined(environment) }
            .hasMessageContainingAll("TEST_NOTES_API_KEY", "TEST_SALES_PASSWORD", "secrets.env")
    }

    @Test
    fun `a defined variable, an empty one and one with a default are fine`() {
        val environment = environment(
            headerSetting to "\${TEST_NOTES_API_KEY}",
            passwordSetting to "\${TEST_SALES_PASSWORD}",
            "mcp-hub.environments.NOTES.url" to "\${TEST_NOTES_URL:http://127.0.0.1/mcp}",
            "TEST_NOTES_API_KEY" to "abc",
            "TEST_SALES_PASSWORD" to "",
        )

        assertThatCode { requireEveryVariableDefined(environment) }.doesNotThrowAnyException()
    }

    /** Such a password works, and naming the part in braces would show a piece of it. */
    @Test
    fun `a password that looks like a reference is left alone`() {
        val environment = environment(passwordSetting to "\${TEST_SALES_PASSWORD}", "TEST_SALES_PASSWORD" to "ab\${cd}ef")

        assertThatCode { requireEveryVariableDefined(environment) }.doesNotThrowAnyException()
    }

    @ParameterizedTest
    @ValueSource(strings = ["false", "FALSE", "off", "\${TEST_ENABLED:false}"])
    fun `a disabled environment needs no variables, the others still do`(enabled: String) {
        val environment = environment(
            headerSetting to "\${TEST_NOTES_API_KEY}",
            passwordSetting to "\${TEST_SALES_PASSWORD}",
            "mcp-hub.environments.NOTES.enabled" to enabled,
            "mcp-hub.environments.ORACLE_SALES_DB.enabled" to "true",
        )

        assertThatThrownBy { requireEveryVariableDefined(environment) }
            .hasMessageContaining("TEST_SALES_PASSWORD")
            .message().doesNotContain("TEST_NOTES_API_KEY")
    }

    @Test
    fun `settings of others are not checked`() {
        assertThatCode { requireEveryVariableDefined(environment("other.setting" to "\${TEST_OTHER}")) }.doesNotThrowAnyException()
    }

    private fun environment(vararg settings: Pair<String, String>) =
        StandardEnvironment().apply { propertySources.addFirst(MapPropertySource("configuration", mapOf(*settings))) }
}
