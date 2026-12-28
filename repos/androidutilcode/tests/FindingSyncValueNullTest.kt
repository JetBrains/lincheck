// AndroidUtilCode @7b4caf9e — ThreadUtils.SyncValue: getValue() returns null while setValue(v) runs.
// setValue claims the flag with a CAS first and stores the value afterwards (ThreadUtils.java:1350-1352);
// getValue skips the latch as soon as it sees the flag and reads the value at once (lines 1357, 1364).
import com.blankj.utilcode.util.ThreadUtils
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

/** One thread sets "v", another gets the value; returns what getValue() returned ("null" for null). */
fun syncValueSetGet(): String {
    val sv = ThreadUtils.SyncValue<String>()
    var got: String? = "unset"
    val setter = thread { sv.setValue("v") }
    val getter = thread { got = sv.getValue() }
    setter.join()
    getter.join()
    return got.toString()
}

class FindingSyncValueNullTest {
    private fun checkAll(model: Model) {
        val e = explore(model, invocations = 5_000) { syncValueSetGet() }
        println("setValue || getValue: $e")
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exception, see above" }
        check(e.distinctValues == setOf("v")) { "getValue() returned ${e.distinctValues}; expected only v" }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(5_000) {
        val got = syncValueSetGet()
        check(got == "v") { "getValue() returned $got while setValue(\"v\") ran; expected v" }
    }
    @Test fun sc() = checkAll(Model.SC)
    @Test fun jmm() = checkAll(Model.JMM)
}
