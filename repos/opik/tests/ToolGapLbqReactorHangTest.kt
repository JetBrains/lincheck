// Verifier's G1 reduction, step 2: the scout's plain-Kotlin copy of ClickHouseAppender's logic
// (ToolGapLbqDrainHangTest: a LinkedBlockingQueue of 2, the insertInFlight/flushScheduled CAS flags, a queue of flush
// tasks, appends under one monitor), now with the appender's Reactor insert pipeline
// (ClickHouseAppender.java:127-157: Mono.when(save).timeout(..).onErrorResume(..).doFinally(..).subscribe(), where
// doFinally clears the flag and queues the next flush) over a fake save Mono that completes in completeInsert().
// No opik class, no logback. Three variants of the pipeline:
//   ToolGapLbqReactorHangTest          mode 0: when + timeout + onErrorResume + doFinally (as the appender)
//   ToolGapLbqReactorNoTimeoutTest     mode 1: when + onErrorResume + doFinally (no timer)
//   ToolGapLbqReactorDoFinallyTest     mode 2: the save Mono + doFinally only
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import com.comet.opik.infrastructure.log.NeverFiringTimer
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.slf4j.LoggerFactory
import reactor.core.CoreSubscriber
import reactor.core.publisher.Mono
import reactor.core.publisher.Operators
import reactor.core.scheduler.Scheduler
import reactor.core.scheduler.Schedulers
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class LbqReactorFlusher(private val mode: Int) {
    private val queue = LinkedBlockingQueue<Int>(2)
    private val appenderMonitor = Any()
    private val daoMonitor = Any()
    private val insertInFlight = AtomicBoolean()
    private val flushScheduled = AtomicBoolean()
    private val dropped = AtomicLong()
    @Volatile private var lastInsert: CompletableFuture<Void?> = CompletableFuture.completedFuture(null)
    private val tasks = ConcurrentLinkedQueue<Runnable>()
    private val pending = java.util.ArrayDeque<CoreSubscriber<in Void>>()
    private val next = AtomicInteger(2)
    private var inserted = 0

    private fun fakeSave(batch: java.util.ArrayList<Int>): Mono<Void> = object : Mono<Void>() {
        override fun subscribe(actual: CoreSubscriber<in Void>) {
            actual.onSubscribe(Operators.emptySubscription())
            synchronized(daoMonitor) {
                inserted += batch.size
                pending.addLast(actual)
            }
        }
    }

    private fun pipeline(batch: java.util.ArrayList<Int>): Mono<Void> {
        val save: Mono<Void> = Mono.defer { fakeSave(batch) }.onErrorResume { Mono.empty() }
        return when (mode) {
            0 -> Mono.`when`(java.util.List.of(save)).timeout(Duration.ofSeconds(10)).onErrorResume { Mono.empty() }
            1 -> Mono.`when`(java.util.List.of(save)).onErrorResume { Mono.empty() }
            else -> fakeSave(batch)
        }
    }

    fun flushLogs() {
        if (!insertInFlight.compareAndSet(false, true)) return
        val batch = java.util.ArrayList<Int>(1)
        queue.drainTo(batch, 1)
        if (batch.isEmpty()) { insertInFlight.set(false); return }
        val done = CompletableFuture<Void?>()
        lastInsert = done
        pipeline(batch)
            .doFinally {
                done.complete(null)
                insertInFlight.set(false)
                if (queue.size >= 1) tasks.add(Runnable { flushLogs() })
            }
            .subscribe()
    }

    fun append() = synchronized(appenderMonitor) {
        val event = next.getAndIncrement()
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
        val s = synchronized(daoMonitor) { pending.pollFirst() } ?: return
        s.onComplete()
    }

    fun verify() {
        val queued = queue.size
        val inFlight = synchronized(daoMonitor) { pending.size }
        check(queued + inserted + dropped.get() <= next.get().toLong() && inFlight <= 1) {
            "queued=$queued inserted=$inserted dropped=${dropped.get()} inFlight=$inFlight"
        }
    }
}

