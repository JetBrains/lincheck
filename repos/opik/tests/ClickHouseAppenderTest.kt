// comet-ml/opik@25d8c05d — com.comet.opik.infrastructure.log.ClickHouseAppender, the logback appender that batches the
// user-facing logs (automation rule and alert logs) into ClickHouse. Its own coordination (ClickHouseAppender.java):
// a bounded LinkedBlockingQueue of batchSize * maxQueuedBatches events (line 87); `insertInFlight`, an AtomicBoolean
// set by compareAndSet before a batch is drained and cleared when its insert completes (lines 113-137: "Set while an
// insert is in flight, so there is at most one at a time", line 71); `flushScheduled`, an AtomicBoolean that lets one
// append queue a threshold-triggered flush on the scheduler (lines 197-202, comment line 74); an append that finds the
// queue full flushes on its own thread and counts the event as dropped if the queue is still full (lines 190-195);
// the completion of an insert resubmits a flush when a full batch is waiting (lines 133-135); `lastInsert` is the
// future of the insert in flight, "set before subscribing and always completes normally, so stop() waits for this
// insert" (lines 126-128).
//
// Built at the class level (GUIDE-RUN3 §2.4): the package-private constructor (line 80) with a ManualScheduler (the
// ScheduledExecutorService: execute() queues, runTasks() runs the queue on the calling thread, as the single flush
// thread would; scheduleAtFixedRate's tick is recorded and never run, see below) and a fake DAO whose saveAll() Mono
// records the batch and completes when completeInsert() is called. Appends go through logback's AppenderBase.doAppend
// (synchronized, as in production). Reactor's Schedulers.parallel() (the insert timeout's timer, line 148) is replaced
// by a timer that never fires, so an insert ends only through completeInsert(). The periodic tick is left out because it
// also resets the dropped-event counter (line 106) that the validation reads.
//
// Checked after every run (@Validate, since an append's effect depends legitimately on the interleaving and the
// operations return nothing): every appended event is inserted once, still queued, or counted as dropped; at most one
// insert is ever in flight; the flag and lastInsert agree with the insert in flight; and a full batch never waits
// without a flush queued (the intent of lines 133-135 and 197-202).
package com.comet.opik.infrastructure.log

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.LoggingEvent
import ch.qos.logback.core.AppenderBase
import com.comet.opik.domain.evaluators.UserLog
import com.comet.opik.infrastructure.ClickHouseLogAppenderConfig
import com.comet.opik.infrastructure.log.tables.UserLogTableFactory
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.slf4j.LoggerFactory
import reactor.core.CoreSubscriber
import reactor.core.Disposable
import reactor.core.Disposables
import reactor.core.publisher.Mono
import reactor.core.publisher.Operators
import reactor.core.scheduler.Scheduler
import reactor.core.scheduler.Schedulers
import java.time.Duration
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.BlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** The insert timeout's timer: delayed tasks never run, so no thread is started and no insert times out. */
class NeverFiringTimer : Scheduler {
    override fun schedule(task: Runnable): Disposable { task.run(); return Disposables.disposed() }
    override fun schedule(task: Runnable, delay: Long, unit: TimeUnit): Disposable = Disposables.single()
    override fun createWorker(): Scheduler.Worker = object : Scheduler.Worker {
        private val disposed = AtomicBoolean()
        override fun schedule(task: Runnable): Disposable { task.run(); return Disposables.disposed() }
        override fun schedule(task: Runnable, delay: Long, unit: TimeUnit): Disposable = Disposables.single()
        override fun dispose() { disposed.set(true) }
        override fun isDisposed(): Boolean = disposed.get()
    }
}

/** The appender's single flush thread, run by the test: execute() queues, runTasks() runs what is queued. */
class ManualScheduler : AbstractExecutorService(), ScheduledExecutorService {
    private val tasks = ConcurrentLinkedQueue<Runnable>()
    @Volatile var tick: Runnable? = null

    fun runTasks(): Int {
        var n = 0
        while (true) {
            val task = tasks.poll() ?: break
            task.run()
            n++
        }
        return n
    }

    fun pending(): Int = tasks.size

