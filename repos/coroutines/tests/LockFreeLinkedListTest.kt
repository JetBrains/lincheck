// kotlinx.coroutines 1.11.0 — kotlinx.coroutines.internal.LockFreeLinkedListHead / LockFreeLinkedListNode:
// the list of completion handlers of a Job ("linearize all operations (both insert and remove) on the update
// of the next pointer", LockFreeLinkedList.kt:15-17). A node's _prev and _next are initialized with lazySet
// before the CAS that links it (LockFreeLinkedList.kt:63-64, 126-128), and the cached Removed marker is stored
// with lazySet too (LockFreeLinkedList.kt:36).
// The list is tested directly and through its only user, the handler list of a Job (JobSupport.kt:461-570).
@file:OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)

import kotlinx.coroutines.Job
import kotlinx.coroutines.internal.LockFreeLinkedListHead
import kotlinx.coroutines.internal.LockFreeLinkedListNode
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.checkOrFail
import org.jetbrains.lincheck.jmmhunt.model
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

private class LfNode(@JvmField val value: Int) : LockFreeLinkedListNode()

/** The single permission bit of this test; JobSupport uses three of them (JobSupport.kt:1414-1415). */
private const val LF_PERMISSION = 1

/**
 * Two threads register a completion handler while a third completes the job.
 * "Registers handler that is synchronously invoked once on completion of this job. When the job is already
 * complete, then the handler is immediately invoked" (Job.invokeOnCompletion): each handler runs exactly once.
 */
