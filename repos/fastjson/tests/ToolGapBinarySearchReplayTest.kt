// Tool gap G1, replay divergence (verifier): a self-contained copy of the shape of fastjson's
// JavaBeanSerializer.getFieldSerializer(long) (JavaBeanSerializer.java:651-719), without fastjson. A table of six hashes
// (two "properties" with three spellings each) is built lazily into a volatile array, published empty and then filled
// with System.arraycopy; the index table is built by Arrays.binarySearch over the volatile field, with a store per hit.
// Arrays.binarySearch is not modelled under sc/jmm: it reads physical memory, so on replay a thread can get another
// search result than in the execution being replayed and take the other branch ("Expected to replay event ...").
// The test collects the outcomes of T1: lookup(a), lookup(a) || T2: lookup(a), lookup(b) — the scenario of
// JavaBeanSerializerTest that diverged — and fails if the exploration does not finish cleanly. Wrong lookups (-1) are
// legal here: this copy has fastjson's interleaving bug (F1); only an internal error or an incomplete exploration counts.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Arrays
import kotlin.concurrent.thread

private class LazyTable {
    // property 0: 11, 33, 55; property 1: 22, 44, 66
    private val names = arrayOf(longArrayOf(11, 33, 55), longArrayOf(22, 44, 66))
    @Volatile private var hashArray: LongArray? = null
    @Volatile private var mapping: ShortArray? = null

    fun lookup(hash: Long): Int {
        if (hashArray == null) {
            val local = LongArray(6)
            var index = 0
            for (row in names) for (h in row) local[index++] = h
            Arrays.sort(local, 0, index)
            hashArray = LongArray(index)
            System.arraycopy(local, 0, hashArray!!, 0, index)
        }
        val pos = Arrays.binarySearch(hashArray, hash)
        if (pos < 0) return -1
        if (mapping == null) {
            val m = ShortArray(hashArray!!.size)
            Arrays.fill(m, (-1).toShort())
            for (i in names.indices) {
                for (h in names[i]) {
                    val p = Arrays.binarySearch(hashArray, h)
                    if (p >= 0) m[p] = i.toShort()
                }
            }
            mapping = m
        }
        return mapping!![pos].toInt()
    }
}

/** The four lookup results, each + 1 (0 = not found, 1 = property 0, 2 = property 1), as base-3 digits. */
private fun replayRace(): Int {
    val t = LazyTable()
    var a = 0
    var b = 0
    val t1 = thread { a = (t.lookup(11) + 1) * 3 + (t.lookup(11) + 1) }
    val t2 = thread { b = (t.lookup(11) + 1) * 3 + (t.lookup(22) + 1) }
    t1.join(); t2.join()
    return a * 9 + b
}

class ToolGapBinarySearchReplayTest {
    private fun verify(model: Model) {
        val e = explore(model, invocations = 3000) { replayRace() }
        println("$model: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty() && e.exhausted) { "exploration did not finish cleanly" }
    }

    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)

    /** Real memory: every outcome is legal here, so the classic checker only has to run without an error. */
    @Test fun classic() = Lincheck.runConcurrentTest(2000) { replayRace() }
}
