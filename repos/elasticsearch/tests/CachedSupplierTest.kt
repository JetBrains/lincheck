// Elasticsearch 9.5.6 — org.elasticsearch.common.util.CachedSupplier: hand-rolled lazy initialisation.
// `supplier` is volatile and nulled out after the plain field `result` has been written; `get()` reads
// `supplier` and, if it is null, returns `result` with a plain read and without taking the monitor.
// The source comment argues with total store order; the question is whether the relaxed model agrees.
import hunt.Case
import hunt.Hunt
import org.elasticsearch.common.util.CachedSupplier
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.Model
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

/** Supplies 42 and counts how often it was asked to. */
class CountingSupplier : Supplier<Int> {
    private val calls = AtomicInteger()

    override fun get(): Int {
        calls.incrementAndGet()
        return 42
    }

    fun calls(): Int = calls.get()
}

class CachedSupplierTest {
    private val source = CountingSupplier()
    private val cached: CachedSupplier<Int> = CachedSupplier.wrap(source)

    /** The cached value; `null` would be a reader that saw the supplier nulled out but not the result. */
    @Operation fun get(): Int? = cached.get()

    /** Number of invocations of the wrapped supplier so far. */
    @Operation fun calls(): Int = source.calls()

    private fun base(): LincheckSettings = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = Hunt.cap(5000)
        }
    }

    private fun cases(): List<Case> = listOf(
        Case("two-threads") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread {
                                actor(CachedSupplierTest::get)
                                actor(CachedSupplierTest::get)
                            }
                            thread {
                                actor(CachedSupplierTest::get)
                                actor(CachedSupplierTest::get)
                            }
                        }
                        post {
                            actor(CachedSupplierTest::get)
                            actor(CachedSupplierTest::calls)
                        }
                    }
                }
            }
        },
        Case("three-threads") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread { actor(CachedSupplierTest::get) }
                            thread { actor(CachedSupplierTest::get) }
                            thread { actor(CachedSupplierTest::get) }
                        }
                        post {
                            actor(CachedSupplierTest::calls)
                        }
                    }
                }
            }
        },
    )

    @Test fun classic() = Hunt.run(CachedSupplierTest::class.java, null, cases())
    @Test fun sc() = Hunt.run(CachedSupplierTest::class.java, Model.SC, cases())
    @Test fun jmm() = Hunt.run(CachedSupplierTest::class.java, Model.JMM, cases())

    companion object {
        init {
            // Class initializers must not run for the first time inside a checked execution.
            val warmUp = CachedSupplierTest()
            warmUp.get()
            warmUp.get()
            warmUp.calls()
        }
    }
}
