// jackson-core 2.23.0 — BufferRecycler: one slot per buffer kind in an AtomicReferenceArray (BufferRecycler.java:102);
// allocByteBuffer takes the slot's buffer with getAndSet (line 167), releaseByteBuffer keeps the larger buffer with a
// get followed by a set (lines 174-181). Buffers are tagged by their length: a subclass makes the default length 1,
// so a buffer of length 1 is a fresh one and lengths 2..4 are buffers released by the test.
import com.fasterxml.jackson.core.util.BufferRecycler
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** One byte-buffer slot whose default buffer length is 1 (the real defaults are 2000-8000 bytes). */
class SmallBufferRecycler : BufferRecycler(1, 1) {
    override fun byteBufferLength(ix: Int): Int = 1
}

// Two concurrent releases may keep the smaller buffer: the get/set pair is not atomic, and the source says so
// ("Could use CAS, but should not really matter", line 178). That is documented, so releases stay in one thread;
// any number of threads allocate.
@Param(name = "len", gen = IntGen::class, conf = "2:4")
class BufferRecyclerTest {
    private val recycler = SmallBufferRecycler()

    /** The owner of a buffer gives it back. */
    @Operation(nonParallelGroup = "releaser")
    fun release(@Param(name = "len") len: Int) = recycler.releaseByteBuffer(0, ByteArray(len))

    /** A user takes a buffer: the released one if there is one, else a fresh one (length 1). */
    @Operation fun alloc(): Int = recycler.allocByteBuffer(0).size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = SmallBufferRecycler()
            warm.releaseByteBuffer(0, ByteArray(3))
            check(warm.allocByteBuffer(0).size == 3 && warm.allocByteBuffer(0).size == 1)
        }
    }
}
