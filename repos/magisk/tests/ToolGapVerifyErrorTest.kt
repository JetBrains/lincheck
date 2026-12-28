// Tool gap (new; the same family as L17): Lincheck's instrumentation of RootUtils.getAppProcessImpl (RootUtils.kt:50-70)
// fails bytecode verification when the class is retransformed: "VerifyError: Bad local variable type ...
// RootUtils.getAppProcessImpl(I)...; @3394: aload. Reason: Type top (current frame, locals[34]) is not assignable to
// reference type" (out/logs/diag/RootConnectionLitmusTest.sc.log). The class stays uninstrumented, with the accessors
// of its companion's static fields, and RootConnectionLitmusTest fails sc/jmm with outcomes no execution produces
// (PASS with -XX:-BytecodeVerificationRemote). VerifyShape copies the method verbatim (stub types from java-src/) next
// to a companion field used only by the class's own code, as RootUtils's `obj` and `fs` are. Result of this reduced
// test: the VerifyError reproduces (the [WARN] at the top of its log), the wrong outcome does not (jmm PASS, value 2).
// The reduced shape is enough for a Lincheck regression test of the instrumentation (retransform must not fail).
import android.app.ActivityManager
import android.system.Os
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.io.File
import kotlin.concurrent.thread

class VerifyShape {
    private lateinit var am: ActivityManager

    /** Never called; a verbatim copy of RootUtils.getAppProcessImpl. */
    fun getAppProcessImpl(_pid: Int): ActivityManager.RunningAppProcessInfo? {
        val procList = am.runningAppProcesses
        var pid = _pid
        while (pid > 1) {
            val proc = procList.find { it.pid == pid }
            if (proc != null)
                return proc

            // Stop find when root process
            if (Os.stat("/proc/$pid").st_uid == 0) {
                return null
            }

            // Find PPID
            File("/proc/$pid/status").useLines {
                val line = it.find { l -> l.startsWith("PPid:") } ?: return null
                pid = line.substring(5).trim().toInt()
            }
        }
        return null
    }

    companion object {
        private var shared = 0
        fun put(v: Int) { shared = v }
        fun take(): Int = shared
    }
}

/** The main thread stores 1, a second thread stores 2 and is joined: every JVM returns 2. */
fun verifyShapeScenario(): Int {
    VerifyShape.put(1)
    thread { VerifyShape.put(2) }.join()
    return VerifyShape.take()
}

class ToolGapVerifyErrorTest {
    private fun verify(label: String, e: Exploration<Int>) {
        println("$label: $e")
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(e.distinctValues == setOf(2)) { "$label: outcomes ${e.distinctValues}" }
    }

    @Test fun sc() = verify("sc", explore(Model.SC, invocations = 1000) { verifyShapeScenario() })
    @Test fun jmm() = verify("jmm", explore(Model.JMM, invocations = 1000) { verifyShapeScenario() })
    @Test fun classic() = Lincheck.runConcurrentTest(1000) { check(verifyShapeScenario() == 2) }

    companion object {
        init {
            VerifyShape.put(0)  // initialised outside the checker, as RootUtils is by the app (and by the warm-up)
            check(verifyShapeScenario() == 2)
        }
    }
}
