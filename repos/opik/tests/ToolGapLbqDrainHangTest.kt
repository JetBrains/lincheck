// Second reduction attempt for the hang of ClickHouseAppenderTest (scenario 1): ClickHouseAppender's own logic
// (ClickHouseAppender.java lines 112-137 and 184-203) in plain Kotlin, without logback, Reactor or the fake DAO's
// Mono: a bounded LinkedBlockingQueue of 2, the insertInFlight and flushScheduled CAS flags, a volatile lastInsert
// future, a queue of flush tasks run by runTasks(), appends under one monitor (as logback's synchronized doAppend),
// and inserts recorded under a second monitor (as FakeUserLogTables) and completed by completeInsert().
// The same custom scenario and @Validate as ClickHouseAppenderTest's first scenario.
// It does NOT reproduce the hang either: jmm PASS, 141 invocations, exploration exhausted
// (out/logs/ToolGapLbqDrainHangTest.jmm.log). So the hang needs the parts left out here (Reactor's insert pipeline,
// logback's AppenderBase, the fake DAO's Mono, or the appender's lambdas); kept as a record of what was ruled out.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ToolGapLbqDrainHangTest {
    private val queue = LinkedBlockingQueue<Int>(2)
    private val appenderMonitor = Any()
    private val daoMonitor = Any()
    private val insertInFlight = AtomicBoolean()
    private val flushScheduled = AtomicBoolean()
    private val dropped = AtomicLong()
    @Volatile private var lastInsert: CompletableFuture<Void?> = CompletableFuture.completedFuture(null)
    private val tasks = ConcurrentLinkedQueue<Runnable>()
    private val pending = java.util.ArrayDeque<CompletableFuture<Void?>>()
    private val next = AtomicInteger(2)

    private fun flushLogs() {
        if (!insertInFlight.compareAndSet(false, true)) return
        val batch = java.util.ArrayList<Int>(1)
        queue.drainTo(batch, 1)
        if (batch.isEmpty()) { insertInFlight.set(false); return }
        val done = CompletableFuture<Void?>()
        lastInsert = done
        synchronized(daoMonitor) { pending.addLast(done) }
    }

    @Operation fun append() = synchronized(appenderMonitor) {
        val event = next.getAndIncrement()
        if (!queue.offer(event)) {
            flushLogs()
            if (!queue.offer(event)) dropped.incrementAndGet()
        }
        if (queue.size >= 1 && flushScheduled.compareAndSet(false, true)) {
            tasks.add(Runnable { flushScheduled.set(false); flushLogs() })
        }
    }

    @Operation fun runTasks() { while (true) { val task = tasks.poll() ?: break; task.run() } }

    @Operation fun completeInsert() {
        val done = synchronized(daoMonitor) { pending.pollFirst() } ?: return
        done.complete(null)
        insertInFlight.set(false)
        if (queue.size >= 1) tasks.add(Runnable { flushLogs() })
    }

    @Validate fun invariants() {
        val queued = queue.map { it }
        check(queued.size + synchronized(daoMonitor) { pending.size } + dropped.get() <= next.get().toLong())
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            addCustomScenario {
                initial {
                    actor(ToolGapLbqDrainHangTest::append)
                    actor(ToolGapLbqDrainHangTest::runTasks)
                    actor(ToolGapLbqDrainHangTest::append)
                    actor(ToolGapLbqDrainHangTest::append)
                }
                parallel {
                    thread { actor(ToolGapLbqDrainHangTest::append); actor(ToolGapLbqDrainHangTest::append) }
                    thread { actor(ToolGapLbqDrainHangTest::completeInsert); actor(ToolGapLbqDrainHangTest::runTasks) }
                }
                post { actor(ToolGapLbqDrainHangTest::runTasks) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