object LbqReactorSupport {
    init {
        (LoggerFactory.getILoggerFactory() as LoggerContext).getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).level =
            Level.OFF
        Schedulers.setFactory(object : Schedulers.Factory {
            override fun newParallel(parallelism: Int, threadFactory: ThreadFactory): Scheduler = NeverFiringTimer()
        })
        Schedulers.parallel()
        // Every path once before a checker is attached (class loading, lambdas, reactor's statics).
        for (mode in 0..2) {
            val f = LbqReactorFlusher(mode)
            f.append(); f.runTasks(); f.append(); f.append(); f.append()
            f.completeInsert(); f.runTasks(); f.completeInsert(); f.runTasks(); f.completeInsert(); f.runTasks()
            f.verify()
        }
    }

    fun ensure() {}

}

class ToolGapLbqReactorHangTest {
    init { LbqReactorSupport.ensure() }
    private val f = LbqReactorFlusher(0)

    @Operation fun append() = f.append()
    @Operation fun runTasks() = f.runTasks()
    @Operation fun completeInsert() = f.completeInsert()
    @Validate fun invariants() = f.verify()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            minimizeFailedScenario = false
            addCustomScenario {
                initial {
                    actor(ToolGapLbqReactorHangTest::append)
                    actor(ToolGapLbqReactorHangTest::runTasks)
                    actor(ToolGapLbqReactorHangTest::append)
                    actor(ToolGapLbqReactorHangTest::append)
                }
                parallel {
                    thread { actor(ToolGapLbqReactorHangTest::append); actor(ToolGapLbqReactorHangTest::append) }
                    thread { actor(ToolGapLbqReactorHangTest::completeInsert); actor(ToolGapLbqReactorHangTest::runTasks) }
                }
                post { actor(ToolGapLbqReactorHangTest::runTasks) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

class ToolGapLbqReactorNoTimeoutTest {
    init { LbqReactorSupport.ensure() }
    private val f = LbqReactorFlusher(1)

    @Operation fun append() = f.append()
    @Operation fun runTasks() = f.runTasks()
    @Operation fun completeInsert() = f.completeInsert()
    @Validate fun invariants() = f.verify()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            minimizeFailedScenario = false
            addCustomScenario {
                initial {
                    actor(ToolGapLbqReactorNoTimeoutTest::append)
                    actor(ToolGapLbqReactorNoTimeoutTest::runTasks)
                    actor(ToolGapLbqReactorNoTimeoutTest::append)
                    actor(ToolGapLbqReactorNoTimeoutTest::append)
                }
                parallel {
                    thread { actor(ToolGapLbqReactorNoTimeoutTest::append); actor(ToolGapLbqReactorNoTimeoutTest::append) }
                    thread { actor(ToolGapLbqReactorNoTimeoutTest::completeInsert); actor(ToolGapLbqReactorNoTimeoutTest::runTasks) }
                }
                post { actor(ToolGapLbqReactorNoTimeoutTest::runTasks) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

class ToolGapLbqReactorDoFinallyTest {
    init { LbqReactorSupport.ensure() }
    private val f = LbqReactorFlusher(2)

    @Operation fun append() = f.append()
    @Operation fun runTasks() = f.runTasks()
    @Operation fun completeInsert() = f.completeInsert()
    @Validate fun invariants() = f.verify()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            minimizeFailedScenario = false
            addCustomScenario {
                initial {
                    actor(ToolGapLbqReactorDoFinallyTest::append)
                    actor(ToolGapLbqReactorDoFinallyTest::runTasks)
                    actor(ToolGapLbqReactorDoFinallyTest::append)
                    actor(ToolGapLbqReactorDoFinallyTest::append)
                }
                parallel {
                    thread { actor(ToolGapLbqReactorDoFinallyTest::append); actor(ToolGapLbqReactorDoFinallyTest::append) }
                    thread { actor(ToolGapLbqReactorDoFinallyTest::completeInsert); actor(ToolGapLbqReactorDoFinallyTest::runTasks) }
                }
                post { actor(ToolGapLbqReactorDoFinallyTest::runTasks) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
