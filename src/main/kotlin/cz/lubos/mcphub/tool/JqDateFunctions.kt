package cz.lubos.mcphub.tool

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.TextNode
import net.thisptr.jackson.jq.Function
import net.thisptr.jackson.jq.Scope
import net.thisptr.jackson.jq.exception.JsonQueryException
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.TextStyle
import java.time.temporal.ChronoField
import java.util.Locale

/**
 * jq 1.6's date functions, which jackson-jq leaves out. They follow jq: a time is either seconds since
 * the epoch or a "broken down time" [year, month 0-11, day, hours, minutes, seconds, weekday 0-6 with
 * Sunday 0, day of the year 0-365], and the formats are C strftime's. Times are UTC except in
 * strflocaltime and localtime, which use the hub's own time zone.
 */
internal object JqDateFunctions {

    private val nodes = JsonNodeFactory.instance
    private const val ISO_8601 = "%Y-%m-%dT%H:%M:%SZ"

    fun register(scope: Scope) {
        scope.addFunction("todate", 0, unary { TextNode(format(time(it, ZoneOffset.UTC), ISO_8601)) })
        scope.addFunction("date", 0, unary { TextNode(format(time(it, ZoneOffset.UTC), ISO_8601)) })
        scope.addFunction("fromdate", 0, unary { epochSeconds(parse(text(it, "fromdate"), ISO_8601)) })
        scope.addFunction("gmtime", 0, unary { brokenDown(time(it, ZoneOffset.UTC), fractionOf(it)) })
        scope.addFunction("localtime", 0, unary { brokenDown(time(it, ZoneId.systemDefault()), fractionOf(it)) })
        scope.addFunction("mktime", 0, unary { epochSeconds(time(it, ZoneOffset.UTC).toLocalDateTime()) })
        scope.addFunction("strftime", 1, withFormat { input, pattern -> TextNode(format(time(input, ZoneOffset.UTC), pattern)) })
        scope.addFunction("strflocaltime", 1, withFormat { input, pattern -> TextNode(format(time(input, ZoneId.systemDefault()), pattern)) })
        scope.addFunction("strptime", 1, withFormat { input, pattern ->
            val parsed = parse(text(input, "strptime"), pattern)
            brokenDown(parsed.atZone(ZoneOffset.UTC), 0.0)
        })
    }

    private fun unary(body: (JsonNode) -> JsonNode) = Function { _, _, input, _, output, _ -> output.emit(body(input), null) }

    /** The format is an expression of its own, evaluated against the same input as jq does. */
    private fun withFormat(body: (JsonNode, String) -> JsonNode) =
        Function { scope, arguments, input, _, output, _ ->
            arguments[0].apply(scope, input) { pattern ->
                if (!pattern.isTextual) throw JsonQueryException("The format must be a string, not ${pattern.nodeType}.")
                output.emit(body(input, pattern.asText()), null)
            }
        }

    /** Seconds since the epoch, or a broken down time, as a moment in the given zone. */
    private fun time(input: JsonNode, zone: ZoneId): ZonedDateTime = when {
        input.isNumber -> Instant.ofEpochMilli(Math.round(input.asDouble() * 1000)).atZone(zone)
        input.isArray && input.size() >= 6 && input.all(JsonNode::isNumber) -> {
            val seconds = input[5].asDouble()
            try {
                LocalDateTime.of(input[0].asInt(), input[1].asInt() + 1, input[2].asInt(), input[3].asInt(), input[4].asInt(), seconds.toInt())
                    .plusNanos(Math.round((seconds - seconds.toInt()) * 1e9))
                    .atZone(zone)
            } catch (failure: DateTimeException) {
                throw JsonQueryException(
                    "$input is no broken down time [year, month 0-11, day 1-31, hours 0-23, minutes 0-59, seconds 0-59, ...]: ${failure.message}",
                )
            }
        }
        else -> throw JsonQueryException("A time is seconds since the epoch or a broken down time [year, month 0-11, day, hours, minutes, seconds, ...], not $input.")
    }

    private fun fractionOf(input: JsonNode): Double = if (input.isNumber) input.asDouble() - Math.floor(input.asDouble()) else 0.0

    private fun brokenDown(time: ZonedDateTime, fraction: Double): ArrayNode = nodes.arrayNode().apply {
        add(time.year)
        add(time.monthValue - 1)
        add(time.dayOfMonth)
        add(time.hour)
        add(time.minute)
        if (fraction == 0.0) add(time.second) else add(time.second + fraction)
        add(time.dayOfWeek.value % 7)
        add(time.dayOfYear - 1)
    }

    private fun epochSeconds(time: LocalDateTime): JsonNode = nodes.numberNode(time.toEpochSecond(ZoneOffset.UTC))

    private fun text(input: JsonNode, function: String): String {
        if (!input.isTextual) throw JsonQueryException("$function takes a string, not ${input.nodeType}.")
        return input.asText()
    }

    private fun parse(text: String, pattern: String): LocalDateTime =
        try {
            LocalDateTime.from(parser(pattern).parse(text))
        } catch (failure: DateTimeException) {
            throw JsonQueryException("'$text' does not match \"$pattern\": ${failure.message}")
        }

