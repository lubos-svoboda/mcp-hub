package cz.lubos.mcphub.status

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import cz.lubos.mcphub.logging.LogSubscription
import cz.lubos.mcphub.logging.RecentLog
import org.springframework.context.SmartLifecycle
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * Sends the log pages the lines the hub keeps and then each new line as it is logged, as server-sent events.
 * Each event carries one or more lines as JSON, and the sequence of the newest as its id: a browser that
 * lost the stream asks again with that id in Last-Event-ID and gets the lines it missed, as long as the hub
 * still keeps them.
 */
@RestController
class LogStreamController(private val recentLog: RecentLog) : SmartLifecycle {

    private val openStreams = ConcurrentHashMap.newKeySet<SseEmitter>()

    @Volatile
    private var running = false

    /**
     * The lines of [environment], or of the whole log without it, logged after [after] or after the line in
     * Last-Event-ID. A page of an earlier run of the hub gets no stream: its lines and sequences are gone,
     * and the page loads itself again whole on its next update.
     */
    @GetMapping(LOG_STREAM_PATH, produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun stream(
        @RequestParam run: String,
        @RequestParam(required = false) environment: String?,
        @RequestParam(required = false) after: Long?,
        @RequestHeader(name = "Last-Event-ID", required = false) lastEventId: Long?,
    ): ResponseEntity<SseEmitter> {
        if (run != RUN_ID) {
            return ResponseEntity.noContent().build()
        }
        val subscription = recentLog.subscribe(environment, lastEventId ?: after ?: 0, QUEUED_LINES)
        val emitter = SseEmitter(STREAM_TIMEOUT.toMillis())
        openStreams += emitter
        val end = Runnable {
            openStreams -= emitter
            subscription.close()
        }
        emitter.onCompletion(end)
        emitter.onError { end.run() }
        // The browser connects again on its own and goes on from the last line it got.
        emitter.onTimeout(emitter::complete)
        Thread.ofVirtual().name("log-stream").start { send(emitter, subscription) }
        return ResponseEntity.ok(emitter)
    }

    private fun send(emitter: SseEmitter, subscription: LogSubscription) {
        try {
            emitter.send(SseEmitter.event().comment("connected").reconnectTime(RECONNECT.toMillis()))
            streamLines(
                subscription,
                send = { newest, lines -> emitter.send(SseEmitter.event().id(newest.toString()).name(LINES_EVENT).data(lines)) },
                keepAlive = { emitter.send(SseEmitter.event().comment("")) },
            )
            emitter.complete()
        } catch (_: IOException) {
            // The browser is gone; the container ends the request and the completion closes the subscription.
        } catch (_: IllegalStateException) {
            // The stream was ended meanwhile, by its timeout or by the hub shutting down.
        } finally {
            subscription.close()
        }
    }

    override fun start() {
        running = true
    }

    /**
     * Ends the open streams before the web server shuts down, which would otherwise wait for them; the
     * browsers try again and find the restarted hub.
     */
    override fun stop() {
        running = false
        openStreams.forEach(SseEmitter::complete)
    }

    override fun isRunning() = running

    companion object {
        const val LINES_EVENT = "lines"

        /** Lines waiting for a page that reads slowly; a page further behind gets its stream ended and asks again. */
        private const val QUEUED_LINES = 1_000

        /** A stream lasts at most this long; the browser then asks again from its last line. */
        private val STREAM_TIMEOUT = Duration.ofMinutes(30)

        /** How soon a browser connects again after the stream ended or broke. */
        private val RECONNECT = Duration.ofSeconds(1)
    }
}

/** Lines sent in one event at most, so that the whole log a page starts with arrives in parts. */
private const val LINES_PER_EVENT = 2_000

/** A quiet stream sends a comment this often, which finds a browser that is gone and keeps proxies from closing it. */
private val KEEP_ALIVE = Duration.ofSeconds(15)

/** One line of the log as the page's script reads it. */
internal data class StreamedLine(
    val sequence: Long,
    val time: String,
    val level: String,
    val logger: String,
    val environment: String?,
    val message: String,
    val stackTrace: String?,
    /** Left out when the line has none, as most have. */
    @get:JsonInclude(JsonInclude.Include.NON_EMPTY)
    val fields: Map<String, String>,
    /** Left out for a line logged outside a tool call. */
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val session: String? = null,
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val folder: String? = null,
)

private val lineWriter = ObjectMapper().writerFor(object : TypeReference<List<StreamedLine>>() {})

/**
 * Hands the lines of [subscription] to [send] as a JSON array, oldest first, together with the sequence of
 * the newest, until the subscription is over; with no line for a while, calls [keepAlive]. JSON writes a
 * line break inside a message or stack trace as \n, so each event is one line of text. The page puts the
 * text in the page as text, never as markup.
 */
internal fun streamLines(
    subscription: LogSubscription,
    send: (newest: Long, lines: String) -> Unit,
    keepAlive: () -> Unit,
    wait: Duration = KEEP_ALIVE,
) {
    while (subscription.isOpen) {
        val lines = subscription.next(wait, LINES_PER_EVENT)
        if (lines.isEmpty()) {
            if (subscription.isOpen) keepAlive()
            continue
        }
        val streamed = lines.map { StreamedLine(it.sequence, it.time.toString(), it.level, it.logger, it.environment, it.message, it.stackTrace, it.fields, it.session, it.folder) }
        send(lines.last().sequence, lineWriter.writeValueAsString(streamed))
    }
}
