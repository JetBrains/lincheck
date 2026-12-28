// Verifier's G1 reduction, step 3 (run only if step 1 shows that logback is needed): the scout's plain-Kotlin copy of
// ClickHouseAppender's logic (ToolGapLbqDrainHangTest, no Reactor), with the appends going through logback's
// AppenderBase.doAppend (synchronized) of a Kotlin appender instead of a plain monitor.
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.LoggingEvent
import ch.qos.logback.core.AppenderBase
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.slf4j.LoggerFactory
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class LbqLogbackAppender : AppenderBase<ILoggingEvent>() {
    private val queue = LinkedBlockingQueue<ILoggingEvent>(2)
    private val daoMonitor = Any()
    private val insertInFlight = AtomicBoolean()
    private val flushScheduled = AtomicBoolean()
    val dropped = AtomicLong()
    @Volatile private var lastInsert: CompletableFuture<Void?> = CompletableFuture.completedFuture(null)
    private val tasks = ConcurrentLinkedQueue<Runnable>()
    private val pending = java.util.ArrayDeque<CompletableFuture<Void?>>()
    var inserted = 0

    private fun flushLogs() {
        if (!insertInFlight.compareAndSet(false, true)) return
        val batch = java.util.ArrayList<ILoggingEvent>(1)
        queue.drainTo(batch, 1)
        if (batch.isEmpty()) { insertInFlight.set(false); return }
        val done = CompletableFuture<Void?>()
        lastInsert = done
        synchronized(daoMonitor) { inserted += batch.size; pending.addLast(done) }
    }

    override fun append(event: ILoggingEvent) {
        if (!queue.offer(event)) {
            flushLogs()
            if (!queue.offer(event)) dropped.incrementAndGet()
        }
        if (queue.size >= 1 && flushScheduled.compareAndSet(false, true)) {
            tasks.add(Runnable { flushScheduled.set(false); flushLogs() })
        }
    }

    fun runTasks() { while (true) { val task = tasks.poll() ?: break; task.run() } }

    fun completeInsert() {
        val done = synchronized(daoMonitor) { pending.pollFirst() } ?: return
        done.complete(null)
        insertInFlight.set(false)
        if (queue.size >= 1) tasks.add(Runnable { flushLogs() })
    }

    fun verify(appended: Int) {
        val queued = queue.size
        val inFlight = synchronized(daoMonitor) { pending.size }
        check(queued + inserted + dropped.get() <= appended.toLong() && inFlight <= 1) {
            "queued=$queued inserted=$inserted dropped=${dropped.get()} inFlight=$inFlight"
        }
    }
}

object LbqLogbackSupport {
    init {
        (LoggerFactory.getILoggerFactory() as LoggerContext).getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).level =
            Level.OFF
        val a = LbqLogbackAppender().apply { start() }
        for (i in 0 until 4) a.doAppend(event("w$i"))
        a.runTasks(); a.completeInsert(); a.runTasks(); a.completeInsert(); a.runTasks(); a.completeInsert()
        a.verify(4)
    }

    fun ensure() {}

    fun event(message: String): ILoggingEvent = LoggingEvent().apply { this.message = message }
}

class ToolGapLbqLogbackHangTest {
    init { LbqLogbackSupport.ensure() }
    private val appender = LbqLogbackAppender().apply { start() }
    private val events = Array(8) { LbqLogbackSupport.event("e$it") }
    private val next = java.util.concurrent.atomic.AtomicInteger()

    @Operation fun append() = appender.doAppend(events[next.getAndIncrement()])
    @Operation fun runTasks() = appender.runTasks()
    @Operation fun completeInsert() = appender.completeInsert()
    @Validate fun invariants() = appender.verify(next.get())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            minimizeFailedScenario = false
            addCustomScenario {
                initial {
                    actor(ToolGapLbqLogbackHangTest::append)
                    actor(ToolGapLbqLogbackHangTest::runTasks)
                    actor(ToolGapLbqLogbackHangTest::append)
                    actor(ToolGapLbqLogbackHangTest::append)
                }
                parallel {
                    thread { actor(ToolGapLbqLogbackHangTest::append); actor(ToolGapLbqLogbackHangTest::append) }
                    thread { actor(ToolGapLbqLogbackHangTest::completeInsert); actor(ToolGapLbqLogbackHangTest::runTasks) }
                }
                post { actor(ToolGapLbqLogbackHangTest::runTasks) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
