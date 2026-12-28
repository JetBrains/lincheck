// kotlin-stdlib 2.5.0 — the thread-safe Lazy implementations behind lazy {} (SynchronizedLazyImpl: double-checked
// locking on a volatile `_value`, the initializer called under `synchronized(lock)`) and lazy(PUBLICATION) {}
// (SafePublicationLazyImpl: volatile `initializer` and `_value`, the value published by a CAS of an
// AtomicReferenceFieldUpdater; LazyJVM.kt:63-150). kotlin-reflect 2.5.0 uses lazy(PUBLICATION) for most of its
// caches (139 call sites in the reflect sources).
//
// Contract (LazyThreadSafetyMode, commonMain/kotlin/util/Lazy.kt:63-78): SYNCHRONIZED — "Uses a lock to ensure that
// only a single thread can initialize a [Lazy] instance, and ensures that initialized value is visible by all
// threads"; PUBLICATION — "Initializer function can be called several times on concurrent access to an
// uninitialized [Lazy] instance value, but only one computed value will be used as the value of a [Lazy] instance
// and will be visible by all threads".
//
// The same operations run against two implementations:
//   LazyShippedTest   — lazy {} and lazy(PUBLICATION) {} of the kotlin-stdlib 2.5.0 jar in lib-first/. Lincheck does
//                       not instrument `kotlin.*`, so the checkers see only the initializer lambdas (test code):
//                       the classes' field accesses and their monitor are invisible.
//   RelocatedLazyTest — the verbatim copy of the two classes in package hunt.relocated (RelocatedLazyJvm.kt),
//                       which the checkers analyse.
// The SYNCHRONIZED initializer counts its calls into the value ("S1"; a second call would give "S2"). The
// PUBLICATION initializer returns a new Token; the post part checks that both threads got the same Token and that
// it is the one the Lazy now holds.
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation

class Token(val name: String)

abstract class LazyOpsBase(
    syncFactory: (() -> String) -> Lazy<String>,
    pubFactory: (() -> Token) -> Lazy<Token>,
) : ThreeCheckers() {
    private var syncCalls = 0
    private val sync: Lazy<String> = syncFactory { syncCalls++; "S$syncCalls" }
    private val pub: Lazy<Token> = pubFactory { Token("P") }
    private var r1: Token? = null
    private var r2: Token? = null

    @Operation fun syncValue(): String = sync.value
    @Operation fun syncInit(): Boolean = sync.isInitialized()
    @Operation fun pubValue1(): String = pub.value.also { r1 = it }.name
    @Operation fun pubValue2(): String = pub.value.also { r2 = it }.name
    @Operation fun pubInit(): Boolean = pub.isInitialized()

    /** Post part only: the two threads' values are one object, and the Lazy holds it. */
    @Operation fun pubAgree(): Boolean = r1 != null && r1 === r2 && r2 === pub.value

    override fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            // PUBLICATION first: a hang in the SYNCHRONIZED scenarios must not hide its result.
            addCustomScenario {
                parallel {
                    thread { actor(LazyOpsBase::pubValue1) }
                    thread { actor(LazyOpsBase::pubValue2) }
                }
                post { actor(LazyOpsBase::pubAgree) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(LazyOpsBase::pubValue1) }
                    thread { actor(LazyOpsBase::pubInit); actor(LazyOpsBase::pubValue2) }
                }
                post { actor(LazyOpsBase::pubAgree) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(LazyOpsBase::syncValue) }
                    thread { actor(LazyOpsBase::syncValue) }
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(LazyOpsBase::syncValue) }
                    thread { actor(LazyOpsBase::syncInit); actor(LazyOpsBase::syncValue) }
                }
            }
        }
    }
}

/** The shipped kotlin.SynchronizedLazyImpl and kotlin.SafePublicationLazyImpl (uninstrumented). */
class LazyShippedTest : LazyOpsBase({ lazy(it) }, { lazy(LazyThreadSafetyMode.PUBLICATION, it) })

/** The relocated verbatim copies (instrumented). */
class RelocatedLazyTest : LazyOpsBase(
    { hunt.relocated.relocatedSynchronizedLazy(it) },
    { hunt.relocated.relocatedPublicationLazy(it) },
)
