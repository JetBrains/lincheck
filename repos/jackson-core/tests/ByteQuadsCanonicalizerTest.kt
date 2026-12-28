// jackson-core 2.23.0 — ByteQuadsCanonicalizer, the field-name table that a JsonFactory's byte-input parsers share.
// The root keeps an immutable TableInfo in an AtomicReference (ByteQuadsCanonicalizer.java:79); makeChild() reads it
// (line 363), a child copies the arrays before its first write (_verifySharing, lines 992-1008), writes the slot
// with plain stores (addName, lines 872-883) and release() publishes its arrays with a CAS (lines 397-429).
// A parser that only reads the shared table reads those arrays with plain loads (findName, lines 568-598).
// The test class sits in the library's package to reach the deterministic createRoot(int) (protected, line 349).
package com.fasterxml.jackson.core.sym

import com.fasterxml.jackson.core.JsonFactory
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Field-name strings created once, outside the checker (a string built in an operation changes identity on replay). */
internal val NAMES = arrayOf("n0", "n1", "n2", "n3", "n4")

/** Feature flags of a parser that canonicalizes field names without interning them (no static InternCache). */
internal val CANONICALIZE_ONLY: Int = JsonFactory.Feature.CANONICALIZE_FIELD_NAMES.mask

internal const val SEED = 0x5bd1e995

/** What a parser does with a one-quad field name: look it up, add it on a miss, merge its table back at close. */
internal fun parseName(root: ByteQuadsCanonicalizer, q: Int): String {
    val child = root.makeChild(CANONICALIZE_ONLY)
    val name = child.findName(q) ?: child.addName(NAMES[q], q)
    child.release()
    return name
}

// Concurrent merges may drop each other's additions ("children may return new state", line 75-76; mergeChild's
// CAS replaces the table, line 428): that is by design, so only one thread merges here ("learner") and the
// table's contents stay linearizable. Any number of threads read it, as parsers of other documents do.
@Param(name = "q", gen = IntGen::class, conf = "2:4")
class ByteQuadsCanonicalizerTest {
    private val root = ByteQuadsCanonicalizer.createRoot(SEED)

    /** A parser that meets field name `q`: finds or adds it and merges its table back into the root. */
    @Operation(nonParallelGroup = "learner")
    fun learn(@Param(name = "q") q: Int): String = parseName(root, q)

    /** A parser that only looks `q` up in the table it got from the root: null if the root does not know it yet. */
    @Operation
    fun peek(@Param(name = "q") q: Int): String? = root.makeChild(CANONICALIZE_ONLY).findName(q)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // A reader that sees the second published table must also see the slot the learner wrote into it.
            addCustomScenario {
                initial { actor(ByteQuadsCanonicalizerTest::learn, 2) }
                parallel {
                    thread { actor(ByteQuadsCanonicalizerTest::learn, 3); actor(ByteQuadsCanonicalizerTest::learn, 4) }
                    thread { actor(ByteQuadsCanonicalizerTest::peek, 4); actor(ByteQuadsCanonicalizerTest::peek, 3) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the table classes and JsonFactory.Feature once, outside the model checker.
        init {
            val warm = ByteQuadsCanonicalizer.createRoot(SEED)
            check(parseName(warm, 2) == "n2" && parseName(warm, 2) == "n2")
            check(warm.makeChild(CANONICALIZE_ONLY).findName(2) == "n2" && warm.size() == 1)
        }
    }
}
