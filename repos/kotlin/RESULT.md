# JetBrains/kotlin — org.jetbrains.kotlin:kotlin-stdlib:2.5.0, org.jetbrains.kotlin:kotlin-reflect:2.5.0 (and kotlin-compiler-embeddable:2.5.0 for the unrelocated storage classes)

JDK 17. 2.5.0 is the newest release on Maven Central (tag `v2.5.0`, commit `9e595e8c8769c928d75875e38cf9daa27f10105e`).
The four files the tests depend on (`LazyJVM.kt`, `SafeContinuationJvm.kt`, `StorageManager.kt`,
`LockBasedStorageManager.java`) were compared with the pinned master commit `c053457c` (Notes).
The newest stdlib and reflect jars are in `lib-first/`, and every log prints the jar each class was loaded from:
`KotlinVersion.CURRENT=2.5.0`, `kotlin.Lazy` and `kotlin.coroutines.SafeContinuation` come from
`lib-first/kotlin-stdlib-2.5.0.jar`, and `kotlin.reflect.full.KClasses` comes from `lib-first/kotlin-reflect-2.5.0.jar`.
15 of the 18 `hunt-*` calls were used, and no jcstress run.

## Scope
The repository's JVM production code that ships as `kotlin-stdlib` and `kotlin-reflect`.
I grepped the stdlib sources jar (`commonMain`, `jvmMain`) and the reflect sources jar (`kotlin/reflect/...`) with the
§2 pattern, then read the files with their own coordination logic.

**The main constraint is a Lincheck limitation.**
Lincheck does not instrument `kotlin.*` classes.
The only exceptions are `kotlin.collections`, `kotlin.ranges`, `kotlin.random`, `kotlin.concurrent.ThreadsKt`, and
`kotlin.coroutines` without `kotlin.coroutines.jvm.internal`.
See `lincheck-src/jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformationProfile.kt:397-404` and `:523-530`.
That excludes every class of kotlin-reflect, because it relocates the compiler into `kotlin.reflect.jvm.internal.impl`.
It also excludes the stdlib's `lazy` implementations.
To test this code anyway, I used two techniques:

- **`LockBasedStorageManager`, the storage layer behind all of kotlin-reflect's descriptors.**
  I tested the unrelocated copy, `org.jetbrains.kotlin.storage.LockBasedStorageManager` in
  `kotlin-compiler-embeddable:2.5.0`.
  Its `LockBasedStorageManager.java`, `StorageManager.kt` and `locks.kt` match the kotlin-reflect copies once the
  package name is rewritten.
  The only other difference is a trailing newline in `locks.kt`.
- **`SynchronizedLazyImpl` and `SafePublicationLazyImpl`, behind `lazy {}` and `lazy(PUBLICATION) {}`.**
  kotlin-reflect uses `lazy(PUBLICATION)` at 139 call sites.
  I tested a verbatim copy in package `hunt.relocated` (`tests/RelocatedLazyJvm.kt`).
  It contains `LazyJVM.kt:63-150`, `Lazy.kt:90` and `:116-122`, and `serializationUtil.kt:11-13`.
  Every copy line is the original line number minus 24.
  A class-file comparison shows the same field modifiers and the same order of field accesses, monitors and CAS
  calls in `<init>` and `getValue` as `kotlin/SynchronizedLazyImpl` and `kotlin/SafePublicationLazyImpl` in the
  shipped jar.
  The shipped classes were run with the same operations too (`LazyShippedTest`, `tests/ToolGapLazyTest.kt`).
  That run shows what the tool gap does to any library that uses `lazy`.

`kotlin.coroutines.SafeContinuation` is in an instrumented package, so I tested the shipped class directly.