    override fun execute(command: Runnable) { tasks.add(command) }
    override fun scheduleAtFixedRate(command: Runnable, initialDelay: Long, period: Long, unit: TimeUnit):
        ScheduledFuture<*>? { tick = command; return null }
    override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
        throw UnsupportedOperationException()
    override fun <V : Any?> schedule(callable: Callable<V>, delay: Long, unit: TimeUnit): ScheduledFuture<V> =
        throw UnsupportedOperationException()
    override fun scheduleWithFixedDelay(command: Runnable, initialDelay: Long, delay: Long, unit: TimeUnit):
        ScheduledFuture<*> = throw UnsupportedOperationException()
    override fun shutdown() = throw UnsupportedOperationException()
    override fun shutdownNow(): MutableList<Runnable> = throw UnsupportedOperationException()
    override fun isShutdown(): Boolean = false
    override fun isTerminated(): Boolean = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = throw UnsupportedOperationException()
}

/** ClickHouse: records each batch at subscription; the insert stays in flight until [completeOne]. */
class FakeUserLogTables : UserLogTableFactory, UserLogTableFactory.UserLogTableDAO {
    private val lock = Any()
    private val inserted = java.util.ArrayList<String>()
    private val pending = java.util.ArrayDeque<CoreSubscriber<in Void>>()
    private var maxInFlight = 0

    override fun getDAO(userLog: UserLog): UserLogTableFactory.UserLogTableDAO = this

    override fun saveAll(events: List<ILoggingEvent>): Mono<Void> = object : Mono<Void>() {
        override fun subscribe(actual: CoreSubscriber<in Void>) {
            actual.onSubscribe(Operators.emptySubscription())
            synchronized(lock) {
                for (e in events) inserted.add(e.message)
                pending.addLast(actual)
                if (pending.size > maxInFlight) maxInFlight = pending.size
            }
        }
    }

    /** Completes the oldest insert in flight; false if there is none. */
    fun completeOne(): Boolean {
        val s = synchronized(lock) { pending.pollFirst() } ?: return false
        s.onComplete()
        return true
    }

    fun inserted(): List<String> = synchronized(lock) { java.util.ArrayList(inserted) }
    fun inFlight(): Int = synchronized(lock) { pending.size }
    fun maxInFlight(): Int = synchronized(lock) { maxInFlight }
}

object AppenderSupport {
    const val BATCH_SIZE = 1
    const val MAX_QUEUED_BATCHES = 2

    private val queueField = ClickHouseAppender::class.java.getDeclaredField("logQueue").apply { isAccessible = true }
    private val droppedField = ClickHouseAppender::class.java.getDeclaredField("dropped").apply { isAccessible = true }
    private val inFlightField =
        ClickHouseAppender::class.java.getDeclaredField("insertInFlight").apply { isAccessible = true }
    private val lastInsertField =
        ClickHouseAppender::class.java.getDeclaredField("lastInsert").apply { isAccessible = true }

