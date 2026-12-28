// Netty 4.2.21.Final — io.netty.util.Recycler in its shared (non-thread-local) mode, guarded handles.
// Contract (constructor Javadoc of Recycler(int maxCapacity, boolean unguarded)): "This is creating a shareable
// Recycler which get() can be called concurrently from different Threads. Usually Recyclers uses some form of
// thread-local storage, but this constructor is disabling it and using a single pool of instances instead".
// The pool is a shaded JCTools MpmcArrayQueue used through relaxedOffer/relaxedPoll; a DefaultHandle moves
// between CLAIMED and AVAILABLE with getAndSet (recycle), a volatile read plus lazySet (unguardedRecycle),
// and lazySet (claim, on get()); the pooled object is kept in a plain field of the handle.
//
// A pool promises no particular object identity, so every operation has a constant sequential result and the
// test checks safety: an object is never handed to two holders at once, and recycling an object that its
// holder owns never throws ("Object has been recycled already", "object does not belong to handle").
// Objects travel between threads only through an AtomicReference, i.e. they are safely published.
// The thread-local default mode is left out: it pools only on FastThreadLocalThreads.
import io.netty.util.Recycler
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class RecyclerSharedTest {
    companion object { init { NettyWarmUp.touch() } }

    private val recycler = object : Recycler<PooledObject>(4, false) {
        override fun newObject(handle: Recycler.Handle<PooledObject>): PooledObject = PooledObject(handle)
    }
    private val parked = AtomicReference<PooledObject?>()

    /** Takes an object from the pool; `null` if the pool handed out an object that somebody still holds. */
    private fun take(): PooledObject? {
        val o = recycler.get()
        return if (o.inUse.compareAndSet(false, true)) o else null
    }

    private fun giveBack(o: PooledObject, unguarded: Boolean) {
        o.inUse.set(false)
        if (unguarded) (o.handle as Recycler.EnhancedHandle<PooledObject>).unguardedRecycle(o) else o.handle.recycle(o)
    }

    @Operation fun getAndRecycle(): String {
        val o = take() ?: return "DUPLICATE"
        giveBack(o, unguarded = false)
        return "ok"
    }

    @Operation fun getAndUnguardedRecycle(): String {
        val o = take() ?: return "DUPLICATE"
        giveBack(o, unguarded = true)
        return "ok"
    }

    /** Takes an object and leaves it for another operation (possibly of another thread) to recycle. */
    @Operation fun getAndPark(): String {
        val o = take() ?: return "DUPLICATE"
        val previous = parked.getAndSet(o)
        if (previous != null) giveBack(previous, unguarded = false)
        return "ok"
    }

    @Operation fun recycleParked(): String {
        val o = parked.getAndSet(null) ?: return "none"
        giveBack(o, unguarded = false)
        return "recycled"
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