Left out:
- **Static singletons, global caches and anything GC-dependent.**
  This covers `UuidV7Generator`, the `Charsets` UTF-32 fields, `K_CLASS_CACHE`, `moduleByClassLoader`, the
  `Builtins.kt` caches, `ReflectProperties.LazySoftVal` and `CacheByClass`.
  Static state cannot be kept apart between explored executions (addendum B3, L20).
  Soft and weak references make the results depend on the GC.
- **Thin wrappers around a single JDK atomic or lock.**
  This covers `kotlin.concurrent.atomics.*`, which the compiler maps to `java.util.concurrent.atomic`, plus the
  `compareAndExchange` intrinsics, `ConstrainedOnceSequence`, `CallOnceFunction` and `LocksKt`.
- **`RunSuspend`.**
  It uses `synchronized` with `wait`/`notifyAll` in `kotlin.coroutines.jvm.internal`, which is excluded from
  instrumentation.
  It is also private to the runner of `suspend fun main`.
- **Not thread-safe by contract.**
  `UnsafeLazyImpl` (`LazyThreadSafetyMode.NONE`, Lazy.kt:80-85) and `LockBasedStorageManager.NO_LOCKS`.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| kotlin.SynchronizedLazyImpl | lazy init | `@Volatile _value` double-checked, initializer under `synchronized(lock)`, final `lock` field for publication (LazyJVM.kt:63-99) | tests/LazyTests.kt (RelocatedLazyTest, LazyShippedTest), tests/LazyRacyPublicationTest.kt, tests/ToolGapLazyTest.kt |
