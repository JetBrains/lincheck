// kotlinx.coroutines 1.11.0 — kotlinx.coroutines.scheduling.WorkQueue, the per-worker task queue of the default
// dispatcher: "has only one producer (worker owning this queue) and any amount of consumers" (WorkQueue.kt:25-26).
// addLast() publishes a task with buffer.lazySet(..) followed by producerIndex.incrementAndGet() (WorkQueue.kt:104-105).
//
// WorkQueue and Task are `internal`: they are public in the bytecode and reached with the error suppression below.
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.checkOrFail
import org.jetbrains.lincheck.jmmhunt.model
import org.junit.Test
import java.util.concurrent.atomic.AtomicIntegerArray
import kotlin.jvm.internal.Ref

private const val WQ_STEAL_ANY = 3 // STEAL_ANY, WorkQueue.kt:16
private const val WQ_STEAL_BLOCKING_ONLY = 1 // STEAL_BLOCKING_ONLY, WorkQueue.kt:18
private const val WQ_TASK_STOLEN = -1L // TASK_STOLEN, WorkQueue.kt:12

/**
 * A scheduler task with an identity.
 * Its submission time lies far in the past, so the task in the "last scheduled" slot is always old enough
 * to be stolen (WorkQueue.kt:201-205), whatever the scheduler clock returns.
 */
private class WqTask(@JvmField val id: Int, blocking: Boolean) :
    kotlinx.coroutines.scheduling.Task(-1_000_000_000_000L, blocking) {
    override fun run() {}
}

/**
 * The owner adds three tasks through the "last scheduled" slot (WorkQueue.kt:79-83) and polls once,
 * a second thread steals twice, and the rest is drained after both threads are done.
 * Every task must be handed out exactly once.
 */
private fun workQueueExactlyOnce(stealMode: Int): () -> String = {
    val q = kotlinx.coroutines.scheduling.WorkQueue()
    val handedOut = AtomicIntegerArray(4)
    val owner = kotlin.concurrent.thread {
        q.add(WqTask(1, true), false)
        q.add(WqTask(2, false), false)
        val polled = q.poll()
        if (polled != null) handedOut.incrementAndGet((polled as WqTask).id)
        q.add(WqTask(3, true), false)
    }
    val stealer = kotlin.concurrent.thread {
        repeat(2) {
            val ref = Ref.ObjectRef<kotlinx.coroutines.scheduling.Task?>()
            if (q.trySteal(stealMode, ref) == WQ_TASK_STOLEN) handedOut.incrementAndGet((ref.element as WqTask).id)
        }
    }
    owner.join()
    stealer.join()
    while (true) {
        val rest = q.poll() ?: break
        handedOut.incrementAndGet((rest as WqTask).id)
    }
    val outcome = "" + handedOut.get(1) + handedOut.get(2) + handedOut.get(3)
    if (outcome != "111") throw IllegalStateException("task lost or handed out twice: $outcome")
    outcome
}

/**
 * Linearizability of the FIFO part of the queue: fair adds go straight to the buffer (WorkQueue.kt:80),
 * the owner polls, anybody steals. Unfair adds are left to the litmus above: they move the previous task
 * from the "last scheduled" slot to the buffer in two steps, which the class documents as "semi-FIFO order".
 */
@Param(name = "id", gen = IntGen::class, conf = "1:3")
class WorkQueueTest {
    private val q = kotlinx.coroutines.scheduling.WorkQueue()

    @Operation(nonParallelGroup = "owner")
    fun addFair(@Param(name = "id") id: Int): Boolean = q.add(WqTask(id, false), true) == null

    @Operation(nonParallelGroup = "owner")
    fun poll(): Int? = (q.poll() as WqTask?)?.id

    @Operation
    fun steal(): Int? {
        val ref = Ref.ObjectRef<kotlinx.coroutines.scheduling.Task?>()
        return if (q.trySteal(WQ_STEAL_ANY, ref) == WQ_TASK_STOLEN) (ref.element as WqTask).id else null
    }

    private fun options(invocations: Int): LincheckSettings = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = invocations
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }
        // The owner polls and adds while a stealer takes two tasks.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(WorkQueueTest::addFair, 1); actor(WorkQueueTest::addFair, 2) }
                    parallel {
                        thread { actor(WorkQueueTest::poll); actor(WorkQueueTest::addFair, 3); actor(WorkQueueTest::poll) }
                        thread { actor(WorkQueueTest::steal); actor(WorkQueueTest::steal) }
                    }
                    post { actor(WorkQueueTest::poll) }
                }
            }
        }
        // Two stealers and the owner compete for two tasks, one of which is being added.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(WorkQueueTest::addFair, 1) }
                    parallel {
                        thread { actor(WorkQueueTest::addFair, 2); actor(WorkQueueTest::poll) }
                        thread { actor(WorkQueueTest::steal) }
                        thread { actor(WorkQueueTest::steal) }
                    }
                    post { actor(WorkQueueTest::poll) }
                }
            }
        }

    private fun warmUp() {
        val t = WorkQueueTest()
        println("HUNT_WARMUP addFair=${t.addFair(1)} steal=${t.steal()} poll=${t.poll()}")
    }

    private fun checkAll(model: Model) {
        printCoroutinesJar()
        warmUp()
        val budget = HuntBudget(140_000)
        val parts = HuntParts("WorkQueueTest.$model")
        parts.part("linearizability of fair add, poll, steal") {
            huntLincheck("WorkQueue fair add, poll, steal", 1000, budget.slice(70_000)) { invocations ->
                options(invocations).model(model).checkOrFail(this::class.java)
            }
        }
        parts.part("exactly-once litmus, STEAL_ANY") {
            huntLitmus(
                "WorkQueue exactly-once (STEAL_ANY)", model, 4_000,
                workQueueExactlyOnce(WQ_STEAL_ANY), budget.slice(35_000)
            )
        }
        parts.part("exactly-once litmus, STEAL_BLOCKING_ONLY") {
            huntLitmus(
                "WorkQueue exactly-once (STEAL_BLOCKING_ONLY)", model, 4_000,
                workQueueExactlyOnce(WQ_STEAL_BLOCKING_ONLY), budget.slice(35_000)
            )
        }
        parts.finish()
    }

    /** The mature checker for the linearizability part; the litmus blocks only run on real threads here. */
    @Test fun classic() {
        printCoroutinesJar()
        warmUp()
        huntStress("WorkQueue exactly-once (STEAL_ANY)", 2_000, workQueueExactlyOnce(WQ_STEAL_ANY))
        huntStress("WorkQueue exactly-once (STEAL_BLOCKING_ONLY)", 2_000, workQueueExactlyOnce(WQ_STEAL_BLOCKING_ONLY))
        Lincheck.runConcurrentTest(options(1000), this::class.java)
    }

    @Test fun sc() = checkAll(Model.SC)

    @Test fun jmm() = checkAll(Model.JMM)
}
