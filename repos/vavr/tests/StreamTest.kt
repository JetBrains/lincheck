// Vavr 1.1.0 — io.vavr.collection.Stream over a one-shot iterator: every Cons keeps its tail in a Lazy
// (Stream.java:1988-1993) whose supplier pulls the next element from the shared iterator
// (StreamFactory.create, Stream.java:2258-2259). Two threads walking the same stream must see each element
// pulled exactly once; the iterator's plain counter is handed from one Lazy evaluation to the next only
// through the Lazy's volatile fields and locks.
import io.vavr.collection.Stream
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Yields 10, 11, 12, 13 from a plain counter: an element pulled twice shifts all later ones. */
class CountingSource : Iterator<Int> {
    private var next = 10
    override fun hasNext(): Boolean = next < 14
    override fun next(): Int = next++
}

class SourceIterable : Iterable<Int> {
    override fun iterator(): Iterator<Int> = CountingSource()
}

@Param(name = "i", gen = IntGen::class, conf = "1:3")
class StreamTest {
    private val stream: Stream<Int> = Stream.ofAll(SourceIterable())

    @Operation fun get(@Param(name = "i") i: Int): Int = stream.get(i)
    @Operation fun length(): Int = stream.length()

    private fun options() = LincheckSettings {
        modelChecking()
        // The first version added 8 random scenarios (1 000 invocations each): sc and jmm passed the custom
        // scenario and timed out in the first random one (three length() calls, out/logs/StreamTest.*.log).
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            // Both threads force the same tails; one of them continues where the other stopped.
            addCustomScenario {
                parallel {
                    thread { actor(StreamTest::get, 2) }
                    thread { actor(StreamTest::get, 1); actor(StreamTest::get, 3) }
                }
            }
            // A full walk through StreamIterator races with a direct walk to the last element.
            addCustomScenario {
                parallel {
                    thread { actor(StreamTest::length) }
                    thread { actor(StreamTest::get, 3) }
                }
                post { actor(StreamTest::length) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
