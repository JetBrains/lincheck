// cats-effect 3.7.1 — cats.effect.CallbackStack, the listener stack behind IODeferred (Deferred[IO, A])
// and the join listeners of IOFiber. The head is an AtomicReference (the class extends it); the nodes'
// `callback` and `next` are plain fields: push() publishes a node with a CAS on the head, apply() walks the
// list with plain reads, tears it down and ends with head.lazySet(null), clearHandle() clears a callback
// with a plain write, and pack() relinks nodes with plain writes under a try-lock while apply() may be
// reading them ("Concurrent readers ie CallbackStack#apply may read a stale value for next").
//
// The class promises nothing in general; what its two users need is checked here:
//   - a callback that was pushed and not cleared is invoked by apply() exactly once, also when another
//     thread clears a different handle and packs at the same time;
//   - "push, then re-check the completion flag" against "set the flag, then apply()" never loses a callback.
// A cleared callback may still be invoked once (the async callbacks behind it are idempotent).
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

/** A callback that counts how often it is invoked. */
class CountingCallback : scala.runtime.AbstractFunction1<Any?, scala.runtime.BoxedUnit>() {
    @JvmField val calls = AtomicInteger()

    override fun apply(v1: Any?): scala.runtime.BoxedUnit {
        calls.incrementAndGet()
        return scala.runtime.BoxedUnit.UNIT
    }

    override fun toString(): String = "CountingCallback"
}

/** An atomic subclassed the way CallbackStack, TimerHeap and UnsafeUnbounded.Cell subclass theirs. */
class SubclassedAtomic : AtomicInteger() {
    // kotlin.Number declares these two as abstract; java.lang.Number's byteValue/shortValue do not count.
    override fun toByte(): Byte = get().toByte()
    override fun toShort(): Short = get().toShort()
}

/** Store buffering on two subclassed atomics: is an inherited set/lazySet/get modelled like the JDK class? */
fun subclassedAtomicProbe(lazy: Boolean): String {
    val x = SubclassedAtomic()
    val y = SubclassedAtomic()
    var r1 = -1
    var r2 = -1
    val t1 = kotlin.concurrent.thread {
        if (lazy) x.lazySet(1) else x.set(1)
        r1 = y.get()
    }
    val t2 = kotlin.concurrent.thread {
        y.set(1)
        r2 = x.get()
    }
    t1.join(); t2.join()
    return "r1=$r1 r2=$r2"
}

/**
 * The protocol of IODeferred (IODeferred.scala:24-45 and 62-69): `get` pushes its callback and then re-checks
 * the cell, `complete` sets the cell and then runs the callbacks. The AtomicBoolean stands for the cell.
 */
fun getVsComplete(): String {
    val error = AtomicReference<String?>()
    val stack = CallbackStack<Any?>(null)
    val completed = AtomicBoolean(false)
    val callback = CountingCallback()
    var direct = false
    val getter = guardedThread(error) {
        val handle = stack.push(callback)
        if (completed.get()) {
            stack.clearHandle(handle)
            direct = true
        }
    }
    val completer = guardedThread(error) {
        completed.set(true)
        stack.apply("value")
    }
    getter.join(); completer.join()
    val err = error.get()
    return if (err != null) "ERROR $err" else "direct=$direct callback=${callback.calls.get()}"
}

/**
 * Three listeners are registered; the completer runs apply() while a cancelled getter clears its handle and
 * packs (IODeferred.scala:28-37, the first clear packs with bound 1). [clearTop] chooses the handle that is
 * cleared: the top of the stack (packHead: CAS on the head) or the middle node (packTail: plain relinking).
 */
fun applyVsClearAndPack(clearTop: Boolean): String {
    val error = AtomicReference<String?>()
    val stack = CallbackStack<Any?>(null)
    val cb1 = CountingCallback()
    val cb2 = CountingCallback()
    val cb3 = CountingCallback()
    stack.push(cb1)
    val middle = stack.push(cb2)
    val top = stack.push(cb3)
    var invoked = false
    val canceller = guardedThread(error) {
        stack.clearHandle(if (clearTop) top else middle)
        stack.pack(1)
    }
    val completer = guardedThread(error) {
        invoked = stack.apply("value")
    }
    canceller.join(); completer.join()
    val err = error.get()
    return if (err != null) "ERROR $err"
    else "cb1=${cb1.calls.get()} cb2=${cb2.calls.get()} cb3=${cb3.calls.get()} invoked=$invoked"
}