| kotlin.SafePublicationLazyImpl | lazy init | volatile `initializer` and `_value`, CAS through `AtomicReferenceFieldUpdater`, artificial final field (LazyJVM.kt:102-150) | tests/LazyTests.kt (RelocatedLazyTest, LazyShippedTest), tests/LazyRacyPublicationTest.kt, tests/ToolGapLazyTest.kt |
| kotlin.UnsafeLazyImpl | lazy init | plain fields | no: `LazyThreadSafetyMode.NONE`; "If the instance is accessed from multiple threads, its behavior is unspecified" (Lazy.kt:81-82) |
| kotlin.coroutines.SafeContinuation | state machine | volatile `result`, CAS through `AtomicReferenceFieldUpdater` (SafeContinuationJvm.kt:25-61) | tests/SafeContinuationTest.kt |
| kotlin.coroutines.jvm.internal.RunSuspend | future | `synchronized` + `wait`/`notifyAll` on a plain result (RunSuspend.kt:23-45) | no: private runner of `suspend fun main`; package excluded from instrumentation; blocking `wait()` |
| kotlin.concurrent.atomics.AtomicInt/Long/Boolean/Reference/*Array (JVM) | counter | compiler-mapped to `java.util.concurrent.atomic` (Atomics.kt, AtomicArrays.kt) | no: no code of its own on the JVM |
| kotlin.concurrent.internal.AtomicIntrinsicsKt (`compareAndExchange`) | other | `get` + `compareAndSet` retry loop on JDK atomics (AtomicIntrinsics.kt:21-121) | no: linearizable by inspection (a failed CAS re-reads); package not instrumented |
| kotlin.uuid.UuidV7Generator | id generator | CAS loop on an `AtomicLong` of timestamp and counter (Uuid.kt:941-1012) | no: private static object, wall clock and `SecureRandom` |
| kotlin.sequences.ConstrainedOnceSequence | other | `AtomicReference.getAndSet(null)` (SequencesJVM.kt:20-23) | no: a single atomic operation |
| kotlin.text.Charsets (UTF-32 fields) | cache | `@Volatile` racy idempotent initialization (Charsets.kt:74-103) | no: static, idempotent |
| kotlin.concurrent.LocksKt (`read`, `write`) | lock | `ReentrantReadWriteLock` wrappers (Locks.kt:33-76) | no: inline wrappers; the non-atomic upgrade is documented (Locks.kt:46-58) |
| kotlin.jvm.internal.TypeParameterReference | lazy init | `@Volatile bounds`, set once (TypeParameterReference.kt:20) | no: set once by generated code |
| kotlin.reflect.jvm.internal.impl.storage.LockBasedStorageManager (LockBasedLazyValue, LockBasedLazyValueWithPostCompute, MapBasedMemoizedFunction) | cache | one `ReentrantLock` per manager (`DefaultSimpleLock`), volatile `value` read outside the lock (double-checked), state machine NOT_COMPUTED → COMPUTING → value, `ConcurrentHashMap` for memoized functions | tests/StorageManagerTest.kt (through the unrelocated org.jetbrains.kotlin.storage copy) |
| LockBasedStorageManager.NO_LOCKS | lazy init | `EmptySimpleLock` | no: no locking by design |
| kotlin.reflect.jvm.internal.impl.storage.CancellableSimpleLock | lock | `tryLock` with a 50 ms timeout and a cancellation callback (locks.kt:54-76) | no: only created when a cancellation hook is passed; kotlin-reflect creates its storage managers without one (DefaultBuiltIns.kt:21, DeserializationComponentsForJava.kt:104) |
| kotlin.reflect.jvm.internal.ReflectProperties.LazySoftVal / LazyVal | cache | volatile `SoftReference` or value; may compute several times, documented (ReflectProperties.java:45-74) | no: by design ("initializer may be invoked multiple times including simultaneously"), GC-dependent |
| kotlin.reflect.jvm.internal.CacheByClass | cache | `ClassValue<SoftReference<V>>`, or `ConcurrentHashMap.getOrPut` without `ClassValue` (CacheByClass.kt:23-92) | no: delegates to `ClassValue`/CHM; static instances; GC-dependent |
| kotlin.reflect.jvm.internal.CachesKt (`K_CLASS_CACHE`, generic classifier cache) | cache | static `CacheByClass` instances (caches.kt:15-46) | no: static state |
| kotlin.reflect.jvm.internal.ModuleByClassLoaderKt | registry | static `ConcurrentHashMap` of weak class-loader keys to `WeakReference<RuntimeModuleData>`, `putIfAbsent` (moduleByClassLoader.kt:26-61) | no: static state, weak references |
| kotlin.reflect.jvm.internal.BuiltinsKt (builtin class caches) | cache | static `ConcurrentHashMap` of `SoftReference` (Builtins.kt:159, 178) | no: static state, soft references |
| kotlin.reflect.jvm.internal.impl.descriptors.impl.FunctionDescriptorImpl (overridden functions) | lazy init | plain `overriddenFunctions` published by nulling the volatile `lazyOverriddenFunctionsTask` (FunctionDescriptorImpl.java:49, 198-207) | no: correct by inspection (the plain write precedes the volatile write; readers check the volatile first); needs a full descriptor graph |
| kotlin.reflect.jvm.internal.impl.types.KotlinType | cache | racy single-check `cachedHashCode` int (KotlinType.kt:94, 105-115) | no: benign idempotent hash cache, by design |
| kotlin.reflect.jvm.internal.impl.descriptors.runtime.structure.Java8ParameterNamesLoader | lazy init | double-checked locking on a plain field that holds an immutable `Cache` with final fields (ReflectJavaMember.kt:75-93) | no: static object; safe through final-field semantics |
| kotlin.reflect.jvm.internal.impl.types.TypeAttributes.Companion (`customComputeIfAbsent`) | map | `get`, then `synchronized` + `putIfAbsent` on a `ConcurrentHashMap` (TypeAttributes.kt:45-51) | no: static registry; textbook pattern |
| kotlin.reflect.jvm.internal.impl.utils.CallOnceFunction | other | `AtomicReference.getAndSet(null)` (CallOnceFunction.kt:10-13) | no: a single atomic operation |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SafeContinuationTest | kotlin.coroutines.SafeContinuation (shipped, instrumented) | resumeWith(success), getOrThrow (one suspender), post: what the delegate saw; 4 custom scenarios, 3000 invocations | not run | not run | PASS | NO-FINDING |
| StorageManagerTest | org.jetbrains.kotlin.storage.LockBasedStorageManager (= kotlin.reflect.jvm.internal.impl.storage.LockBasedStorageManager) | createLazyValue invoke/isComputed, recursive lazy value with onRecursiveCall, createLazyValueWithPostCompute, createMemoizedFunction invoke/isComputed; 4 custom + 5 random scenarios, 800 invocations | not run | not run | PASS (9 scenarios, 27 s) | NO-FINDING |
| RelocatedLazyTest | hunt.relocated.SynchronizedLazyImpl, hunt.relocated.SafePublicationLazyImpl (verbatim copies of kotlin.*) | value, isInitialized; PUBLICATION post check: both threads got one object, the one the Lazy holds; 4 custom scenarios, 3000 invocations | not run | not run | PASS | NO-FINDING |
| LazyRacyPublicationTest | kotlin.SynchronizedLazyImpl, kotlin.SafePublicationLazyImpl (relocated copies and shipped classes) | a writer publishes a new Lazy through a plain field, a reader calls `.value`; litmus, 4 variants | PASS (2000 per variant) | PASS (all variants exhausted) | FAIL (relocated variants return `null`) | JMM-SPEC-ONLY (F1) |
| LazyShippedTest | kotlin.SynchronizedLazyImpl, kotlin.SafePublicationLazyImpl (shipped, not instrumented) | as RelocatedLazyTest | FAIL (hang in syncValue ‖ syncValue) | FAIL (internal error, then `pubValue2(): null`) | FAIL (`pubValue2(): null`) | TOOL-GAP (F2, F3) |
| ToolGapLazyMonitorTest | kotlin.SynchronizedLazyImpl (shipped) | syncValue ‖ syncValue, 1000 invocations | FAIL (hang) | PASS | PASS | TOOL-GAP (F3) |
| ToolGapLazyPublicationTest | kotlin.SafePublicationLazyImpl (shipped) | pubValue ‖ pubValue, 1000 invocations | PASS | FAIL (internal error, then `pubValue(): null`, no trace) | FAIL (`pubValue(): null`) | TOOL-GAP (F2) |

"not run" means `hunt-run-class` stopped after a jmm PASS.
I did not spend calls on the other two checkers for these three classes.
The `sc` and `jmm` passes of `ToolGapLazyMonitorTest` say nothing about the class, because its monitor is invisible
to the checkers.

## Findings

### F1. A `Lazy` published through a plain field can return `null` as its value under the JMM (the final-field publication trick covers only the final field) — JMM-SPEC-ONLY
- **Test and logs.** Test `tests/LazyRacyPublicationTest.kt`, log `out/logs/LazyRacyPublicationTest.jmm.log`.
  sc and classic passes are in `out/logs/LazyRacyPublicationTest.{sc,classic}.log`.
- **Scenario.**
  The writer thread runs `holder.lazy = lazy { "V" }` (or `lazy(PUBLICATION) { "V" }`), where `holder.lazy` is a
  plain field.
  The reader thread runs `holder.lazy?.value`.
  Allowed outcomes: "not published" and "V".
  Exhaustive results, 3 executions each:

  | variant | jmm | sc |
  |---|---|---|
  | relocated SYNCHRONIZED | {V=1, null=1, not published=1} | {V=1, not published=1} |
  | relocated PUBLICATION | {V=1, null=1, not published=1} | {V=1, not published=1} |
  | shipped SYNCHRONIZED | {V=1, not published=1} (class invisible) | {V=1, not published=1} |
  | shipped PUBLICATION | {V=1, not published=1} (class invisible) | {V=1, not published=1} |

  Classic: PASS on all four variants (2000 invocations each).
- **Explanation.**
  The constructor writes the volatile `_value = UNINITIALIZED_VALUE` (LazyJVM.kt:67) and then the final field
  `lock` (LazyJVM.kt:71).
  The same bytecode order is in the shipped class.
  The reader gets the object through the plain write of `holder.lazy` and reads `_value` with a volatile read
  (LazyJVM.kt:75).
  That read is not ordered after the constructor's write.
  The volatile write has no reader that synchronizes with it.
  The final-field rule (JLS 17.5) guarantees only `lock`, and what is reachable from it, to a reader that got the
  reference through a race.
  So the read may take the default `null`.
  `null !== UNINITIALIZED_VALUE`, so `getValue` returns `null` as the value (LazyJVM.kt:76-78).
  Execution graph:
  - T1:9 `Write Volatile SynchronizedLazyImpl#14._value write=UNINITIALIZED_VALUE` (copy line 43 = LazyJVM.kt:67);
  - T1:10 `Write Plain ...lock final` (copy line 47 = LazyJVM.kt:71), then `T1:11 Freeze`;
  - T1:12 `Write Plain LazyHolder#1.lazy`;
  - T2:5 reads `holder.lazy`, `rf: T1:12`;
  - T2:7 `Read^rsp Volatile ..._value read=null`, `rf: T1:5`, which is the allocation (copy line 51 = LazyJVM.kt:75).

  `SafePublicationLazyImpl` has the same shape:
  - the volatile `_value` write at LazyJVM.kt:107;
  - the artificial final field at :112;
  - the read at :116, returned at :117-119 (graph events T1:9, T1:12, T1:14, T2:5, and T2:7 `read=null`, `rf: T1:5`).

  Weak-behaviour pattern: unsafe publication (message passing) where the data field is volatile but not final.
- **Contract.**
  `LazyThreadSafetyMode` promises only that "initialized value is visible by all threads" (Lazy.kt:64-65 and :74-75).
  Publishing the `Lazy` object itself is not part of the public contract.
  The intent is in comments only:
  - "final field to ensure safe publication of 'SynchronizedLazyImpl' itself through var lazy = lazy() {}"
    (LazyJVM.kt:69-70);
  - "Artificial final field to ensure safe publication of 'SafePublicationLazyImpl' itself through var lazy = lazy() {}"
    (LazyJVM.kt:109-110).

  By the JLS, one final field does not do that.
- **Hardware (herd7, `bin/hunt-herd`).**

  | file | model | result |
  |---|---|---|
  | `herd/LazyRacyPublication.java.litmus` | JAM21 | **Sometimes** |
  | `herd/LazyRacyPublication.litmus` | AArch64: STLR `_value`, STR final, the constructor-exit `DMB ISHST`, STR reference; reader LDR, then LDAR through an address dependency | **Never** |
  | `herd/LazyRacyPublication-nobarrier.litmus` | AArch64, the same without the barrier | Sometimes |
  | `herd/LazyRacyPublication.x86-litmus` | x86-TSO | **Never** |

  HotSpot emits a barrier at the end of a constructor that wrote a final field: C2 `MemBarRelease`, and the
  interpreter's `StoreStore` at `return`.
  That barrier is exactly what the final field buys, so the outcome cannot appear on HotSpot.
  It is allowed by the specification only.
  No jcstress run (one per repository, not worth it for a hardware-`Never` shape).
- **Upstream: known.**
  [KT-28460](https://youtrack.jetbrains.com/issue/KT-28460) "Potentially redundant final field
  SafePublicationLazyImpl" is open.
  A 2023-03-28 comment there says the field "attempts to abuse the implementation detail 'single final field is
  enough to publish the object safely' (even though spec mandates **all** fields to be final for that)".
  [KT-21868](https://youtrack.jetbrains.com/issue/KT-21868) "Data race in SafePublicationLazyImpl" is the fixed
  predecessor.
  LazyJVM.kt is unchanged on master `c053457c`.
- **Confidence: high** that the checker's execution is allowed by the JMM and forbidden by the hardware models.
  It is not a practical bug on HotSpot.
  It could matter on a JVM that implements only the JLS minimum, for example one that emits a release only for the
  final fields.

### F2. `lazy(PUBLICATION) {}` returns `null` or an object with a `null` final field — LINCHECK-FALSE-POSITIVE (tool)
- **Test and logs.** Tests `tests/ToolGapLazyTest.kt` (`ToolGapLazyPublicationTest`) and `tests/LazyTests.kt`
  (`LazyShippedTest`).
  Logs: `out/logs/ToolGapLazyPublicationTest.{jmm,sc}.log` and `out/logs/LazyShippedTest.{jmm,sc}.log`.
- **Observed.**
  `pubValue(): P ‖ pubValue(): null`, where `pubValue()` returns `pub.value.name` and `name` is a final field of a
  `Token` built inside the initializer.
  - jmm: event `T1:6 Read^rsp Plain Token#5.name final read=null`, `rf: T0:10`, which is the allocation, although
    `T0:12 Freeze Token#5.name` came before the publication.
  - sc: `[ERROR] Check failed.` at `EventStructure.addObjectAllocationEvent(EventStructure.kt:1405)`, then
    "Expected to replay event …", then the same false result.
    The trace is unavailable ("Non-determinism found").
- **Why it is the tool.**
  `kotlin.SafePublicationLazyImpl` is not instrumented.
  The checker sees the `Token` allocated and frozen in thread 0, inside the instrumented lambda.
  It does not see the CAS that publishes it (LazyJVM.kt:126) or the volatile read that gets it in thread 1
  (LazyJVM.kt:116).
  So it has no happens-before edge and no dereference chain, and it lets the final field read its default.
  The relocated copy passes the same scenarios (`RelocatedLazyTest`, jmm PASS).
  Classic passes `ToolGapLazyPublicationTest`.
- **Contract.** "only one computed value will be used … and will be visible by all threads" (Lazy.kt:74-75).
  The real class meets it.
- **Confidence: high.**

### F3. Two concurrent first accesses of `lazy {}` hang — LINCHECK-FALSE-POSITIVE (tool)
- **Test and logs.** Tests `tests/ToolGapLazyTest.kt` (`ToolGapLazyMonitorTest`) and `tests/LazyTests.kt`
  (`LazyShippedTest`).
  Logs: `out/logs/ToolGapLazyMonitorTest.classic.log` and `out/logs/LazyShippedTest.classic.log`.
- **Observed.** "The execution has hung", `syncValue(): <hung> ‖ syncValue(): <hung>`. The thread dump shows:
  - thread 0 is blocked on the real monitor at `kotlin.SynchronizedLazyImpl.getValue(LazyJVM.kt:81)`;
  - thread 1 holds that monitor and is parked by Lincheck at a switch point (`Injections.beforeReadField`) inside
    the initializer lambda, which was called from `LazyJVM.kt:86`.
- **Why it is the tool.**
  `synchronized(lock)` runs in uninstrumented code, so the classic checker does not know about the monitor.
  It switches away from the thread that holds the monitor and waits for a thread that can never enter it.
  The relocated copy passes, and the real class is a textbook double-checked lock.
- **Contract.** "Uses a lock to ensure that only a single thread can initialize a [Lazy] instance" (Lazy.kt:64).
- **Confidence: high.**

## Tool gaps and limitations met
- **G1. `kotlin.*` is not instrumented, but the uninstrumented code synchronizes around calls back into instrumented
  code.**
  Any library that uses `lazy {}` or `lazy(PUBLICATION) {}` with a concurrent first access hits it.
  - (a) classic: false hang (F3);
  - (b) sc: internal error "Check failed" at `EventStructure.addObjectAllocationEvent(EventStructure.kt:1405)`, then
    replay errors and a false result without a trace (F2).
    It looks like L15 and L29, but the cause here is an object published by uninstrumented code.
  - (c) jmm: a false failure. A final field is read as its default because the checker sees no happens-before edge
    through an uninstrumented CAS and volatile read (F2).

  `ToolGapLazyTest.kt` holds the two minimal reproducers.
  The class filter is `TransformationProfile.kt:397-404` and `:523-530`.
  `FilteredTransformationProfile` asks the base profile first, so include options cannot override the filter.
- **G2. kotlin-reflect cannot be analysed at all, because all of it is under `kotlin.*`.**
  The workarounds were the compiler's unrelocated copy and a relocated copy of stdlib classes.
  Both depend on the copies being identical, which I checked against the sources and the class files.
- **`[WARN] Failed to get object field offset for field arg$1` / `arg$2`.**
  This comes from the captured-variable fields of JDK-generated lambda classes.
  It appears in passing and failing runs alike, and I saw no effect on the results.

## Notes
- **Calls (15 of 18):**
  - 2 × `hunt-fetch`: stdlib + reflect, then compiler-embeddable with `HUNT_INTRANSITIVE=1`;
  - 3 × `hunt-compile`: the first failed on the stdlib's internal `kotlin.io.Serializable` typealias in the relocated
    copy, fixed with `import java.io.Serializable`; the third added `ToolGapLazyTest.kt`;
  - 7 × `hunt-run-class`: LazyRacyPublicationTest, RelocatedLazyTest, LazyShippedTest, SafeContinuationTest,
    StorageManagerTest, ToolGapLazyMonitorTest, ToolGapLazyPublicationTest;
  - 3 × `hunt-run`: LazyRacyPublicationTest classic, ToolGapLazyMonitorTest classic and sc.
- **Compile flag.**
  Every compile ran with `HUNT_KOTLINC_ARGS="-Xskip-metadata-version-check"`, because the 2.5.0 jars carry
  metadata newer than the bundled 2.2 compiler.
- **`lib-first/`.**
  The stdlib and reflect 2.5.0 jars were downloaded from Maven Central with `curl`, a GET, and checked against the
  published `.sha1` files.
  `hunt-fetch` does not copy these artifacts into `lib/`.
  The loaded-jar lines at the top of every log confirm that 2.5.0 was used, not Lincheck's own 2.2.0.
  `LockBasedStorageManager` comes from `lib/kotlin-compiler-embeddable-2.5.0.jar`.
- **`SafeContinuation` access.**
  It is `internal` (`@PublishedApi`).
  The test reaches it with `@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")`.
- **Master `c053457c` against 2.5.0:**
  - `LazyJVM.kt`, `SafeContinuationJvm.kt`, `StorageManager.kt` and `locks.kt` are identical.
  - `LockBasedStorageManager.java` changed in one way: master rolls a lazy value back to NOT_COMPUTED on
    `VirtualMachineError` too, not only on cancellation (`isTransient`).
    The tests do not depend on that.
- **Seen, not tested: `LockBasedLazyValue.isComputed()` can return `true` for a value that was never computed.**
  - The method reads the volatile `value` twice (LockBasedStorageManager.java:372-374).
  - A computation that is cancelled rolls COMPUTING back to NOT_COMPUTED (:418-419), and on master also on a
    `VirtualMachineError`.
  - A reader can see `value != NOT_COMPUTED` (COMPUTING) and then `value != COMPUTING` (NOT_COMPUTED), and so returns
    `true`.
  - This needs a cancellation exception during the computation, and there is no documented contract for `isComputed`.
  - Its callers are compiler/IDE code paths (body resolution, lazy scopes, the renderer).
  - It is not a candidate.
- `LockBasedStorageManager.NO_LOCKS` used from two threads reports false recursions; that is by design.
- The relocated-copy technique (copy the class into a non-`kotlin` package and check it against the class file)
  works for any stdlib class with no `kotlin.internal` intrinsics.