    /** C strftime, with the conversions jq's own documentation and everyday use rely on. */
    private fun format(time: ZonedDateTime, pattern: String): String = buildString {
        var index = 0
        while (index < pattern.length) {
            val character = pattern[index]
            if (character != '%' || index + 1 == pattern.length) {
                append(character)
                index++
                continue
            }
            append(conversion(time, pattern[index + 1]))
            index += 2
        }
    }

    private fun conversion(time: ZonedDateTime, specifier: Char): String = when (specifier) {
        'Y' -> time.year.toString()
        'C' -> (time.year / 100).toString().padStart(2, '0')
        'y' -> (time.year % 100).toString().padStart(2, '0')
        'm' -> two(time.monthValue)
        'd' -> two(time.dayOfMonth)
        'e' -> time.dayOfMonth.toString().padStart(2, ' ')
        'H' -> two(time.hour)
        'I' -> two((time.hour + 11) % 12 + 1)
        'M' -> two(time.minute)
        'S' -> two(time.second)
        'p' -> if (time.hour < 12) "AM" else "PM"
        'j' -> time.dayOfYear.toString().padStart(3, '0')
        'a' -> time.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        'A' -> time.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        'b', 'h' -> time.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        'B' -> time.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        'u' -> time.dayOfWeek.value.toString()
        'w' -> (time.dayOfWeek.value % 7).toString()
        'V' -> two(time.get(java.time.temporal.IsoFields.WEEK_OF_WEEK_BASED_YEAR))
        'G' -> time.get(java.time.temporal.IsoFields.WEEK_BASED_YEAR).toString()
        's' -> time.toEpochSecond().toString()
        'z' -> DateTimeFormatter.ofPattern("xx").format(time)
        'Z' -> if (time.offset == ZoneOffset.UTC) "UTC" else time.zone.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        'F' -> "${time.year}-${two(time.monthValue)}-${two(time.dayOfMonth)}"
        'T' -> "${two(time.hour)}:${two(time.minute)}:${two(time.second)}"
        'R' -> "${two(time.hour)}:${two(time.minute)}"
        'D' -> "${two(time.monthValue)}/${two(time.dayOfMonth)}/${two(time.year % 100)}"
        'c' -> "${conversion(time, 'a')} ${conversion(time, 'b')} ${conversion(time, 'e')} ${conversion(time, 'T')} ${time.year}"
        'n' -> "\n"
        't' -> "\t"
        '%' -> "%"
        else -> throw JsonQueryException("strftime does not know %$specifier; known are %Y %C %y %m %d %e %H %I %M %S %p %j %a %A %b %B %u %w %V %G %s %z %Z %F %T %R %D %c %n %t %%.")
    }

    private fun two(value: Int) = value.toString().padStart(2, '0')

    /** strptime's conversions as java.time fields; a field the format leaves out takes its lowest value. */
    private fun parser(pattern: String): DateTimeFormatter {
        val builder = DateTimeFormatterBuilder().parseCaseInsensitive()
        var index = 0
        while (index < pattern.length) {
            val character = pattern[index]
            if (character != '%' || index + 1 == pattern.length) {
                builder.appendLiteral(character)
                index++
                continue
            }
            when (val specifier = pattern[index + 1]) {
                'Y' -> builder.appendValue(ChronoField.YEAR, 4)
                'm' -> builder.appendValue(ChronoField.MONTH_OF_YEAR, 2)
                'd' -> builder.appendValue(ChronoField.DAY_OF_MONTH, 2)
                'e' -> builder.padNext(2).appendValue(ChronoField.DAY_OF_MONTH)
                'H' -> builder.appendValue(ChronoField.HOUR_OF_DAY, 2)
                'M' -> builder.appendValue(ChronoField.MINUTE_OF_HOUR, 2)
                'S' -> builder.appendValue(ChronoField.SECOND_OF_MINUTE, 2)
                'b', 'h' -> builder.appendText(ChronoField.MONTH_OF_YEAR, TextStyle.SHORT)
                'B' -> builder.appendText(ChronoField.MONTH_OF_YEAR, TextStyle.FULL)
                'a' -> builder.appendText(ChronoField.DAY_OF_WEEK, TextStyle.SHORT)
                'A' -> builder.appendText(ChronoField.DAY_OF_WEEK, TextStyle.FULL)
                'F' -> builder.appendPattern("uuuu-MM-dd")
                'T' -> builder.appendPattern("HH:mm:ss")
                'z' -> builder.appendOffset("+HHMM", "+0000")
                'Z' -> builder.appendLiteral("UTC")
                '%' -> builder.appendLiteral('%')
                else -> throw JsonQueryException("strptime does not know %$specifier; known are %Y %m %d %e %H %M %S %a %A %b %B %F %T %z %Z %%.")
            }
            index += 2
        }
        return builder
            .parseDefaulting(ChronoField.MONTH_OF_YEAR, 1)
            .parseDefaulting(ChronoField.DAY_OF_MONTH, 1)
            .parseDefaulting(ChronoField.HOUR_OF_DAY, 0)
            .parseDefaulting(ChronoField.MINUTE_OF_HOUR, 0)
            .parseDefaulting(ChronoField.SECOND_OF_MINUTE, 0)
            .toFormatter(Locale.ENGLISH)
    }
}