    init {
        // No log output from inside the explored executions (the appender's own logger and reactor's).
        (LoggerFactory.getILoggerFactory() as LoggerContext).getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).level =
            Level.OFF
        Schedulers.setFactory(object : Schedulers.Factory {
            override fun newParallel(parallelism: Int, threadFactory: ThreadFactory): Scheduler = NeverFiringTimer()
        })
        Schedulers.parallel()
        // Warm-up: every code path once, before a checker is attached (class loading, lambdas, reactor's statics).
        val s = ManualScheduler()
        val dao = FakeUserLogTables()
        val a = appender(dao, s)
        for (i in 0 until 4) a.doAppend(event("w$i"))
        s.runTasks(); dao.completeOne(); s.runTasks(); dao.completeOne(); s.runTasks(); dao.completeOne()
        s.runTasks()
        check(a, dao, s, 4)
    }

    fun ensure() {}

    fun config() = ClickHouseLogAppenderConfig().apply {
        batchSize = BATCH_SIZE
        maxQueuedBatches = MAX_QUEUED_BATCHES
        flushIntervalDuration = Duration.ofSeconds(1)
        shutdownTimeout = Duration.ofSeconds(1)
        insertTimeout = Duration.ofSeconds(10)
    }

    /** The appender, started; typed as its public superclass because the class itself is package-private. */
    fun appender(dao: FakeUserLogTables, scheduler: ManualScheduler): AppenderBase<ILoggingEvent> =
        ClickHouseAppender(dao, config(), scheduler).apply { start() }

    fun event(message: String): ILoggingEvent = LoggingEvent().apply {
        this.message = message
        mdcPropertyMap = mapOf(UserLog.MARKER to UserLog.AUTOMATION_RULE_EVALUATOR.name)
    }

    /** The invariants listed in the header of ClickHouseAppenderTest.kt; throws with the state when one fails. */
    fun check(appender: AppenderBase<ILoggingEvent>, dao: FakeUserLogTables, scheduler: ManualScheduler, appended: Int) {
        @Suppress("UNCHECKED_CAST")
        val queued = (queueField.get(appender) as BlockingQueue<ILoggingEvent>).map { it.message }
        val dropped = (droppedField.get(appender) as AtomicLong).get()
        val flag = (inFlightField.get(appender) as AtomicBoolean).get()
        val lastInsertDone = (lastInsertField.get(appender) as CompletableFuture<*>).isDone
        val inserted = dao.inserted()
        val inFlight = dao.inFlight()
        val all = inserted + queued
        val state = "appended=$appended inserted=$inserted queued=$queued dropped=$dropped inFlight=$inFlight " +
            "maxInFlight=${dao.maxInFlight()} insertInFlight=$flag lastInsertDone=$lastInsertDone " +
            "tasksQueued=${scheduler.pending()}"
        check(all.toSet().size == all.size && all.size + dropped == appended.toLong()) { "lost or duplicated: $state" }
        check(dao.maxInFlight() <= 1) { "two inserts in flight: $state" }
        check(flag == (inFlight == 1) && lastInsertDone == (inFlight == 0)) { "flag/lastInsert: $state" }
        check(flag || queued.size < BATCH_SIZE || scheduler.pending() > 0) { "full batch without a flush: $state" }
    }
}

class ClickHouseAppenderTest {
    init { AppenderSupport.ensure() }

    private val scheduler = ManualScheduler()
    private val dao = FakeUserLogTables()
    private val appender = AppenderSupport.appender(dao, scheduler)
    private val events = (0 until 8).map { AppenderSupport.event("e$it") }
    private val next = AtomicInteger()

    /** A logging call that reaches the appender: AppenderBase.doAppend -> append. */
    @Operation fun append() = appender.doAppend(events[next.getAndIncrement()])

    /** The flush thread runs the flushes queued so far. */
    @Operation(nonParallelGroup = "scheduler") fun runTasks() { scheduler.runTasks() }

    /** ClickHouse answers the oldest insert in flight (on whichever thread). */
    @Operation fun completeInsert() { dao.completeOne() }

    @Validate fun invariants() = AppenderSupport.check(appender, dao, scheduler, next.get())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
            // An insert is in flight and the queue is full: one thread appends (the append flushes on its own thread,
            // or drops), the flush thread runs the queued threshold flush, and ClickHouse answers concurrently.
            addCustomScenario {
                initial {
                    actor(ClickHouseAppenderTest::append)
                    actor(ClickHouseAppenderTest::runTasks)
                    actor(ClickHouseAppenderTest::append)
                    actor(ClickHouseAppenderTest::append)
                }
                parallel {
                    thread { actor(ClickHouseAppenderTest::append); actor(ClickHouseAppenderTest::append) }
                    thread { actor(ClickHouseAppenderTest::completeInsert); actor(ClickHouseAppenderTest::runTasks) }
                }
                post { actor(ClickHouseAppenderTest::runTasks) }
            }
            // Two appenders and the flush thread, starting empty.
            addCustomScenario {
                parallel {
                    thread { actor(ClickHouseAppenderTest::append); actor(ClickHouseAppenderTest::completeInsert) }
                    thread { actor(ClickHouseAppenderTest::append); actor(ClickHouseAppenderTest::append) }
                    thread { actor(ClickHouseAppenderTest::runTasks); actor(ClickHouseAppenderTest::runTasks) }
                }
                post { actor(ClickHouseAppenderTest::completeInsert) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
