// Verifier's reduction of tool gap G1 (run 3): Lincheck's retransformation of a class fails bytecode verification.
// The agent's ToolGapVerifyErrorTest copies RootUtils.getAppProcessImpl (RootUtils.kt:50-70) verbatim. Here each
// class holds one smaller method (never called) with one ingredient of that method, and a companion field that the
// explored block touches, so that Lincheck retransforms every class inside the run (all are loaded before it).
// Run with HUNT_JVM_ARGS="-Xlog:exceptions=info": every class that fails verification shows up as a
// "VerifyError ... Location: <Class>.f(...)" entry in the log.
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.io.File

inline fun <T> plainInline(block: () -> T): T = block()

/** V1: inlined `useLines` (try/finally of `use`), no non-local return. */
class VeUseLines {
    fun f(path: String): String? = File(path).useLines { it.firstOrNull() }
    companion object { private var shared = 0; fun put(v: Int) { shared = v }; fun take(): Int = shared }
}

/** V2: non-local return from inside the inlined `useLines`. */
class VeUseLinesReturn {
    fun f(path: String): String? {
        File(path).useLines {
            val line = it.firstOrNull()
            if (line != null) return line
        }
        return null
    }
    companion object { private var shared = 0; fun put(v: Int) { shared = v }; fun take(): Int = shared }
}

/** V3: `?: return null` inside the inlined `useLines`, as RootUtils.kt:62 has, without the loop. */
class VeUseLinesElvisReturn {
    fun f(path: String): Int? {
        val n = File(path).useLines {
            val line = it.firstOrNull() ?: return null
            line.length
        }
        return n
    }
    companion object { private var shared = 0; fun put(v: Int) { shared = v }; fun take(): Int = shared }
}

/** V4: the loop of RootUtils.kt:52-69 with `useLines`, `?: return null` and the outer `var` assigned in the lambda. */
class VeLoopUseLinesElvisReturn {
    fun f(path: String): Int? {
        var n = 3
        while (n > 1) {
            File(path).useLines {
                val line = it.firstOrNull() ?: return null
                n = line.length
            }
        }
        return n
    }
    companion object { private var shared = 0; fun put(v: Int) { shared = v }; fun take(): Int = shared }
}

/** V5: the same loop with `useLines`, without the non-local return. */
class VeLoopUseLines {
    fun f(path: String): Int? {
        var n = 3
        while (n > 1) {
            File(path).useLines { n = (it.firstOrNull() ?: "").length }
        }
        return n
    }
    companion object { private var shared = 0; fun put(v: Int) { shared = v }; fun take(): Int = shared }
}

/** V6: the same loop with a plain inline function (no try/finally) and `?: return null`. */
class VeLoopInlineElvisReturn {
    fun f(s: String?): Int? {
        var n = 3
        while (n > 1) {
            plainInline {
                val line = s ?: return null
                n = line.length
            }
        }
        return n
    }
    companion object { private var shared = 0; fun put(v: Int) { shared = v }; fun take(): Int = shared }
}

private fun touchAll(v: Int): Int {
    VeUseLines.put(v); VeUseLinesReturn.put(v); VeUseLinesElvisReturn.put(v)
    VeLoopUseLinesElvisReturn.put(v); VeLoopUseLines.put(v); VeLoopInlineElvisReturn.put(v)
    return VeUseLines.take() + VeUseLinesReturn.take() + VeUseLinesElvisReturn.take() +
        VeLoopUseLinesElvisReturn.take() + VeLoopUseLines.take() + VeLoopInlineElvisReturn.take()
}

class ToolGapVerifyErrorMinTest {
    @Test fun sc() {
        val e = explore(Model.SC, invocations = 10) { touchAll(1) }
        println("sc: $e")
        check(e.failure == null && e.exceptions.isEmpty() && e.distinctValues == setOf(6)) { "sc: $e" }
    }

    companion object {
        init {
            check(touchAll(0) == 0)  // loads every class before the checker runs, as the app loads RootUtils
        }
    }
}
