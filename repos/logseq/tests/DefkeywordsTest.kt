// logseq/logseq @004026859c — logseq.common.defkeywords/defkeywords (deps/common/src/logseq/common/defkeywords.cljc):
// the compile-time duplicate-keyword check, run by two compiler threads at once.
//
// The macro records every keyword it defines in the global registry `*defined-kws`, a `(volatile! {})` (line 5), and
// throws "keyword already defined somewhere else" when the keyword is already recorded for another source file
// (lines 21-26). shadow-cljs expands it on the threads of its parallel compiler (LogseqSupport.kt).
// Operation: expand `(defkeywords :hunt/kw<kw> {...})` read from source file <file>; "ok" or "duplicate".
// The registry is global; every test instance resets it to `{}`.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "file", gen = IntGen::class, conf = "1:2")
@Param(name = "kw", gen = IntGen::class, conf = "1:2")
class DefkeywordsTest {
    companion object { init { Logseq.touch() } }

    init { Logseq.ORIGINAL.reset() }

    @Operation fun define(@Param(name = "file") file: Int, @Param(name = "kw") kw: Int): String =
        Logseq.ORIGINAL.define(file, kw)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
