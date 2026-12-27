package cz.lubos.mcphub.target

import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.logging.KIND
import cz.lubos.mcphub.logging.taggedWithEnvironment
import org.slf4j.LoggerFactory
import org.slf4j.spi.LoggingEventBuilder
import org.springframework.scheduling.annotation.SchedulingConfigurer
import org.springframework.scheduling.config.IntervalTask
import org.springframework.scheduling.config.ScheduledTaskRegistrar
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Single owner of every target's state. One repeating task covers three things at once: it
 * connects in the background after startup, it keeps pooled connections exercised, and it
 * remembers why a target is unreachable between calls. A target clients cannot use is left alone.
 */
@Component
class ConnectionProbe(
    private val registries: List<TargetRegistry>,
    private val hubProperties: HubProperties,
    private val environmentAvailability: EnvironmentAvailability,
) : SchedulingConfigurer {

    private val logger = LoggerFactory.getLogger(this.javaClass)
    private val statusByEnvironment = ConcurrentHashMap<String, EnvironmentStatus>()
    private val roundsRunning = AtomicInteger()

    @Volatile
    private var lastRoundFinishedAt: Instant? = null

    /** As of the last change; compared with the next one. */
    private var availableNames: Set<String> = availableTargets().map(ProbeTarget::name).toSet()

    init {
        val startedAt = Instant.now()
        allTargets().forEach { target ->
            statusByEnvironment[target.name] = EnvironmentStatus(ConnectionState.CONNECTING, startedAt)
        }
        targetsNamed(allTargets().map { it.name } - availableNames).forEach(ProbeTarget::becameUnavailable)
        environmentAvailability.onChange(::followAvailability)
    }

    override fun configureTasks(taskRegistrar: ScheduledTaskRegistrar) {
        taskRegistrar.addFixedDelayTask(
            IntervalTask(
                Runnable { probeAll() },
                Duration.ofSeconds(hubProperties.probe.intervalSeconds),
                Duration.ZERO,
            ),
        )
    }

    fun statusOf(environmentName: String): EnvironmentStatus? = statusByEnvironment[environmentName]

    val isProbing: Boolean get() = roundsRunning.get() > 0

    fun lastRoundFinishedAt(): Instant? = lastRoundFinishedAt

    fun probeAll() {
        roundsRunning.incrementAndGet()
        probeRound()
    }

    /**
     * Starts a round at once without waiting for it, for example right after a sign-in. The round
     * counts as running before this returns, so a page rendered next already shows it.
     */
    fun probeAllInBackground() {
        roundsRunning.incrementAndGet()
        Thread.ofVirtual().name("requested-probe").start { probeRound() }
    }

    /** Checks one target at once, for when only that one is awaited. */
    fun probeInBackground(environmentName: String) {
        val target = availableTargets().firstOrNull { it.name == environmentName }
            ?: throw IllegalArgumentException("No available environment is named '$environmentName'.")
        // Asked for this one environment by name, so refused credentials get their single new attempt.
        target.allowOneSignInAttempt()
        probeInBackground(target)
    }

    private fun probeInBackground(target: ProbeTarget) {
        roundsRunning.incrementAndGet()
        Thread.ofVirtual().name("requested-probe").start {
            try {
                probe(target)
            } finally {
                roundsRunning.decrementAndGet()
            }
        }
    }

    /** Each target on a thread of its own, so an unreachable one cannot hold up the others. */
    private fun probeRound() {
        try {
            // Closing the executor waits for every probe of the round.
            Executors.newVirtualThreadPerTaskExecutor().use { executor ->
                availableTargets().forEach { target -> executor.execute { probe(target) } }
            }
        } finally {
            lastRoundFinishedAt = Instant.now()
            roundsRunning.decrementAndGet()
        }
    }

    /** A target may become unavailable during its check, which then leaves a connection open. */
    @Synchronized
    private fun releaseIfUnavailable(target: ProbeTarget) {
        if (!environmentAvailability.isAvailable(target.name)) {
            target.becameUnavailable()
        }
    }

    /** Lets go of the targets clients can no longer use and connects to those they can use again. */
    @Synchronized
    private fun followAvailability() {
        val before = availableNames
        availableNames = availableTargets().map(ProbeTarget::name).toSet()
        targetsNamed(before - availableNames).forEach(ProbeTarget::becameUnavailable)
        targetsNamed(availableNames - before).forEach { target ->
            target.becameAvailable()
            statusByEnvironment[target.name] = EnvironmentStatus(ConnectionState.CONNECTING, Instant.now())
            probeInBackground(target)
        }
    }

    private fun allTargets(): List<ProbeTarget> = registries.flatMap(TargetRegistry::targets)

    private fun availableTargets(): List<ProbeTarget> = allTargets().filter { environmentAvailability.isAvailable(it.name) }

    private fun targetsNamed(names: Collection<String>): List<ProbeTarget> = allTargets().filter { it.name in names }

    private fun probe(target: ProbeTarget) = taggedWithEnvironment(target.name) {
        try {
            val note = target.checkReachable()
            record(target.name, ConnectionState.UP, lastError = null, note = note)
        } catch (failure: Exception) {
            record(target.name, ConnectionState.DOWN, describe(failure), note = null, expected = failure is WaitingForUser)
        }
        releaseIfUnavailable(target)
    }

    /** Atomic per target, because a requested round may probe a target while the scheduled one does too. */
    private fun record(
        environmentName: String,
        connectionState: ConnectionState,
        lastError: String?,
        note: String?,
        expected: Boolean = false,
    ) {
        var transition: EnvironmentStatus? = null
        statusByEnvironment.compute(environmentName) { _, previousStatus ->
            if (previousStatus != null && previousStatus.connectionState == connectionState) {
                // Same state as before: refresh the error text, keep `since`, and stay quiet in the
                // log. Without this a disconnected network would fill the log with identical traces.
                previousStatus.copy(lastError = lastError, note = note)
            } else {
                EnvironmentStatus(connectionState, Instant.now(), lastError, note).also { transition = it }
            }
        }
        transition?.let { status -> logTransition(status, expected) }
    }

    /** The line is tagged with the environment's name, so the text leaves it out. */
    private fun logTransition(status: EnvironmentStatus, expected: Boolean) {
        when (status.connectionState) {
            ConnectionState.UP -> logger.atInfo().stateFields("UP", null).log("Reachable")
            ConnectionState.DOWN -> if (expected) {
                logger.atInfo().stateFields("WAITS", status.lastError).log("Waits: {}", status.lastError)
            } else {
                logger.atWarn().stateFields("DOWN", status.lastError).log("Unreachable: {}", status.lastError)
            }
            ConnectionState.CONNECTING -> logger.atInfo().stateFields("CONNECTING", null).log("Connecting")
        }
    }

    /** The status pages show the state as a badge, from these fields. */
    private fun LoggingEventBuilder.stateFields(state: String, detail: String?): LoggingEventBuilder {
        addKeyValue(KIND, "state").addKeyValue("state", state)
        return if (detail == null) this else addKeyValue("detail", detail)
    }

    /** The driver's own wording is kept; only the cause is unwrapped when it adds detail. */
    private fun describe(failure: Exception): String {
        val cause = failure.cause
        if (cause == null || cause.message == null || cause.message == failure.message) {
            return failure.message ?: failure.javaClass.simpleName
        }
        return "${failure.message} (${cause.message})"
    }
}