/** A new getter pushes while a cancelled getter clears the top node and packs; the completer runs afterwards. */
fun pushVsClearAndPack(): String {
    val error = AtomicReference<String?>()
    val stack = CallbackStack<Any?>(null)
    val cb1 = CountingCallback()
    val cb2 = CountingCallback()
    val cb3 = CountingCallback()
    stack.push(cb1)
    val top = stack.push(cb2)
    val canceller = guardedThread(error) {
        stack.clearHandle(top)
        stack.pack(1)
    }
    val getter = guardedThread(error) {
        stack.push(cb3)
    }
    canceller.join(); getter.join()
    val invoked = stack.apply("value")
    val err = error.get()
    return if (err != null) "ERROR $err"
    else "cb1=${cb1.calls.get()} cb2=${cb2.calls.get()} cb3=${cb3.calls.get()} invoked=$invoked"
}

fun getVsCompleteAllowed(o: String): Boolean =
    o == "direct=false callback=1" || o == "direct=true callback=0" || o == "direct=true callback=1"

fun clearMiddleAllowed(o: String): Boolean =
    o == "cb1=1 cb2=0 cb3=1 invoked=true" || o == "cb1=1 cb2=1 cb3=1 invoked=true"

fun clearTopAllowed(o: String): Boolean =
    o == "cb1=1 cb2=1 cb3=0 invoked=true" || o == "cb1=1 cb2=1 cb3=1 invoked=true"

fun pushVsPackAllowed(o: String): Boolean = o == "cb1=1 cb2=0 cb3=1 invoked=true"

class CallbackStackLitmusTest {
    private val scOutcomes = setOf("r1=0 r2=1", "r1=1 r2=0", "r1=1 r2=1")

    /** If this fails, the results of this class (and of the other subclassed atomics) mean nothing: TOOL-GAP. */
    private fun probe(model: Model, problems: Problems) {
        val volatileSet = explore(model) { subclassedAtomicProbe(false) }
        val lazySet = explore(model) { subclassedAtomicProbe(true) }
        println("== subclassedAtomicProbe under $model: set -> ${volatileSet.distinctValues.sorted()}, lazySet -> ${lazySet.distinctValues.sorted()}")
        val expectedLazy = if (model == Model.JMM) scOutcomes + "r1=0 r2=0" else scOutcomes
        if (volatileSet.distinctValues != scOutcomes || lazySet.distinctValues != expectedLazy) {
            problems.add("TOOL-GAP probe under $model: inherited atomic methods are not modelled as expected")
        }
    }

    private fun verify(model: Model) {
        val problems = Problems()
        probe(model, problems)
        litmus("getVsComplete", model, problems, 20_000, { getVsComplete() }, { getVsCompleteAllowed(it) })
        litmus("applyVsClearAndPack(middle)", model, problems, 20_000, { applyVsClearAndPack(false) }, { clearMiddleAllowed(it) })
        litmus("applyVsClearAndPack(top)", model, problems, 20_000, { applyVsClearAndPack(true) }, { clearTopAllowed(it) })
        litmus("pushVsClearAndPack", model, problems, 20_000, { pushVsClearAndPack() }, { pushVsPackAllowed(it) })
        problems.failIfAny()
    }

    @Test fun sc() = verify(Model.SC)

    @Test fun jmm() = verify(Model.JMM)

    /** Real threads, no model checker. */
    @Test fun classic() {
        val problems = Problems()
        stress("getVsComplete", problems, 2_000, { getVsComplete() }, { getVsCompleteAllowed(it) })
        stress("applyVsClearAndPack(middle)", problems, 2_000, { applyVsClearAndPack(false) }, { clearMiddleAllowed(it) })
        stress("applyVsClearAndPack(top)", problems, 2_000, { applyVsClearAndPack(true) }, { clearTopAllowed(it) })
        stress("pushVsClearAndPack", problems, 2_000, { pushVsClearAndPack() }, { pushVsPackAllowed(it) })
        problems.failIfAny()
    }
}
