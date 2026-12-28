package dev.or2.central.bugs

import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import org.slf4j.LoggerFactory

/** Runs the jobs of [BugService]. Filing has its own thread, so a slow model never delays it. */
class BugRuntime internal constructor(
    private val fileAndSend: () -> Unit,
    private val triagePending: () -> Unit,
    private val pollIssues: () -> Unit,
    private val workEvery: Duration,
    private val pollEvery: Duration,
) {
    constructor(service: BugService) : this(
        service::fileAndSend,
        service::triagePending,
        service::pollIssues,
        workEvery = Duration.ofSeconds(15),
        pollEvery = Duration.ofMinutes(2),
    )

    private val log = LoggerFactory.getLogger(BugRuntime::class.java)
    private val filing = executor("bug-filing")
    private val triage = executor("bug-triage")

    fun start() {
        filing.repeat("Filing", workEvery, fileAndSend)
        triage.repeat("Triage", workEvery, triagePending)
        triage.repeat("Polling", pollEvery, pollIssues)
    }

    fun stop() {
        val executors = listOf(filing, triage)
        executors.forEach { it.shutdownNow() }
        val deadline = System.nanoTime() + STOP_WAIT.toNanos()
        executors.forEach { it.awaitTermination(deadline - System.nanoTime(), TimeUnit.NANOSECONDS) }
    }

    private fun ScheduledExecutorService.repeat(name: String, every: Duration, job: () -> Unit) {
        scheduleWithFixedDelay(
            {
                try {
                    job()
                } catch (e: Throwable) {
                    // An uncaught error would silently end the schedule.
                    log.warn("{} of bug reports failed: {}", name, e.javaClass.simpleName)
                }
            },
            0,
            every.toMillis(),
            TimeUnit.MILLISECONDS,
        )
    }

    private fun executor(name: String) =
        Executors.newSingleThreadScheduledExecutor { Thread(it, name).apply { isDaemon = true } }

    private companion object {
        val STOP_WAIT: Duration = Duration.ofSeconds(5)
    }
}
