// cats-effect 3.7.1 — the way cats.effect.IODeferred (the Deferred[IO, A] behind IO.deferred) drives
// CallbackStack, with three parties at once: a getter that is cancelled, a getter that arrives, and the
// completer. IODeferred itself is a set of IO values and needs a runtime to run, so its three code paths are
// written out here over the real CallbackStack; an AtomicBoolean stands for `cell` (completed or not):
//
//   get, registration   (IODeferred.scala:26, 39-45)  handle = callbacks.push(cb); re-check cell;
//                                                      if already complete: clear() and return the value
//   clear()             (IODeferred.scala:28-37)       callbacks.clearHandle(handle); count; on powers of two
//                                                      clearCounter.addAndGet(-callbacks.pack(clearCount))
//   complete            (IODeferred.scala:62-69)       if (cell.compareAndSet(initial, value)) callbacks(Right(a))
//
// Deferred: "`complete(a)` on an empty `Deferred` will set it to `a`, notify any and all readers currently
// blocked on a call to `get`, and return true", and "`get` on a completed `Deferred` will always immediately
// return its content": the arriving getter must get the value, either directly (it saw the completed cell) or
// through its callback. The callback of the cancelled getter may or may not be invoked.
package cats.effect

import cehunt.Problems
import cehunt.guardedThread
import cehunt.litmus
import cehunt.stress
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** IODeferred's clear(): [clearHandle] and [pack] are the calls on the CallbackStack. */
inline fun deferredClear(clearCounter: AtomicInteger, clearHandle: () -> Boolean, pack: (Int) -> Int) {
    val removed = clearHandle()
    if (!removed) {
        val clearCount = clearCounter.incrementAndGet()
        if ((clearCount and (clearCount - 1)) == 0) {
            clearCounter.addAndGet(-pack(clearCount))
        }
    }
}

fun getCancelComplete(): String {
    val error = AtomicReference<String?>()
    val stack = CallbackStack<Any?>(null)
    val completed = AtomicBoolean(false)
    val clearCounter = AtomicInteger()
    val cbA = CountingCallback()
    val cbB = CountingCallback()
    val handleA = stack.push(cbA) // the first getter is already suspended in get
    var directB = false
    val canceller = guardedThread(error) {
        deferredClear(clearCounter, { stack.clearHandle(handleA) }, { stack.pack(it) })
    }
    val getter = guardedThread(error) {
        val handleB = stack.push(cbB)
        if (completed.get()) {
            deferredClear(clearCounter, { stack.clearHandle(handleB) }, { stack.pack(it) })
            directB = true
        }
    }
    val completer = guardedThread(error) {
        if (completed.compareAndSet(false, true)) {
            stack.apply("value")
        }
    }
    canceller.join(); getter.join(); completer.join()
    val err = error.get()
    return if (err != null) "ERROR $err" else "directB=$directB cbB=${cbB.calls.get()} cbA=${cbA.calls.get()}"
}

fun getCancelCompleteAllowed(o: String): Boolean =
    o == "directB=true cbB=0 cbA=0" || o == "directB=true cbB=0 cbA=1" ||
        o == "directB=true cbB=1 cbA=0" || o == "directB=true cbB=1 cbA=1" ||
        o == "directB=false cbB=1 cbA=0" || o == "directB=false cbB=1 cbA=1"

class IODeferredProtocolLitmusTest {
    private fun verify(model: Model) {
        val problems = Problems()
        litmus("getCancelComplete", model, problems, 20_000, { getCancelComplete() }, { getCancelCompleteAllowed(it) })
        problems.failIfAny()
    }

    @Test fun sc() = verify(Model.SC)

    @Test fun jmm() = verify(Model.JMM)

    /** Real threads, no model checker. */
    @Test fun classic() {
        val problems = Problems()
        stress("getCancelComplete", problems, 2_000, { getCancelComplete() }, { getCancelCompleteAllowed(it) })
        problems.failIfAny()
    }
}
