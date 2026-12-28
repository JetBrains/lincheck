// reactor-core 3.8.8 — Disposables.composite() (reactor.core.Disposables.ListCompositeDisposable):
// a LinkedList behind `synchronized` plus a volatile `disposed` flag checked outside the lock;
// `size()` reads the plain `resources` field and the list without the lock.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import reactor.core.Disposables

/**
 * The mutative operations and `isDisposed`, which `Disposables.composite()` documents as atomic
 * ("with atomic guarantees on all mutative operations").
 * A rejected `add` also reports whether the rejected element was disposed, as `Composite.add` promises
 * ("Otherwise d is disposed immediately").
 */
@Param(name = "item", gen = IntGen::class, conf = "1:2")
class CompositeDisposableTest {
    private val composite = Disposables.composite()
    private val items = arrayOf(Disposables.single(), Disposables.single(), Disposables.single())

    @Operation fun add(@Param(name = "item") i: Int): String =
        if (composite.add(items[i])) "added" else "rejected, disposed=${items[i].isDisposed}"
    @Operation fun remove(@Param(name = "item") i: Int): Boolean = composite.remove(items[i])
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

    companion object {
        init { ReactorWarmUp.ensure() }
    }
}

/**
 * The same container with the unsynchronized `size()` ("Returns the number of currently held Disposables")
 * and without `dispose`, so that only the racy read of `resources` and of the list is new.
 */
@Param(name = "item", gen = IntGen::class, conf = "1:2")
class CompositeDisposableSizeTest {
    private val composite = Disposables.composite()
    private val items = arrayOf(Disposables.single(), Disposables.single(), Disposables.single())

    @Operation fun add(@Param(name = "item") i: Int): Boolean = composite.add(items[i])
    @Operation fun remove(@Param(name = "item") i: Int): Boolean = composite.remove(items[i])
    @Operation fun size(): Int = composite.size()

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

    companion object {
        init { ReactorWarmUp.ensure() }
    }
}
