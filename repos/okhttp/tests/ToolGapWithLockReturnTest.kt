// Verifier's reduction of tool gap G2 (RESULT.md): Lincheck's retransformation fails bytecode verification for
// TaskRunner.activeQueues, TaskQueue.schedule and RealConnectionPool.closeConnections ("Bad local variable type ... aload_3").
// The three methods share one shape: a non-local `return` out of the inline `Lockable.withLock` (`= synchronized(this, action)`,
// Lockable.kt:66-69) after a method call in the block: TaskRunner.kt:268-270, TaskQueue.kt:64-68, RealConnectionPool.kt:255-257.
// Observed (sc() and scRefined(), out/verify-logs/ToolGapWithLockReturnTest.*.log): R1, R3, R4 fail like okhttp's methods;
// V1-V5, R2 (`synchronized` itself), R5 (no non-local return), R6 (inline try/finally), R7 (plain inline) verify.
// Each V class holds one never-called method and a companion field that the explored block touches; scRefined() captures one
// instance of every R class. sc() also captures a ConnectionPool built before the run (RealConnectionPool, TaskQueue, TaskRunner).
// Run with HUNT_JVM_ARGS="-Xlog:exceptions=info": every class that fails verification shows up as a
// "VerifyError ... Location: <Class>.<method>" entry in the log (the same method as repos/magisk/tests/ToolGapVerifyErrorMinTest.kt).
@file:OptIn(OkHttpInternalApi::class)

import okhttp3.ConnectionPool
import okhttp3.internal.OkHttpInternalApi
import okhttp3.internal.concurrent.Lockable
import okhttp3.internal.concurrent.withLock
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

object TfCounter {
    @JvmField var n = 0
}

inline fun <T> tryFinally(block: () -> T): T {
    try {
        return block()
    } finally {
        TfCounter.n++
    }
}

/** V1: non-local return out of Kotlin's inline `synchronized`. */
class VeSyncReturn {
    private val lock = Any()
    private var n = 0
    fun f(): Int {
        synchronized(lock) {
            if (n > 0) return n
        }
        return 0
    }
    companion object { private var shared = 0; fun put(v: Int) { shared = v }; fun take(): Int = shared }
}

/** V2: the same `synchronized` block without the non-local return. */
class VeSyncNoReturn {
    private val lock = Any()
    private var n = 0
    fun f(): Int {
        synchronized(lock) { n++ }
        return n
    }
    companion object { private var shared = 0; fun put(v: Int) { shared = v }; fun take(): Int = shared }
}

/** V3: okhttp's `Lockable.withLock` with a non-local return, the shape of TaskRunner.activeQueues. */
class VeWithLockReturn : Lockable {
    private val list = ArrayList<Int>()
    fun f(): Int {
        withLock {
            return list.size
        }
    }
    companion object { private var shared = 0; fun put(v: Int) { shared = v }; fun take(): Int = shared }
}

/** V4: `withLock` with a labelled (local) return, the shape of RealConnectionPool.kt:165-171. */
class VeWithLockLabeled : Lockable {
    private var n = 0
    fun f(): Int = withLock {
        if (n > 0) return@withLock n
        0
    }
    companion object { private var shared = 0; fun put(v: Int) { shared = v }; fun take(): Int = shared }
}

/** V5: non-local return through an inline function with try/finally and no monitor. */
class VeTryFinallyReturn {
    private var n = 0
    fun f(): Int {
        tryFinally {
            if (n > 0) return n
        }
        return 0
    }
    companion object { private var shared = 0; fun put(v: Int) { shared = v }; fun take(): Int = shared }
}

fun touchVe(v: Int): Int {
    VeSyncReturn.put(v); VeSyncNoReturn.put(v); VeWithLockReturn.put(v); VeWithLockLabeled.put(v); VeTryFinallyReturn.put(v)
    return VeSyncReturn.take() + VeSyncNoReturn.take() + VeWithLockReturn.take() + VeWithLockLabeled.take() +
        VeTryFinallyReturn.take()
}

// Refinement (second run): V1-V5 verify, so the trigger needs more than a non-local return out of `synchronized`.
// The three failing okhttp methods call a method inside the block before returning out of it. R1-R7 vary that call.
inline fun <T> plainInline(block: () -> T): T = block()

/** R1: the shape of TaskRunner.activeQueues: `withLock { return a + b }` (a call to CollectionsKt.plus). */
class RwWithLockReturnPlus : Lockable {
    private val list = ArrayList<Int>()
    fun f(): List<Int> {
        withLock {
            return list + list
        }
    }
}

/** R2: the same with Kotlin's `synchronized`. */
class RwSyncReturnPlus {
    private val lock = Any()
    private val list = ArrayList<Int>()
    fun f(): List<Int> {
        synchronized(lock) {
            return list + list
        }
    }
}

/** R3: `withLock { return helper() }`, a call to a method of the class. */
class RwWithLockReturnCall : Lockable {
    private var n = 0
    fun helper(): Int = n
    fun f(): Int {
        withLock {
            return helper()
        }
    }
}

/** R4: the shape of RealConnectionPool.kt:255-257: a call, then a conditional non-local return. */
class RwWithLockCallThenReturn : Lockable {
    private var n = 0
    fun helper(): Int = n
    fun f(): Int {
        withLock {
            if (helper() > 0) return 1
            n++
        }
        return 0
    }
}

/** R5: control: the call of R1 without the non-local return. */
class RwWithLockPlusNoReturn : Lockable {
    private val list = ArrayList<Int>()
    fun f(): List<Int> = withLock { list + list }
}

/** R6: a call and a non-local return through an inline try/finally, no monitor. */
class RwTryFinallyReturnCall {
    private var n = 0
    fun helper(): Int = n
    fun f(): Int {
        tryFinally {
            return helper()
        }
    }
}

/** R7: a call and a non-local return through a plain inline function (no try/finally, no monitor). */
class RwPlainInlineReturnCall {
    private var n = 0
    fun helper(): Int = n
    fun f(): Int {
        plainInline {
            return helper()
        }
    }
}

class ToolGapWithLockReturnTest {
    @Test fun sc() {
        val pool = ConnectionPool()
        val e = explore(Model.SC, invocations = 10) { touchVe(1) + pool.idleConnectionCount() }
        println("sc: $e")
        check(e.failure == null && e.exceptions.isEmpty() && e.distinctValues == setOf(5)) { "sc: $e" }
    }

    /** The block captures one instance of every R class, so that Lincheck retransforms all of them before the run. */
    @Test fun scRefined() {
        val objs: List<Any> = listOf(
            RwWithLockReturnPlus(), RwSyncReturnPlus(), RwWithLockReturnCall(), RwWithLockCallThenReturn(),
            RwWithLockPlusNoReturn(), RwTryFinallyReturnCall(), RwPlainInlineReturnCall(),
        )
        val e = explore(Model.SC, invocations = 10) { objs.size }
        println("scRefined: $e")
        check(e.failure == null && e.exceptions.isEmpty() && e.distinctValues == setOf(7)) { "scRefined: $e" }
    }

    companion object {
        init {
            check(touchVe(0) == 0) // loads every class before the checker runs
        }
    }
}
