// Tool gap reproducer: a class that calls Unsafe.unpark(Object) with an argument whose static type is Object
// cannot be retransformed by the checker ("VerifyError: Bad type on operand stack ... Type 'java/lang/Object'
// is not assignable to 'java/lang/Thread'"), the class stays uninstrumented, and every access its methods
// perform is invisible to the checker. org.agrona.UnsafeApi.unpark(Object) is such a method, which hides
// every access Agrona 2.x makes through UnsafeApi.
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

object TheUnsafe {
    val U: sun.misc.Unsafe =
        sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as sun.misc.Unsafe }
}

class UnparkHolder {
    @JvmField var value = 0
    fun write() { value = 1 }
    fun wake(target: Any) = TheUnsafe.U.unpark(target)   // never called; its presence breaks the instrumentation
}

class ToolGapUnsafeUnparkTest {
    private fun check(model: Model) {
        val e = explore(model, invocations = 200) {
            val h = UnparkHolder()
            val before = h.value            // 0, read by instrumented code
            val t = thread { h.write() }    // write performed inside the class that could not be instrumented
            t.join()
            before + h.value                // 1 on a JVM
        }
        println(e)
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exceptions" }
        check(e.distinctValues == setOf(1)) { "expected only 1, got ${e.distinctValues}" }
    }

    @Test fun sc() = check(Model.SC)
    @Test fun jmm() = check(Model.JMM)
}
