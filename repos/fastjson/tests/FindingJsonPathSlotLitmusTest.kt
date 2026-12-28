// fastjson 1.2.84 — the outcomes of two threads that evaluate a fresh, shared JSONPath "$.a" for the first time.
// FindingJsonPathEvalTest.jmm reports one NullPointerException: the reader re-reads the plain field `segments` in
// eval()'s loop (JSONPath.java:119-120) and gets null after it got the array (read-read incoherence, JAM21-only).
// This litmus collects every outcome of the exploration and names each NullPointerException, to see whether the
// checker also produces the unsafe-publication outcome: the reader gets the published array but its slot 0 is still
// the default null (explain() fills the array with System.arraycopy, lines 1999-2001, right before init() stores it
// with a plain store, line 87) and eval() fails at `segment.eval(...)` (line 121).
import com.alibaba.fastjson.JSONPath
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Both threads' eval() results: 2, or the NullPointerException it threw. */
private fun jsonPathRace(): Pair<Any?, Any?> {
    val path = JSONPath("$.a")
    val root = java.util.HashMap<String, Any>()
    root["a"] = 2
    var r1: Any? = null
    var r2: Any? = null
    val t1 = kotlin.concurrent.thread { r1 = try { path.eval(root) } catch (e: NullPointerException) { e } }
    val t2 = kotlin.concurrent.thread { r2 = try { path.eval(root) } catch (e: NullPointerException) { e } }
    t1.join(); t2.join()
    return Pair(r1, r2)
}

/**
 * Names an outcome by the line that threw, read here, outside the explored executions (the exceptions carry no
 * message): JSONPath.java:121 is `segment.eval(...)` on a null slot, lines 119-120 read `segments` again and got null.
 */
private fun describe(x: Any?): String {
    if (x !is NullPointerException) return x.toString()
    val top = x.stackTrace.firstOrNull() ?: return "NPE without a stack trace"
    if (top.className != "com.alibaba.fastjson.JSONPath" || top.methodName != "eval") return "NPE at $top"
    return when (top.lineNumber) {
        121 -> "NPE at JSONPath.java:121 (slot null)"
        119, 120 -> "NPE at JSONPath.java:${top.lineNumber} (segments null)"
        else -> "NPE at JSONPath.java:${top.lineNumber}"
    }
}

class FindingJsonPathSlotLitmusTest {
    private fun verify(model: Model) {
        val e = explore(model) { jsonPathRace() }
        val outcomes = e.values.groupingBy { "${describe(it.first)} | ${describe(it.second)}" }.eachCount()
        println("$model: exhausted=${e.exhausted} completed=${e.values.size + e.exceptions.size}")
        println("outcomes=$outcomes")
        println("exceptions=${e.exceptions.groupingBy { it.toString() }.eachCount()}")
        if (e.failure != null) println("failure:\n${e.failure}")
        check(e.failure == null && e.exceptions.isEmpty()) { "exploration did not complete cleanly" }
        check(outcomes.keys == setOf("2 | 2")) { "a thread did not get 2: $outcomes" }
    }

    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)

    /** Real memory: both evaluations must return 2. */
    @Test fun classic() = Lincheck.runConcurrentTest(5000) {
        val (a, b) = jsonPathRace()
        check(a == 2 && b == 2) { "eval() results $a, $b" }
    }

    companion object { init { Fj.ensure() } }
}
