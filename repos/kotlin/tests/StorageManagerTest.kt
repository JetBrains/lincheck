// kotlin-reflect 2.5.0 — LockBasedStorageManager, the lazy values and memoized functions behind kotlin-reflect's
// descriptors (kotlin.reflect.jvm.internal.impl.storage). Lincheck never instruments `kotlin.*` classes, so the
// copy inside kotlin-reflect cannot be analysed. kotlin-reflect relocates the compiler's `org.jetbrains.kotlin`
// packages into `kotlin.reflect.jvm.internal.impl`; the same class, compiled from the same source file, ships
// unrelocated as org.jetbrains.kotlin.storage.LockBasedStorageManager in kotlin-compiler-embeddable 2.5.0
// (the sources of the two artifacts are identical up to the package name, see RESULT.md). That copy is tested.
//
// Mechanism: one ReentrantLock per storage manager (DefaultSimpleLock); a lazy value is a volatile `value` field
// read once without the lock (double-checked), computed under the lock with the states NOT_COMPUTED -> COMPUTING
// (-> RECURSION_WAS_DETECTED) -> value; a memoized function keeps its values in a ConcurrentHashMap, read without the
// lock and written under it. A lazy value with post-compute publishes the value to its own thread early, through a
// volatile SingleThreadValue, and to other threads only after the post-compute lambda ends.
//
// Contract: "create a memoized version of it that computes a value only once for each key" (StorageManager.kt:23);
// onRecursiveCall "is called if the computation calls itself recursively" (StorageManager.kt:52-55); "For other
// threads value will be accessible only after post-compute lambda is finished (when a real lock is used)"
// (LockBasedStorageManager.java:460-461). Every computation counts itself into the value it returns, so a second
// computation, a value seen before its post-compute ended, or a recursion detected across threads changes a result.
import org.jetbrains.kotlin.storage.LockBasedStorageManager
import org.jetbrains.kotlin.storage.MemoizedFunctionToNotNull
import org.jetbrains.kotlin.storage.NotNullLazyValue
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param

/** A mutable value; the post-compute lambda appends to it. */
class Box(var parts: String)

@Param(name = "key", gen = IntGen::class, conf = "2:3")
class StorageManagerTest : ThreeCheckers() {
    private val sm = LockBasedStorageManager("hunt")
    private var lazyComputations = 0
    private var postComputations = 0
    private var memoComputations = 0

    private val plain: NotNullLazyValue<String> = sm.createLazyValue { lazyComputations++; "v$lazyComputations" }

    private val withPost: NotNullLazyValue<Box> = sm.createLazyValueWithPostCompute(
        { postComputations++; Box("v$postComputations") },
        null,
        { box: Box -> box.parts = box.parts + "+post" },
    )

    private val memoFn: MemoizedFunctionToNotNull<Int, String> =
        sm.createMemoizedFunction { k: Int -> memoComputations++; "f$k#$memoComputations" }

    // A computation that asks for its own value once: the inner call must get onRecursiveCall(true).
    private lateinit var rec: NotNullLazyValue<String>

    init {
        rec = sm.createLazyValue({ "outer(" + rec.invoke() + ")" }, { first: Boolean -> if (first) "R1" else "R2" })
    }

    @Operation fun lazyValue(): String = plain.invoke()
    @Operation fun lazyComputed(): Boolean = plain.isComputed()
    @Operation fun recursive(): String = rec.invoke()
    @Operation fun postLazy(): String = withPost.invoke().parts
    @Operation fun memo(@Param(name = "key") k: Int): String = memoFn.invoke(k)
    @Operation fun memoComputed(@Param(name = "key") k: Int): Boolean = memoFn.isComputed(k)

    override fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 5
            invocationsPerScenario = 800
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                parallel {
                    thread { actor(StorageManagerTest::lazyValue) }
                    thread { actor(StorageManagerTest::lazyComputed); actor(StorageManagerTest::lazyValue) }
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(StorageManagerTest::recursive) }
                    thread { actor(StorageManagerTest::recursive) }
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(StorageManagerTest::postLazy) }
                    thread { actor(StorageManagerTest::postLazy) }
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(StorageManagerTest::memo, 2); actor(StorageManagerTest::memo, 3) }
                    thread { actor(StorageManagerTest::memo, 3); actor(StorageManagerTest::memoComputed, 2) }
                }
            }
        }
    }
}
