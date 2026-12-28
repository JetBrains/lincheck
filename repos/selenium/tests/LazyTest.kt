// Selenium 4.55.0 (selenium-remote-driver) — org.openqa.selenium.concurrent.Lazy: double-checked locking over a
// volatile field (Lazy.java:27-53). BiDiProvider and DevToolsProvider use it to open the BiDi/CDP connection of a
// driver once (BiDiProvider.java:58, DevToolsProvider.java:52): the supplier opens a WebSocket, so it must run once.
//
// The supplier counts its calls and returns a Box whose field is a plain int written after the Box is created,
// so a reader that got the reference through an unsafe publication could see 0, and a second supplier call shows as 2.
// The counter is not an operation: it moves inside the supplier, before the Box is published, so reading it in
// parallel with get() is not linearizable by construction.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.openqa.selenium.concurrent.Lazy
import java.util.concurrent.atomic.AtomicInteger

class Box {
    var value = 0
}

class LazyTest {
    private val calls = AtomicInteger()
    private val lazy: Lazy<Box> = Lazy.lazy(object : Lazy.Supplier<Box> {
        override fun get(): Box {
            val box = Box()
            box.value = calls.incrementAndGet()
            return box
        }
    })

    /** The value of the shared Box: 1 if the supplier ran once. */
    @Operation fun get(): Int = lazy.get().value

    /** The Box's value if it is initialised, else -1. */
    @Operation fun peek(): Int {
        val box = lazy.ifInitialized
        return if (box.isPresent) box.get().value else -1
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                parallel {
                    thread { actor(LazyTest::get) }
                    thread { actor(LazyTest::get) }
                }
                post { actor(LazyTest::peek) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(LazyTest::get) }
                    thread { actor(LazyTest::peek); actor(LazyTest::peek) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
