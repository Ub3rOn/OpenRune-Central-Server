package dev.or2.central.bugs

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.slf4j.LoggerFactory

class BugRuntimeTest {
    private val logger = LoggerFactory.getLogger(BugRuntime::class.java) as Logger
    private val logs = ListAppender<ILoggingEvent>()

    @BeforeTest
    fun capture() {
        logger.isAdditive = false
        logger.addAppender(logs.apply { start() })
    }

    @AfterTest
    fun restore() {
        logger.detachAppender(logs)
        logger.isAdditive = true
    }

    private fun runtime(file: () -> Unit = {}, triage: () -> Unit = {}, poll: () -> Unit = {}, read: () -> Unit = {}): BugRuntime {
        val often = Duration.ofMillis(10)
        return BugRuntime(file, triage, poll, read, workEvery = often, pollEvery = often, readEvery = often)
    }

    private fun CountDownLatch.awaitShortly() = await(10, TimeUnit.SECONDS)

    @Test
    fun `slow triage does not delay filing and stop interrupts it`() {
        val triaging = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val filed = CountDownLatch(3)
        val runtime =
            runtime(
                file = {
                    triaging.await()
                    filed.countDown()
                },
                triage = {
                    triaging.countDown()
                    try {
                        Thread.sleep(60_000)
                    } catch (e: InterruptedException) {
                        interrupted.countDown()
                    }
                },
            )

        runtime.start()
        assertTrue(filed.awaitShortly())
        runtime.stop()

        assertTrue(interrupted.await(0, TimeUnit.SECONDS))
    }

    @Test
    fun `a failing job runs again and only its type is logged`() {
        val filed = CountDownLatch(2)
        val triaged = CountDownLatch(2)
        val polled = CountDownLatch(2)
        val read = CountDownLatch(2)
        val runtime =
            runtime(
                file = {
                    filed.countDown()
                    error("report text")
                },
                triage = {
                    triaged.countDown()
                    throw StackOverflowError("report text")
                },
                poll = {
                    polled.countDown()
                    error("report text")
                },
                read = {
                    read.countDown()
                    error("report text")
                },
            )

        runtime.start()
        for (latch in listOf(filed, triaged, polled, read)) assertTrue(latch.awaitShortly())
        runtime.stop()

        val messages = logs.list.map { it.formattedMessage }
        assertTrue(messages.any { "StackOverflowError" in it }, messages.toString())
        assertFalse(messages.any { "report text" in it })
        assertTrue(logs.list.all { it.throwableProxy == null })
    }

    @Test
    fun `nothing runs after stop`() {
        val threads = mutableSetOf<Thread>()
        val filed = CountDownLatch(1)
        val runtime =
            runtime(
                file = {
                    synchronized(threads) { threads += Thread.currentThread() }
                    filed.countDown()
                },
            )

        runtime.start()
        assertTrue(filed.awaitShortly())
        runtime.stop()

        val thread = threads.single()
        assertTrue(thread.isDaemon)
        thread.join(5_000)
        assertEquals(Thread.State.TERMINATED, thread.state)
    }
}
