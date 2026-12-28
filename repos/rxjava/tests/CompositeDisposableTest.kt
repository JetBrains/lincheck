// RxJava 3.1.12 — CompositeDisposable: "A disposable container that can hold onto multiple other
// Disposables and offers O(1) time complexity for add(Disposable), remove(Disposable) and
// delete(Disposable) operations." Every method may be called from any thread (volatile `disposed` flag,
// a plain OpenHashSet guarded by `synchronized`).
// The disposal of the children is not observed: remove()/dispose()/clear() dispose them after leaving the
// monitor, which the documentation does not promise to be atomic with the removal.
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.disposables.Disposable
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "i", gen = IntGen::class, conf = "0:1")
class CompositeDisposableTest {
    private val composite = CompositeDisposable()
    private val items = Array(2) { Disposable.empty() }

    @Operation fun add(@Param(name = "i") i: Int): Boolean = composite.add(items[i])
    @Operation fun remove(@Param(name = "i") i: Int): Boolean = composite.remove(items[i])
    @Operation fun delete(@Param(name = "i") i: Int): Boolean = composite.delete(items[i])
    @Operation fun size(): Int = composite.size()
    @Operation fun clear() = composite.clear()
    @Operation fun dispose() = composite.dispose()
    @Operation fun isDisposed(): Boolean = composite.isDisposed

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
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
