// kotlin-stdlib 2.5.0 — kotlin.coroutines.SafeContinuation (SafeContinuationJvm.kt), the continuation that
// suspendCoroutine { } hands to the callback. Its state is one volatile field `result`, moved by CAS
// (an AtomicReferenceFieldUpdater): UNDECIDED -> value (resume came first) or UNDECIDED -> COROUTINE_SUSPENDED
// (getOrThrow came first) -> RESUMED (resume then calls the delegate). A second resume throws
// IllegalStateException("Already resumed").
//
// The class is in `kotlin.coroutines`, the only stdlib package (with collections, ranges, random) that Lincheck
// instruments, so the shipped bytecode is analysed. It is internal (@PublishedApi): the test reaches it through
// an error suppression; its constructor and getOrThrow() are public in the bytecode.
//
// Contract (what suspendCoroutine relies on): getOrThrow() is called once, by the suspending coroutine itself
// (SafeContinuationJvm.kt:49-61, nonParallelGroup "suspender"); resumeWith() may come from any thread, before or
// after it; exactly one resume wins, a later one throws; the value reaches the coroutine exactly once, either as
// the return value of getOrThrow() or through delegate.resumeWith(). The delegate is notified after the CAS that
// linearizes resume(), so it is read only in the post part.
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.SafeContinuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation

/** The coroutine's own continuation: records how often, and with what, it was resumed. */
class RecordingContinuation : Continuation<Int> {
    override val context: CoroutineContext get() = EmptyCoroutineContext
    var calls = 0
    var received = "none"

    override fun resumeWith(result: Result<Int>) {
        calls++
        received = result.getOrNull()?.toString() ?: "failure"
    }
}

class SafeContinuationTest : ThreeCheckers() {
    private val delegate = RecordingContinuation()
    private val cont = SafeContinuation(delegate)

    @Operation
    fun resume(v: Int): String = try {
        cont.resumeWith(Result.success(v))
        "ok"
    } catch (e: IllegalStateException) {
        "already resumed"
    }

    @Operation(nonParallelGroup = "suspender")
    fun getOrThrow(): String {
        val r = cont.getOrThrow()
        return if (r === COROUTINE_SUSPENDED) "suspended" else r.toString()
    }

    /** Post part only: how the delegate was resumed. */
    @Operation
    fun delegateSaw(): String = "${delegate.calls}:${delegate.received}"

    override fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            // The coroutine suspends while the callback resumes it.
            addCustomScenario {
                parallel {
                    thread { actor(SafeContinuationTest::getOrThrow) }
                    thread { actor(SafeContinuationTest::resume, 2) }
                }
                post { actor(SafeContinuationTest::delegateSaw) }
            }
            // The callback resumes twice: the second resume must throw, whatever the coroutine saw.
            addCustomScenario {
                parallel {
                    thread { actor(SafeContinuationTest::getOrThrow) }
                    thread { actor(SafeContinuationTest::resume, 2); actor(SafeContinuationTest::resume, 3) }
                }
                post { actor(SafeContinuationTest::delegateSaw) }
            }
            // Two callbacks race before the coroutine looks: one wins, its value is the result.
            addCustomScenario {
                parallel {
                    thread { actor(SafeContinuationTest::resume, 2) }
                    thread { actor(SafeContinuationTest::resume, 3) }
                }
                post { actor(SafeContinuationTest::getOrThrow); actor(SafeContinuationTest::delegateSaw) }
            }
            // Two callbacks race with the suspending coroutine.
            addCustomScenario {
                parallel {
                    thread { actor(SafeContinuationTest::getOrThrow) }
                    thread { actor(SafeContinuationTest::resume, 2) }
                    thread { actor(SafeContinuationTest::resume, 3) }
                }
                post { actor(SafeContinuationTest::delegateSaw) }
            }
        }
    }
}
