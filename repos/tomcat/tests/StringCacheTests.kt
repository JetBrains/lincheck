// Tomcat 11.0.29 — org.apache.tomcat.util.buf.StringCache (tomcat-util): lookups racing with reset().
//
// Suspicion (from the source): toString(CharChunk) checks `ccCache == null` once (StringCache.java:397) and
// find(CharChunk) then reads the volatile static field four more times (StringCache.java:655, 656, 659):
//     int pos = findClosest(name, ccCache, ccCache.length);
//     if ((pos < 0) || (compare(name, ccCache[pos].name) != 0)) { return null; } else { return ccCache[pos].value; }
// reset() (StringCache.java:239-250, a JMX operation) sets the field to null, and training installs a new
// array later (StringCache.java:453). A lookup that overlaps a reset can therefore dereference null, and a lookup that overlaps a
// reset plus a retraining can return the entry of a different array. The ByteChunk twin
// (StringCache.java:284, 548-554) has the same shape.
//
// The cache is static: every test instance (one per invocation, and one per sequential-specification
// instance) puts it into the same state in its constructor - char cache enabled, training threshold 0,
// trained with the single entry "ab". With threshold 0 the second lookup after a reset builds the cache.
import org.apache.tomcat.util.buf.CharChunk
import org.apache.tomcat.util.buf.StringCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

abstract class StringCacheTestBase {
    protected val cache = StringCache() // the instance methods configure the static cache

    init {
        cache.setCharEnabled(true)
        cache.setTrainThreshold(0)
        cache.reset()
        lookup('a') // counted
        lookup('a') // builds the cache: [ "ab" ]
    }

    protected fun lookup(first: Char): String {
        val chunk = CharChunk()
        chunk.setChars(charArrayOf(first, 'b'), 0, 2)
        return StringCache.toString(chunk)
    }
}

/** A lookup of a cached string while another thread resets the cache: "ab" in every sequential order. */
class StringCacheResetTest : StringCacheTestBase() {
    @Operation fun toStringAb(): String = lookup('a')
    @Operation fun reset() { cache.reset() }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(StringCacheResetTest::toStringAb) }
                    thread { actor(StringCacheResetTest::reset) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * A lookup of "ab" while another thread resets the cache and retrains it with "zb":
 * the lookup returns "ab" in every sequential order.
 */
class StringCacheRetrainTest : StringCacheTestBase() {
    @Operation fun toStringAb(): String = lookup('a')
    @Operation fun toStringZb(): String = lookup('z')
    @Operation fun reset() { cache.reset() }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(StringCacheRetrainTest::toStringAb) }
                    thread {
                        actor(StringCacheRetrainTest::reset)
                        actor(StringCacheRetrainTest::toStringZb)
                        actor(StringCacheRetrainTest::toStringZb)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Status. StringCacheResetTest: classic FAIL (NullPointerException); sc and jmm end in an internal error of
// the checker (static field state, see RESULT.md). StringCacheRetrainTest: classic only, run with
// `-Dtomcat.util.buf.StringCache.cacheSize=4` (a documented Tomcat system property): the statistics map is
// created with `cacheSize` buckets, and with the default of 200 its `HashMap.clear()` during retraining
// iterates over 256 slots, which the classic checker reports as a non-terminating loop.
