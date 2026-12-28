// Halo 2.28.0-beta.3 — DefaultIndices/SingleValueIndex with a unique index: two extensions inserted at the same time
// with the same key both succeed, and the unique index then maps the key to both.
package run.halo.app.extension.index

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.dao.DuplicateKeyException

class FindingUniqueIndexTest {
    private val keyIndex = newKeyIndex(true) as SingleValueIndex<Doc, String>
    private val indices = testIndices<Doc>(keyIndex)

    /** `ok`, or `duplicate` when the index rejects the key (the transaction then rolls back the store write). */
    @Operation fun insert(n: Int, k: Int): String =
        try {
            indices.insert(Doc("n$n", "k$k"))
            "ok"
        } catch (e: DuplicateKeyException) {
            "duplicate"
        }

    @Operation fun equal(k: Int): String = sorted(keyIndex.equal("k$k"))

    // Sequentially the second insert is rejected: (ok, duplicate) or (duplicate, ok), then equal(1) has one name.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingUniqueIndexTest::insert, 1, 1) }
                    thread { actor(FindingUniqueIndexTest::insert, 2, 1) }
                }
                post { actor(FindingUniqueIndexTest::equal, 1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { warmUpIndices() }
    }
}
