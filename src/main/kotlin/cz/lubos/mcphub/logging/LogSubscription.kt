package cz.lubos.mcphub.logging

import java.time.Duration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The lines one open page still has to get: first the ones logged after the line it shows last, then every
 * new one, of one environment or of all. Made by [RecentLog.subscribe]; closing it stops the new lines.
 *
 * The thread that logs only puts a line in the queue and never waits. A page that reads more slowly than
 * the hub logs fills the queue; from then on the subscription takes no more lines, hands out the ones it
 * has, and is over. The page then asks again from the last line it got, which [RecentLog] still keeps.
 */
class LogSubscription internal constructor(
    /** Null for the whole log. */
    val environment: String?,
    backlog: List<LogEntry>,
    capacity: Int,
    private val onClose: (LogSubscription) -> Unit,
) : AutoCloseable {

    private val backlog = ArrayDeque(backlog)
    private val queue = ArrayBlockingQueue<LogEntry>(capacity)

    @Volatile
    private var closed = false

    /** Set once the queue was full: lines after the ones in the queue were left out. */
    @Volatile
    var overflowed = false
        private set

    /** True while there may be more lines to hand out. */
    val isOpen: Boolean
        get() = !closed && !(overflowed && backlog.isEmpty() && queue.isEmpty())

    internal fun offer(entry: LogEntry) {
        if (overflowed || !queue.offer(entry)) {
            overflowed = true
        }
    }

    /**
     * Up to [batch] lines, oldest first; waits up to [wait] for the first one and is empty when none came,
     * or at once when the subscription is over.
     */
    fun next(wait: Duration, batch: Int): List<LogEntry> {
        if (backlog.isNotEmpty()) {
            return List(minOf(batch, backlog.size)) { backlog.removeFirst() }
        }
        if (!isOpen) {
            return emptyList()
        }
        val first = queue.poll(wait.toMillis(), TimeUnit.MILLISECONDS) ?: return emptyList()
        val lines = mutableListOf(first)
        queue.drainTo(lines, batch - 1)
        return lines
    }

    override fun close() {
        closed = true
        onClose(this)
    }
}
