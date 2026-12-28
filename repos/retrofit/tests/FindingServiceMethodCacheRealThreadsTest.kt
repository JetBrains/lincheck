// Verifier's test. Retrofit 3.0.0 — Retrofit.loadServiceMethod with real threads, no Lincheck: the race of F1
// without any checker. A call adapter factory holds thread 1's first parse until thread 2 is BLOCKED on thread 1's
// lock inside loadServiceMethod (Retrofit.java:254), then makes it fail. Thread 1 calls again at once; its second
// parse waits until thread 2 has finished or is blocked again, so its new lock stays in the map meanwhile. Whether
// thread 2 wakes before or after thread 1 has put the new lock is left to the JVM. Two variants: the parse fails
// every time (F1's case: every call must end with IllegalArgumentException), or only the first time (thread 2 must
// get the model). The test fails when thread 2 gets a ClassCastException.
package retrofit2

import org.junit.Test
import java.lang.reflect.Type
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class FindingServiceMethodCacheRealThreadsTest {
    private class Round(val t1First: String, val t1Second: String, val t2: String, val cce: ClassCastException?)

    private class GatedFactory(private val failAlways: Boolean) : CallAdapter.Factory() {
        val inFirstParse = CountDownLatch(1)
        val releaseFirstParse = CountDownLatch(1)
        val t1 = AtomicReference<Thread>()
        val t2 = AtomicReference<Thread>()
        private val calls = AtomicInteger()

        override fun get(returnType: Type, annotations: Array<Annotation>, retrofit: Retrofit): CallAdapter<*, *>? {
            if (calls.incrementAndGet() == 1) {
                inFirstParse.countDown()
                check(releaseFirstParse.await(10, TimeUnit.SECONDS)) { "first parse never released" }
                throw IllegalStateException("parse failure")
            }
            if (Thread.currentThread() === t1.get()) {
                // Keep thread 1's new lock in the map until thread 2 has decided.
                awaitDoneOrBlocked(t2.get())
            }
            if (failAlways) throw IllegalStateException("parse failure")
            return null
        }
    }

    private fun load(retrofit: Retrofit): Pair<String, ClassCastException?> = try {
        retrofit.loadServiceMethod(TestService::class.java, Fixture.good)
        "model" to null
    } catch (e: IllegalArgumentException) {
        "IllegalArgumentException" to null
    } catch (e: ClassCastException) {
        "ClassCastException" to e
    }

    private fun round(failAlways: Boolean): Round {
        val factory = GatedFactory(failAlways)
        val retrofit = Fixture.base.newBuilder().addCallAdapterFactory(factory).build()
        val first = AtomicReference<String>()
        val second = AtomicReference<String>()
        val r2 = AtomicReference<Pair<String, ClassCastException?>>()
        val t1 = Thread {
            first.set(load(retrofit).first)
            second.set(load(retrofit).first) // retries at once, as F1's thread 1 does
        }
        val t2 = Thread { r2.set(load(retrofit)) }
        factory.t1.set(t1)
        factory.t2.set(t2)
        t1.start()
        check(factory.inFirstParse.await(10, TimeUnit.SECONDS)) { "thread 1 never started parsing" }
        t2.start()
        awaitBlockedInLoadServiceMethod(t2)
        factory.releaseFirstParse.countDown()
        t1.join(20_000)
        t2.join(20_000)
        check(!t1.isAlive && !t2.isAlive) { "a thread did not finish" }
        return Round(first.get(), second.get(), r2.get().first, r2.get().second)
    }

    private fun runVariant(name: String, failAlways: Boolean, rounds: Int): Pair<Int, ClassCastException?> {
        val histogram = sortedMapOf<String, Int>()
        var cce = 0
        var example: ClassCastException? = null
        repeat(rounds) {
            val r = round(failAlways)
            val key = "T1=[${r.t1First}, ${r.t1Second}] T2=${r.t2}"
            histogram[key] = (histogram[key] ?: 0) + 1
            if (r.cce != null) {
                cce++
                if (example == null) example = r.cce
            }
        }
        println("== $name: $rounds rounds")
        histogram.forEach { (k, v) -> println("  $v x $k") }
        return cce to example
    }

    @Test fun realThreads() {
        val rounds = 500
        val (alwaysCce, alwaysExample) = runVariant("parse fails every time (F1)", failAlways = true, rounds = rounds)
        val (onceCce, onceExample) = runVariant("parse fails only the first time", failAlways = false, rounds = rounds)
        val example = alwaysExample ?: onceExample
        if (example != null) {
            println("Example ClassCastException of thread 2: ${example.message}")
            example.stackTrace.filter { it.className.startsWith("retrofit2.Retrofit") }.take(3)
                .forEach { println("  at $it") }
        }
        check(alwaysCce == 0 && onceCce == 0) {
            "thread 2 got a ClassCastException in $alwaysCce / $rounds rounds (parse fails every time) and " +
                "$onceCce / $rounds rounds (parse fails once)"
        }
    }

    companion object {
        private fun isBlockedInLoadServiceMethod(t: Thread): Boolean =
            t.state == Thread.State.BLOCKED && t.stackTrace.firstOrNull()?.methodName == "loadServiceMethod"

        fun awaitBlockedInLoadServiceMethod(t: Thread) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!isBlockedInLoadServiceMethod(t)) {
                check(System.nanoTime() < deadline) { "thread 2 never blocked on the lock (state ${t.state})" }
                Thread.onSpinWait()
            }
        }

        fun awaitDoneOrBlocked(t: Thread) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (t.isAlive && !isBlockedInLoadServiceMethod(t)) {
                check(System.nanoTime() < deadline) { "thread 2 neither finished nor blocked (state ${t.state})" }
                Thread.onSpinWait()
            }
        }
    }
}
