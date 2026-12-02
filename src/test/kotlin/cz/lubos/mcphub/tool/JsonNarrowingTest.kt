package cz.lubos.mcphub.tool

import net.thisptr.jackson.jq.exception.JsonQueryException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class JsonNarrowingTest {

    private fun jq(expression: String, answer: String = "null") = JsonNarrowing.narrow(answer, expression, 100_000)

    @Test
    fun `dates turn into text and back, in UTC`() {
        assertThat(jq("1764057600 | todate")).isEqualTo("\"2025-11-25T08:00:00Z\"")
        assertThat(jq("1764057600 | date")).isEqualTo("\"2025-11-25T08:00:00Z\"")
        assertThat(jq("\"2025-11-25T08:00:00Z\" | fromdate")).isEqualTo("1764057600")
        assertThat(jq("1764057600.5 | strftime(\"%Y-%m-%d %H:00 %a %b %j %Z %s\")")).isEqualTo("\"2025-11-25 08:00 Tue Nov 329 UTC 1764057600\"")
    }

    @Test
    fun `broken down times follow jq`() {
        assertThat(jq("1425599507 | gmtime")).isEqualTo("[2015,2,5,23,51,47,4,63]")
        assertThat(jq("1425599507 | gmtime | mktime")).isEqualTo("1425599507")
        assertThat(jq("\"2015-03-05T23:51:47Z\" | strptime(\"%Y-%m-%dT%H:%M:%SZ\")")).isEqualTo("[2015,2,5,23,51,47,4,63]")
        assertThat(jq("\"2015-03-05T23:51:47Z\" | strptime(\"%Y-%m-%dT%H:%M:%SZ\") | mktime")).isEqualTo("1425599507")
        assertThat(jq("[2015,2,5,23,51,47,4,63] | strftime(\"%A, %B %d, %Y\")")).isEqualTo("\"Thursday, March 05, 2015\"")
    }

    @Test
    fun `a Loki metric answer is grouped by hour, as a colleague's query did`() {
        val loki = """{"data":{"result":[{"metric":{},"values":[[1764054000,"3"],[1764057600,"5"],[1764059400,"2"]]}]}}"""

        val answer = jq(
            "[.data.result[] | .values[] | {h: ((.[0] / 3600 | floor) * 3600 | strftime(\"%m-%d %H\")), v: .[1]}] | " +
                "group_by(.h) | map(.[-1]) | map(.h + \"=\" + .v) | join(\" \")",
            loki,
        )

        assertThat(answer).isEqualTo("\"11-25 07=3 11-25 08=2\"")
    }

    @Test
    fun `log lines with nanosecond timestamps read as dates`() {
        val loki = """{"data":{"result":[{"values":[["1764057600000000000","started"]]}]}}"""

        assertThat(jq("[.data.result[].values[] | [(.[0] | tonumber / 1e9 | todate), .[1]]]", loki))
            .isEqualTo("""[["2025-11-25T08:00:00Z","started"]]""")
    }

    @Test
    fun `a wrong input or format says what was expected`() {
        assertThat(assertThrows<JsonQueryException> { jq("\"x\" | todate") }.message).startsWith("A time is seconds since the epoch")
        assertThat(assertThrows<JsonQueryException> { jq("1 | strftime(\"%Q\")") }.message).startsWith("strftime does not know %Q")
        assertThat(assertThrows<JsonQueryException> { jq("\"25.11.\" | fromdate") }.message).startsWith("'25.11.' does not match")
        assertThat(assertThrows<JsonQueryException> { jq("[2026, 12, 1, 0, 0, 0] | mktime") }.message)
            .startsWith("[2026,12,1,0,0,0] is no broken down time [year, month 0-11")
    }
}
