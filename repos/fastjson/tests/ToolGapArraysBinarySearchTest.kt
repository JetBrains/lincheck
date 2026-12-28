// Tool gap, not a fastjson test: java.util.Arrays is not instrumented (lincheck-src TransformationProfile.kt:762-765,
// "Instrumentation of `java.util.Arrays` class causes some subtle flaky bugs"); only Arrays.fill (its writes) and the
// in-place updates sort/parallelSort/parallelPrefix (ManagedStrategy.kt:2159-2162) are modelled. A read-only method
// such as Arrays.binarySearch reads real memory, which the event structure does not see. Whether it sees a racing
// write then depends on the physical order in which the checker happens to run the threads, which a replay of the
// same execution does not reproduce: a branch on its result diverges ("Expected to replay event ...", met in
// fastjson's FindingBeanSerializerMappingTest under sc and jmm), and stale values are never offered under jmm.
// The pattern is JavaBeanSerializer.getFieldSerializer's (JavaBeanSerializer.java:672-676): publish an array, fill it,
// and search it from another thread. Every outcome below is legal; the checker must only explore them cleanly.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

private class BinarySearchHolder {
    @Volatile var table: LongArray? = null
    var hit = 0
    var miss = 0
}

/** -9: no table yet; 1: found 7 in [5, 7]; -3: searched a table that is not filled yet. */
private fun binarySearchRace(viaBinarySearch: Boolean): Int {
    val h = BinarySearchHolder()
    var r = -9
    val writer = kotlin.concurrent.thread {
        val src = longArrayOf(5, 7)
        val t = LongArray(2)
        h.table = t
        System.arraycopy(src, 0, t, 0, 2)
    }
    val reader = kotlin.concurrent.thread {
        val t = h.table
        if (t != null) {
            r = if (viaBinarySearch) java.util.Arrays.binarySearch(t, 7L) else if (t[1] == 7L) 1 else -3
            if (r >= 0) h.hit = 1 else h.miss = 1
        }
    }
    writer.join(); reader.join()
    return r
}

class ToolGapArraysBinarySearchTest {
    private fun verify(model: Model, viaBinarySearch: Boolean) {
        val e = explore(model) { binarySearchRace(viaBinarySearch) }
        println("$model viaBinarySearch=$viaBinarySearch: $e")
        check(e.exhausted && e.failure == null && e.exceptions.isEmpty()) { "exploration did not complete cleanly" }
        check(e.distinctValues == setOf(-9, -3, 1)) { "outcomes ${e.distinctValues}, expected [-9, -3, 1]" }
    }

    /** First the control (the same race with a direct element read, which is modelled), then Arrays.binarySearch. */
    @Test fun sc() {
        verify(Model.SC, viaBinarySearch = false)
        verify(Model.SC, viaBinarySearch = true)
    }

    @Test fun jmm() {
        verify(Model.JMM, viaBinarySearch = false)
        verify(Model.JMM, viaBinarySearch = true)
    }

    /** The classic checker on real memory: every outcome is legal, so it only has to run without an error. */
    @Test fun classic() = Lincheck.runConcurrentTest(2000) { binarySearchRace(viaBinarySearch = true) }
}
