// Netty 4.2.21.Final — io.netty.util.internal.RefCnt through io.netty.util.AbstractReferenceCounted
// (io.netty.buffer.AbstractReferenceCountedByteBuf delegates to the same class).
// Contract (ReferenceCounted Javadoc): retain() "Increases the reference count by 1", release(n) "Decreases the
// reference count by the specified decrement and deallocates this object if the reference count reaches at 0.
// @return true if and only if the reference count became 0 and this object has been deallocated";
// IllegalReferenceCountException is thrown for a retain of a released object or a release of more references
// than exist.
// On JDK 17 Netty selects the Unsafe implementation: retain is getAndAddInt (with a compensating getAndAddInt
// when the object is dead), release is a PLAIN read (Unsafe.getInt) followed by compareAndSwapInt.
// refCnt() is tested separately (FindingRefCntDeadRetainTest); setRefCnt/resetRefCnt are documented as
// quiescent-only ("should only be used in quiescent states") and isLiveNonVolatile as best-effort: left out.
import io.netty.util.IllegalReferenceCountException
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Two reference-counted objects, each starting with one reference. */
abstract class RefCntTestBase {
    private val a = CountedObject()
    private val b = CountedObject()
    private fun obj(i: Int) = if (i == 0) a else b

    protected fun doRetain(i: Int): String =
        try { obj(i).retain(); "ok" } catch (e: IllegalReferenceCountException) { "IllegalReferenceCount" }
    protected fun doRelease(i: Int, decrement: Int): String =
        try { obj(i).release(decrement).toString() } catch (e: IllegalReferenceCountException) { "IllegalReferenceCount" }
    protected fun doRefCnt(i: Int): Int = obj(i).refCnt()
}

@Param(name = "i", gen = IntGen::class, conf = "0:1")
class RefCntTest : RefCntTestBase() {
    companion object { init { NettyWarmUp.touch() } }

    @Operation fun retain(@Param(name = "i") i: Int): String = doRetain(i)
    @Operation fun release(@Param(name = "i") i: Int): String = doRelease(i, 1)
    @Operation fun release2(@Param(name = "i") i: Int): String = doRelease(i, 2)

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

// Store-buffering shape over two counters: each thread retains one object (a volatile read-modify-write)
// and then releases two references of the other one, whose release starts with a plain read.
// Under SC at least one of the two release(2) calls comes after the retain of its object and succeeds.
class RefCntCrossObjectTest : RefCntTestBase() {
    companion object { init { NettyWarmUp.touch() } }

    @Operation fun retain(i: Int): String = doRetain(i)
    @Operation fun release2(i: Int): String = doRelease(i, 2)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(RefCntCrossObjectTest::retain, 0); actor(RefCntCrossObjectTest::release2, 1) }
                    thread { actor(RefCntCrossObjectTest::retain, 1); actor(RefCntCrossObjectTest::release2, 0) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
