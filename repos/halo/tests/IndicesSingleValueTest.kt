// Halo 2.28.0-beta.3 — DefaultIndices with one non-unique SingleValueIndex: writers of different extensions
// (per-name write locks only) and lock-free readers, checked for linearizability.
package run.halo.app.extension.index

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * Two extensions `n1`, `n2` and two key values `k1`, `k2`. `put` is `DefaultIndices.update` (for a single-value index
 * `prepareInsert` and `prepareUpdate` build the same operation, SingleValueIndex.java:343-354), `delete` is
 * `DefaultIndices.delete`, the readers are the index's own query methods, which `QueryVisitor` calls without a lock.
 */
@Param(name = "name", gen = IntGen::class, conf = "1:2")
@Param(name = "key", gen = IntGen::class, conf = "1:2")
class IndicesSingleValueTest {
    private val keyIndex = newKeyIndex(false) as SingleValueIndex<Doc, String>
    private val indices = testIndices<Doc>(keyIndex)

    @Operation fun put(@Param(name = "name") n: Int, @Param(name = "key") k: Int) = indices.update(Doc("n$n", "k$k"))
    @Operation fun delete(@Param(name = "name") n: Int) = indices.delete(Doc("n$n", null))
    @Operation fun equal(@Param(name = "key") k: Int): String = sorted(keyIndex.equal("k$k"))
    @Operation fun keyOf(@Param(name = "name") n: Int): String? = keyIndex.getKey("n$n")

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { warmUpIndices() }
    }
}
