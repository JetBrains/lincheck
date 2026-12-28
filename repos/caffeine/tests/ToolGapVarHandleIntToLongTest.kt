// Tool gap reproducer: a VarHandle write to a `long` field whose argument is an `int`
// (Java widens it at the signature-polymorphic call site: `WRITE.set(this, 1)` in
// com.github.benmanes.caffeine.cache.BoundedBuffer$RingBuffer.<init>, BoundedBuffer.java:73)
// makes the checker throw "ClassCastException: class java.lang.Integer cannot be cast to class java.lang.Long"
// from EventStructureObjectTracker.getOrRegisterValueID. On a JVM the block returns 1.
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.lang.invoke.MethodHandles
import java.lang.invoke.VarHandle

class LongBox { @JvmField var counter = 0L }

object LongBoxHandles {
    val COUNTER: VarHandle = MethodHandles.lookup().findVarHandle(LongBox::class.java, "counter", Long::class.javaPrimitiveType)
}

class ToolGapVarHandleIntToLongTest {
    private fun check(model: Model) {
        val e = explore(model, invocations = 100) {
            val box = LongBox()
            LongBoxHandles.COUNTER.set(box, 1)      // int argument, long field
            box.counter
        }
        println(e)
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exceptions: ${e.exceptions}" }
        check(e.distinctValues == setOf(1L)) { "expected only 1, got ${e.distinctValues}" }
    }

    @Test fun sc() = check(Model.SC)
    @Test fun jmm() = check(Model.JMM)
}
