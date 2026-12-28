// Verifier (run 3, nekobox): diagnostic for tool gap G2 (tests/ToolGapStaticMutexRestoreTest.kt).
// What does the classic checker leave in static state between invocations?
// 1. AtomicLogStatic / PlainLogStatic: a log in a static holder, `n` (plain int, the next free cell) and `cells`
//    (an AtomicReferenceArray, or a plain array). append() takes cell n, moves n on, and returns whether the cell was
//    free. A state restored in full, or not restored at all, answers `true` in every invocation; a restored `n` with
//    cells left as they were answers `false` from the second invocation on. AtomicLogFresh: control, log per instance.
// 2. StaticGateDiag: the G2 shape (a static kotlinx Mutex(true), relocked by every test instance with tryLock(),
//    unlock() || runBlocking { withLock {} }); after the run the test prints the Mutex's internal fields
//    (permits, queue indices, the first cells of the head segment) to show which parts were put back.
// One VARIANT line per variant, then STATE lines; the method fails if a variant failed.
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.reflect.KFunction

class AtomicLog {
    var n = 0
    val cells = AtomicReferenceArray<Any?>(4096)
    fun append(): Boolean {
        val i = n
        val prev = cells.getAndSet(i, "x")
        n = i + 1
        return prev == null
    }
    fun state(): String {
        var used = 0
        for (i in 0 until cells.length()) if (cells.get(i) != null) used++
        return "n=$n usedCells=$used cell0=${cells.get(0)}"
    }
}

class PlainLog {
    var n = 0
    val cells = arrayOfNulls<Any?>(4096)
    fun append(): Boolean {
        val i = n
        val prev = cells[i]
        cells[i] = "x"
        n = i + 1
        return prev == null
    }
    fun state(): String {
        var used = 0
        for (c in cells) if (c != null) used++
        return "n=$n usedCells=$used cell0=${cells[0]}"
    }
}

object AtomicLogHolder { val log = AtomicLog() }
object PlainLogHolder { val log = PlainLog() }
object DiagGateHolder { val gate = Mutex(true) }

/** Sequential specification of the log variants: every append finds a free cell. */
class AppendSpec {
    fun append(): Boolean = true
    fun noop(): Int = 0
}

/** Sequential specification of the gate variant; never touches the static Mutex and never blocks. */
class DiagGateSpec {
    fun open() {}
    fun pass(): Int = 1
}

class AtomicLogStatic {
    @Operation fun append(): Boolean = AtomicLogHolder.log.append()
    @Operation fun noop(): Int = 0
}

class PlainLogStatic {
    @Operation fun append(): Boolean = PlainLogHolder.log.append()
    @Operation fun noop(): Int = 0
}

class AtomicLogFresh {
    private val log = AtomicLog()
    @Operation fun append(): Boolean = log.append()
    @Operation fun noop(): Int = 0
}

class StaticGateDiag {
    init {
        DiagGateHolder.gate.tryLock()
    }

    @Operation fun open() = DiagGateHolder.gate.unlock()
    @Operation fun pass(): Int = runBlocking { DiagGateHolder.gate.withLock { 1 } }
}

class ToolGapStaticStateRestoreDiagTest {
    private fun options(spec: Class<*>, a: KFunction<*>, b: KFunction<*>, invocations: Int) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = invocations
            sequentialSpecification = spec
            addCustomScenario {
                parallel {
                    thread { actor(a) }
                    thread { actor(b) }
                }
            }
        }
    }

    /** The non-static fields of [obj] (class hierarchy), with the first cells of any AtomicReferenceArray. */
    private fun dump(obj: Any, depth: Int = 0): String {
        val parts = mutableListOf<String>()
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers)) continue
                f.isAccessible = true
                val v = f.get(obj)
                parts += when {
                    v is AtomicReferenceArray<*> -> "${f.name}=[" + (0 until minOf(4, v.length())).joinToString { "${v.get(it)}" } + "]"
                    v != null && depth == 0 && v.javaClass.name.contains("Segment") -> "${f.name}={${dump(v, depth + 1)}}"
                    v != null && v.javaClass.name.startsWith("kotlinx.") -> "${f.name}=${v.javaClass.simpleName}@${System.identityHashCode(v)}"
                    else -> "${f.name}=$v"
                }
            }
            c = c.superclass
        }
        return parts.joinToString(", ")
    }

    @Test fun classic() {
        val variants = listOf(
            Triple("AtomicLogStatic", AtomicLogStatic::class.java,
                options(AppendSpec::class.java, AtomicLogStatic::append, AtomicLogStatic::noop, 200)),
            Triple("PlainLogStatic", PlainLogStatic::class.java,
                options(AppendSpec::class.java, PlainLogStatic::append, PlainLogStatic::noop, 200)),
            Triple("AtomicLogFresh", AtomicLogFresh::class.java,
                options(AppendSpec::class.java, AtomicLogFresh::append, AtomicLogFresh::noop, 200)),
            Triple("StaticGateDiag", StaticGateDiag::class.java,
                options(DiagGateSpec::class.java, StaticGateDiag::open, StaticGateDiag::pass, 2_000)),
        )
        println("STATE before: AtomicLog ${AtomicLogHolder.log.state()} | PlainLog ${PlainLogHolder.log.state()}")
        println("STATE before: gate {${dump(DiagGateHolder.gate)}}")
        val failed = mutableListOf<String>()
        for ((name, cls, settings) in variants) {
            val outcome = try {
                Lincheck.runConcurrentTest(settings, cls)
                "PASS"
            } catch (t: Throwable) {
                failed += name
                "FAIL " + (t.message ?: t.toString()).lineSequence().filter { it.isNotBlank() }.take(40).joinToString(" / ")
            }
            println("VARIANT $name classic $outcome")
            println("STATE after $name: AtomicLog ${AtomicLogHolder.log.state()} | PlainLog ${PlainLogHolder.log.state()}")
            println("STATE after $name: gate {${dump(DiagGateHolder.gate)}}")
        }
        check(failed.isEmpty()) { "failed variants $failed" }
    }
}
