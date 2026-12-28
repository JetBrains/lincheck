// commons-lang3 3.22.0 — Range: a Range published through a plain field can report hashCode() == 0.
// Range is documented "#ThreadSafe# if the objects and comparator are thread-safe" (Range.java:35). Its cached hash
// is a non-final field written in the constructor (Range.java:258, 303), as in 3.21.0. Master had it final for a
// while; upstream commit fa2470369b ("Fix Range serialization compatibility and hash reconstruction") made it
// transient, non-final again before 3.22.0. Final-field semantics (JLS 17.5) do not cover it, so a reader of a
// racily published Range may see the default 0. Range.of(2, 3).hashCode() is Objects.hash(2, 3) = 1026.
import org.apache.commons.lang3.Range
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRangeHashCodePublicationTest {
    companion object {
        init { Range.of(2, 3).hashCode() }
    }

    // A plain (non-volatile) field: the publication races.
    private var published: Range<Int>? = null

    @Operation fun publish() { published = Range.of(2, 3) }
    @Operation fun readHash(): Int = published?.hashCode() ?: -1

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingRangeHashCodePublicationTest::publish) }
                    thread { actor(FindingRangeHashCodePublicationTest::readHash) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
