// Eclipse Collections 13.0.0 — org.eclipse.collections.impl.map.mutable.ConcurrentHashMap.partitionedSize:
// a plain (non-volatile, non-final) field that resize() allocates lazily when the table reaches 4096 buckets
// (ConcurrentHashMap.java:85, 252-255) and that addToSize()/size() read twice or more without a lock
// (lines 592 + 612-613, 638 + 642): "if (this.partitionedSize != null) ... this.partitionedSize.get(i)".
//
// The smallest scenario that reaches the allocation through the public API: a table of 2048 buckets
// (initial capacity 1024) holding 1535 entries in distinct buckets; one more insert into an occupied bucket
// makes size + 1 exceed the threshold 1536 and resizes to 4096 buckets. The filling happens in the constructor.
// One thread performs that insert, the other one calls size().
//
// HEAVY: the resize moves 1536 entries (an estimated 30 000 events per execution), far beyond the default
// loop bound; hence the raised loop bounds and the tiny invocation budget.
// Scout pass: only `classic` was run (it validates the scenario); `sc` and `jmm` were not.
import org.eclipse.collections.impl.map.mutable.ConcurrentHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

private const val EC_PREFILL = 1535
private const val EC_BUCKET_MASK = 2047

/** ConcurrentHashMap.hash(Object) for an Integer key (ConcurrentHashMap.java:186-192). */
private fun ecSpread(key: Int): Int {
    var h = key
    h = h xor ((h ushr 20) xor (h ushr 12))
    h = h xor ((h ushr 7) xor (h ushr 4))
    return h
}

/** The smallest key outside the pre-filled range that shares the bucket of key 0 in the 2048-bucket table. */
private val EC_COLLIDING_KEY: Int =
    (2048..65_536).first { (ecSpread(it) and EC_BUCKET_MASK) == (ecSpread(0) and EC_BUCKET_MASK) }

private fun ecPrefilledMap(): ConcurrentHashMap<Int, Int> {
    val m = ConcurrentHashMap<Int, Int>(1024)
    for (k in 0 until EC_PREFILL) m.put(k, k)
    return m
}

class EcConcurrentHashMapPartitionedSizeTest {
    private val map = ecPrefilledMap()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun size(): Int = map.size

    /** Checks, on a scratch map and outside the model checker, that the scenario does what the comment says. */
    private fun checkScenarioAllocatesPartitionedSize() {
        val field = ConcurrentHashMap::class.java.getDeclaredField("partitionedSize")
        field.isAccessible = true
        val scratch = ecPrefilledMap()
        check(field.get(scratch) == null) { "partitionedSize exists before the resize" }
        scratch.put(EC_COLLIDING_KEY, 0)
        check(field.get(scratch) != null) { "put($EC_COLLIDING_KEY) did not trigger the resize to 4096 buckets" }
    }

    private fun options(): LincheckSettings {
        checkScenarioAllocatesPartitionedSize()
        return LincheckSettings {
            modelChecking {
                loopDetection {
                    loopBound = 1_000_000
                    loopIterationsBeforeThreadSwitch = 1_000_000
                }
            }
            scenarioGeneration {
                randomScenarios = 0
                invocationsPerScenario = 8
                addCustomScenario {
                    parallel {
                        thread { actor(EcConcurrentHashMapPartitionedSizeTest::put, EC_COLLIDING_KEY, 0) }
                        thread { actor(EcConcurrentHashMapPartitionedSizeTest::size) }
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