private fun jobTwoHandlersVsComplete(): () -> String = {
    val job = Job()
    val calls1 = AtomicInteger(0)
    val calls2 = AtomicInteger(0)
    val completed = AtomicInteger(-1)
    val failures = AtomicInteger(0)
    val registrar1 = kotlin.concurrent.thread {
        try {
            job.invokeOnCompletion { calls1.incrementAndGet() }
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    val registrar2 = kotlin.concurrent.thread {
        try {
            job.invokeOnCompletion { calls2.incrementAndGet() }
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    val completer = kotlin.concurrent.thread {
        try {
            completed.set(if (job.complete()) 1 else 0)
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    registrar1.join()
    registrar2.join()
    completer.join()
    val outcome = "calls=${calls1.get()}${calls2.get()} completed=${completed.get()} failures=${failures.get()}"
    if (outcome != "calls=11 completed=1 failures=0") throw IllegalStateException("forbidden outcome: $outcome")
    outcome
}

/**
 * One handler is disposed while a second one is registered and the job completes.
 * The second handler runs exactly once, the disposed one at most once.
 */
private fun jobDisposeVsRegisterVsComplete(): () -> String = {
    val job = Job()
    val calls1 = AtomicInteger(0)
    val calls2 = AtomicInteger(0)
    val completed = AtomicInteger(-1)
    val failures = AtomicInteger(0)
    val handle1 = job.invokeOnCompletion { calls1.incrementAndGet() } // this thread, before the race
    val disposer = kotlin.concurrent.thread {
        try {
            handle1.dispose()
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    val registrar = kotlin.concurrent.thread {
        try {
            job.invokeOnCompletion { calls2.incrementAndGet() }
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    val completer = kotlin.concurrent.thread {
        try {
            completed.set(if (job.complete()) 1 else 0)
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    disposer.join()
    registrar.join()
    completer.join()
    val outcome =
        "calls1=${calls1.get()} calls2=${calls2.get()} completed=${completed.get()} failures=${failures.get()}"
    if (calls2.get() != 1 || calls1.get() > 1 || completed.get() != 1 || failures.get() != 0) {
        throw IllegalStateException("forbidden outcome: $outcome")
    }
    outcome
}

@Param(name = "value", gen = IntGen::class, conf = "1:4")
class LockFreeLinkedListTest {
    private val list = LockFreeLinkedListHead()

    /** "Adds last item to this list. Returns `false` if the list is closed." (LockFreeLinkedList.kt:78-81) */
    @Operation
    fun add(@Param(name = "value") v: Int): Boolean = list.addLast(LfNode(v), LF_PERMISSION)

    /** Removes the first node that holds [v]: finds it by following nextNode, then calls remove() on it. */
    @Operation
    fun remove(@Param(name = "value") v: Int): Boolean {
        while (true) {
            var found: LfNode? = null
            var cur: LockFreeLinkedListNode = list.nextNode
            while (cur !== list) {
                if (cur is LfNode && cur.value == v && !cur.isRemoved) {
                    found = cur
                    break
                }
                cur = cur.nextNode
            }
            if (found == null) return false
            if (found.remove()) return true
        }
    }

    /** "Closes the list for anything that requests the permission" (LockFreeLinkedList.common.kt:12-15). */
    @Operation
    fun close() {
        list.close(LF_PERMISSION)
    }

    /** The values in list order. Used only in the post part: a traversal is not a linearizable snapshot. */
    @Operation
    fun snapshot(): String {
        val sb = StringBuilder()
        var cur: LockFreeLinkedListNode = list.nextNode
        while (cur !== list) {
            if (cur is LfNode && !cur.isRemoved) sb.append(cur.value).append(' ')
            cur = cur.nextNode
        }
        return sb.toString()
    }

    // Custom scenarios only, each observing the final list after the parallel part.
    private fun options(invocations: Int): LincheckSettings = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = invocations
        }
    }
        // Concurrent adds at the tail.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(LockFreeLinkedListTest::add, 1); actor(LockFreeLinkedListTest::add, 2) }
                        thread { actor(LockFreeLinkedListTest::add, 3); actor(LockFreeLinkedListTest::add, 4) }
                    }
                    post { actor(LockFreeLinkedListTest::snapshot) }
                }
            }
        }
        // The last node is removed while another thread adds behind it, and vice versa.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(LockFreeLinkedListTest::add, 1) }
                    parallel {
                        thread { actor(LockFreeLinkedListTest::remove, 1); actor(LockFreeLinkedListTest::add, 2) }
                        thread { actor(LockFreeLinkedListTest::add, 3); actor(LockFreeLinkedListTest::remove, 3) }
                    }
                    post { actor(LockFreeLinkedListTest::snapshot) }
                }
            }
        }
        // A node is removed by another thread while it is being added (finishAdd, LockFreeLinkedList.kt:190-200).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(LockFreeLinkedListTest::add, 1) }
                        thread { actor(LockFreeLinkedListTest::remove, 1) }
                        thread { actor(LockFreeLinkedListTest::add, 2) }
                    }
                    post {
                        actor(LockFreeLinkedListTest::snapshot)
                        actor(LockFreeLinkedListTest::add, 3)
                        actor(LockFreeLinkedListTest::snapshot)
                    }
                }
            }
        }
        // Two neighbours are removed while a node is added behind them (correctPrev, LockFreeLinkedList.kt:212-249).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(LockFreeLinkedListTest::add, 1)
                        actor(LockFreeLinkedListTest::add, 2)
                        actor(LockFreeLinkedListTest::add, 3)
                    }
                    parallel {
                        thread { actor(LockFreeLinkedListTest::remove, 2) }
                        thread { actor(LockFreeLinkedListTest::remove, 3) }
                        thread { actor(LockFreeLinkedListTest::add, 4) }
                    }
                    post { actor(LockFreeLinkedListTest::snapshot) }
                }
            }
        }
        // Both nodes are removed while each remover adds a new one.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(LockFreeLinkedListTest::add, 1); actor(LockFreeLinkedListTest::add, 2) }
                    parallel {
                        thread { actor(LockFreeLinkedListTest::remove, 2); actor(LockFreeLinkedListTest::add, 3) }
                        thread { actor(LockFreeLinkedListTest::remove, 1); actor(LockFreeLinkedListTest::add, 4) }
                    }
                    post { actor(LockFreeLinkedListTest::snapshot) }
                }
            }
        }
        // close() against adds: an add that returned true is in the list, one that returned false is not.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(LockFreeLinkedListTest::add, 1) }
                    parallel {
                        thread { actor(LockFreeLinkedListTest::close); actor(LockFreeLinkedListTest::add, 2) }
                        thread { actor(LockFreeLinkedListTest::add, 3); actor(LockFreeLinkedListTest::add, 4) }
                    }
                    post { actor(LockFreeLinkedListTest::snapshot) }
                }
            }
        }
        // close() against removes and an add, as when a Job completes while handlers are disposed and installed.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(LockFreeLinkedListTest::add, 1); actor(LockFreeLinkedListTest::add, 2) }
                    parallel {
                        thread { actor(LockFreeLinkedListTest::remove, 1); actor(LockFreeLinkedListTest::remove, 2) }
                        thread { actor(LockFreeLinkedListTest::close) }
                        thread { actor(LockFreeLinkedListTest::add, 3) }
                    }
                    post { actor(LockFreeLinkedListTest::snapshot) }
                }
            }
        }

    private fun warmUp() {
        val t = LockFreeLinkedListTest()
        println(
            "HUNT_WARMUP add=${t.add(1)} add=${t.add(2)} remove=${t.remove(1)} remove=${t.remove(1)} " +
                "snapshot='${t.snapshot()}' close=${t.close()} add=${t.add(3)} snapshot='${t.snapshot()}'"
        )
    }

    private fun checkAll(model: Model) {
        printCoroutinesJar()
        warmUp()
        val budget = HuntBudget(140_000)
        val parts = HuntParts("LockFreeLinkedListTest.$model")
        parts.part("linearizability of add, remove, close with a final snapshot") {
            huntLincheck("LockFreeLinkedList add, remove, close", 1000, budget.slice(70_000)) { invocations ->
                options(invocations).model(model).checkOrFail(this::class.java)
            }
        }
        parts.part("litmus: two Job handlers vs complete") {
            huntLitmus(
                "Job: two invokeOnCompletion vs complete", model, 2_000,
                jobTwoHandlersVsComplete(), budget.slice(35_000)
            )
        }
        parts.part("litmus: Job handler dispose vs register vs complete") {
            huntLitmus(
                "Job: dispose vs invokeOnCompletion vs complete", model, 2_000,
                jobDisposeVsRegisterVsComplete(), budget.slice(35_000)
            )
        }
        parts.finish()
    }

    /** The mature checker for the linearizability part; the litmus blocks only run on real threads here. */
    @Test fun classic() {
        printCoroutinesJar()
        warmUp()
        huntStress("Job: two invokeOnCompletion vs complete", 2_000, jobTwoHandlersVsComplete())
        huntStress("Job: dispose vs invokeOnCompletion vs complete", 2_000, jobDisposeVsRegisterVsComplete())
        Lincheck.runConcurrentTest(options(3000), this::class.java)
    }

    @Test fun sc() = checkAll(Model.SC)

    @Test fun jmm() = checkAll(Model.JMM)
}
