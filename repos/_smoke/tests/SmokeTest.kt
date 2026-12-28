import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.concurrent.thread

class Flags { var x = 0; var y = 0 }

/** Store buffering (Dekker): both threads may read 0 only under a relaxed memory model. */
class StoreBufferingSmokeTest {
    private fun run(model: Model): Exploration<Pair<Int, Int>> = explore(model) {
        val f = Flags()
        var r1 = -1
        var r2 = -1
        val t1 = thread { f.x = 1; r1 = f.y }
        val t2 = thread { f.y = 1; r2 = f.x }
        t1.join(); t2.join()
        r1 to r2
    }

    @Test fun sc() {
        val e = run(Model.SC)
        println(e); println(e.stats)
        assertTrue(e.exhausted)
        assertFalse((0 to 0) in e.distinctValues)
    }

    @Test fun jmm() {
        val e = run(Model.JMM)
        println(e); println(e.stats)
        assertTrue(e.exhausted)
        assertTrue((0 to 0) in e.distinctValues)
    }
}

/** Unsafe publication: a reader may observe the default value of a non-final field. */
class Box { var value = 0 }
class Holder { var box: Box? = null }

class UnsafePublicationSmokeTest {
    private val holder = Holder()

    @Operation fun publish() { val b = Box(); b.value = 42; holder.box = b }
    @Operation fun read(): Int = holder.box?.value ?: -1

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            addCustomScenario { parallel { thread { actor(::publish) }; thread { actor(::read) } } }
            sequentialSpecification = Spec::class.java
        }
    }

    class Spec {
        private var v = -1
        fun publish() { v = 42 }
        fun read(): Int = v
    }

    @Test fun sc() = assertNull(options().model(Model.SC).failureOrNull(this::class.java))
    @Test fun jmm() {
        val failure = options().model(Model.JMM).failureOrNull(this::class.java)
        println(failure)
        assertNotNull(failure)
    }
}
