// jackson-core 2.23.0 — CharsToNameCanonicalizer, the field-name table that a JsonFactory's char-input parsers share
// (JsonFactory.java:1927). Same protocol as ByteQuadsCanonicalizer: the root keeps an immutable TableInfo in an
// AtomicReference (CharsToNameCanonicalizer.java:117), makeChild() reads it (line 376), a child copies the arrays
// before its first write (_addSymbol/copyArrays, lines 561-563 and 689-694) and release() publishes them with a CAS
// (lines 397-436). A reading parser reads the published String[]/Bucket[] slots with plain loads (lines 517-542).
import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonFactoryBuilder
import com.fasterxml.jackson.core.sym.CharsToNameCanonicalizer
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Concurrent merges may drop each other's additions (mergeChild's CAS replaces the table, line 435; "parent's shared
// tables may be updated from the child instance", lines 104-107): by design, so only one thread merges ("learner").
@Param(name = "q", gen = IntGen::class, conf = "2:4")
class CharsToNameCanonicalizerTest {
    private val root = CharsToNameCanonicalizer.createRoot(FACTORY, 0x5bd1e995)

    /** A parser that meets field name `q`: finds or adds it and merges its table back into the root. */
    @Operation(nonParallelGroup = "learner")
    fun learn(@Param(name = "q") q: Int): String {
        val child = root.makeChild()
        val name = find(child, q)
        child.release()
        return name
    }

    /** A parser that looks `q` up and never merges: the name if the root's table had it, null if it had to add it. */
    @Operation
    fun peek(@Param(name = "q") q: Int): String? {
        val child = root.makeChild()
        val before = child.size()
        val name = find(child, q)
        return if (child.size() == before) name else null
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
                initial { actor(CharsToNameCanonicalizerTest::learn, 2) }
                parallel {
                    thread { actor(CharsToNameCanonicalizerTest::learn, 3); actor(CharsToNameCanonicalizerTest::learn, 4) }
                    thread { actor(CharsToNameCanonicalizerTest::peek, 4); actor(CharsToNameCanonicalizerTest::peek, 3) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        /** Built once, outside the checker: canonicalizes field names but does not intern them (no static InternCache). */
        val FACTORY: JsonFactory = JsonFactoryBuilder().disable(JsonFactory.Feature.INTERN_FIELD_NAMES).build()

        /** Field names as the parser's input buffer holds them, created once outside the checker. */
        private val CHARS = Array(5) { "n$it".toCharArray() }

        private fun find(child: CharsToNameCanonicalizer, q: Int): String {
            val chars = CHARS[q]
            return child.findSymbol(chars, 0, chars.size, child.calcHash(chars, 0, chars.size))
        }

        init {
            val warm = CharsToNameCanonicalizer.createRoot(FACTORY, 0x5bd1e995)
            val c1 = warm.makeChild()
            check(find(c1, 2) == "n2" && c1.size() == 1)
            c1.release()
            val c2 = warm.makeChild()
            check(c2.size() == 1 && find(c2, 2) == "n2" && c2.size() == 1 && warm.size() == 1)
        }
    }
}
