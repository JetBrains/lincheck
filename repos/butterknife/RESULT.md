# JakeWharton/butterknife — com.jakewharton:butterknife:10.2.3, butterknife-runtime:10.2.3, butterknife-reflect:10.2.3 (read, not run)

The newest release, 10.2.3 (2020-08-12), was read from its Maven Central sources jars.
The unpublished modules (annotation processor, Gradle plugin, lint check) were read from the pinned commit
`fcdebedf3276096db2f51bf6372b849b5a9c75ed` (the `master` HEAD on 2026-12-12; 3 commits after tag 10.2.3, changing only
`CHANGELOG.md` and `gradle.properties`).
No class qualified for a class-level Lincheck test, so nothing was compiled or run:
**0 of the 18 `hunt-*` calls were used**. JDK: not applicable (the AARs hold Java 8 class files, major version 52).
No candidate, no tool gap. Two races outside the documented threading contract are listed as observations.

## Scope
Butter Knife binds Android views and listeners to annotated fields and methods.
The project is deprecated: "This tool is now deprecated. Please switch to view binding. [...] Feature development and
general bug fixes have stopped." (`README.md:4-7`).
Its production JVM code is 62 files at the pinned commit (`upstream-files.txt`):
`butterknife` 2, `butterknife-runtime` 7, `butterknife-reflect` 5, `butterknife-annotations` 28 (annotation types only),
`butterknife-compiler` 14, `butterknife-gradle-plugin` 4 (Kotlin), `butterknife-lint` 2.
`sample/`, `butterknife-integration-test/` and the tests are out of scope.
The code that runs inside apps is the first three modules; the sources jars of 10.2.3 are byte-identical to the
pinned commit's `src/main` files.

**Survey.** The grep of `GUIDE-RUN3.md` §2 over the 62 files matched 3 files, and none of the hits is coordination:
- `butterknife-reflect/.../ButterKnife.java` (4): `//noinspection SimplifiableConditionalExpression` comments.
- `butterknife-gradle-plugin/.../ButterKnifePlugin.kt` (2): a local `AtomicBoolean` do-once guard (lines 62, 66).
- `butterknife-compiler/.../ButterKnifeProcessor.java` (1): `public synchronized void init` (line 134), the signature
  inherited from `javax.annotation.processing.AbstractProcessor`.

Apart from that build-time `AtomicBoolean`, there is no `volatile`, lock, `Atomic*`, concurrent collection, `VarHandle`
or `Unsafe` anywhere.
So the search went on by reading for shared mutable state: static non-final fields, static mutable objects,
`Handler`/`post` hand-offs and check-then-act on fields. It found three pieces of static state in the runtime,
all three tied to the UI thread:

- **The binding cache (brief: "main-thread only: confirm and record") — confirmed.**
  `ButterKnife.BINDINGS` is a plain `LinkedHashMap` (`butterknife/ButterKnife.java:82-83`).
  `findBindingConstructorForClass` reads it (`get`, line 189; `containsKey`, line 190) and later `put`s the result
  (line 211), with no lock. Every public entry point carries `@UiThread`: the six `bind` overloads (lines 96, 108, 119,
  132, 145, 158) and `findBindingConstructorForClass` itself (line 187).
  The androidx annotation's contract: "Denotes that the annotated method or constructor should only be called on the
  UI thread." (`androidx/annotation/UiThread.java:29`, annotation 1.0.0). The generated binding constructors carry
  `@UiThread` too (CHANGELOG 8.4.0; `BindingSet.java:148-197`). So a test that calls `bind` from two threads breaks
  the documented contract (`GUIDE.md` §3 rule 1). See O1 for the one corner where two UI threads exist.
- `DebouncingOnClickListener.enabled`: a plain static flag. The clicking thread clears it, and a `Runnable` posted to
  the main looper sets it again (`butterknife-runtime/.../DebouncingOnClickListener.java:12-28`). Clicks are dispatched
  on the thread that owns the view hierarchy, normally the main thread, so both sides run on one thread. The class is in
  `butterknife.internal` (used by generated code) and documents no threading. A test would have to fake
  `android.os.Handler` and `Looper`, which `GUIDE-RUN3.md` §3 forbids. See O2.
- `Utils.VALUE`: a shared scratch `TypedValue` (`butterknife-runtime/.../internal/Utils.java:20`). Both users say
  `@UiThread // Implicit synchronization for use of shared resource VALUE.` (lines 22, 41). The library states the
  single-UI-thread assumption here in so many words.

Everything else is single-threaded or immutable: `ImmutableList` (a final array), `ViewCollections` (stateless,
every method `@UiThread`), the one-shot unbinders (`Unbinder.unbind` is `@UiThread`, `Unbinder.java:7`), the
annotation processor (javac calls one processor instance from one thread), the Gradle plugin and its task (configuration
callbacks and one task action), and the lint detector (immutable static set).
No class can be tested at the class level without breaking its contract or faking the Android looper.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `butterknife.ButterKnife` (`butterknife`) | cache | static plain `LinkedHashMap BINDINGS`: unsynchronized `get`/`containsKey` then `put` (`ButterKnife.java:83, 189-190, 211`), recursive lookup of `<Class>_ViewBinding` by class loading and reflection (201-207); plain static `debug` (80) | no: `@UiThread` on every entry point (96-158, 187), so main-thread only; see O1 |
| `butterknife.internal.DebouncingOnClickListener` (`butterknife-runtime`) | state machine (debounce flag) | plain static `boolean enabled` checked and cleared in `onClick` (`DebouncingOnClickListener.java:15, 18-19`), set again by a `Runnable` posted to a static `Handler(Looper.getMainLooper())` (12-13, 24) | no: runs on the click-dispatch (UI) thread; relies on `android.os.Handler`/`Looper`, which must not be stubbed (`GUIDE-RUN3.md` §3); see O2 |
| `butterknife.internal.Utils` (`butterknife-runtime`) | other (shared scratch buffer) | `static final TypedValue VALUE` reused without a lock by `getTintedDrawable` and `getFloat` (`Utils.java:20, 22-39, 41-50`) | no: documented "`@UiThread` // Implicit synchronization for use of shared resource VALUE" (22, 41); needs Android `Resources`/`Theme` |
| `butterknife.CompositeUnbinder` (`butterknife-reflect`) | state machine (one-shot) | plain `List<Unbinder> unbinders`; `unbind()` throws if `null`, else unbinds and sets `null` (`CompositeUnbinder.java:8, 14-22`) | no: `Unbinder.unbind` is `@UiThread` (`Unbinder.java:7`); a second `unbind` throwing is the intended behaviour |
| `butterknife.ButterKnife` (`butterknife-reflect`) | other | no cache: walks the class hierarchy by reflection on every `bind` (`ButterKnife.java:138-228`); plain static `debug` (55) | no: `@UiThread` (68-130), and no shared state but the debug flag |
| generated `<Target>_ViewBinding` | state machine (one-shot) | plain `target` field checked and nulled in `unbind()` (template in `BindingSet.java:272-310`) | no: generated code (out of scope, `GUIDE-RUN3.md` §2); it implements `Unbinder.unbind`, which is `@UiThread` |
| `butterknife.compiler.ButterKnifeProcessor` | other | `synchronized init` inherited from `AbstractProcessor` (`ButterKnifeProcessor.java:134`); plain instance fields (125-132) | no: javac drives a processor from one thread |
| `butterknife.plugin.ButterKnifePlugin` | other (do-once guard) | per-variant local `AtomicBoolean once`, `compareAndSet(false, true)` in a `variant.outputs.all {}` callback (`ButterKnifePlugin.kt:62, 66`) | no: Gradle configuration callback, needs Gradle and the Android Gradle plugin; nothing shared across threads |
| `butterknife.plugin.R2Generator`, `FinalRClassBuilder`, `ResourceSymbolListReader` | other | plain per-instance state (`FinalRClassBuilder.kt:27`, `ResourceSymbolListReader.kt:7`) | no: one Gradle task action on one thread |
| `butterknife.lint.InvalidR2UsageDetector` | other | `static final` `ImmutableSet` (`InvalidR2UsageDetector.java:32-34`) | no: no mutable shared state; needs the lint runtime |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|

No test was written (Scope, Inventory).

## Findings
None. The checkers ran on nothing, so there is no candidate.

Observations from reading. **Not candidates and not run**: both are outside the documented threading contract.

### O1. The binding cache is unsafe if two UI threads bind at once
- Code: the check-then-act on the plain static `LinkedHashMap` (`ButterKnife.java:189-190, 211`; map at 83).
- Contract: `@UiThread`, not `@MainThread`. The androidx Javadoc adds: "Ordinarily, an app's UI thread is also the main
  thread. However, [...] under special circumstances, an app's UI thread might not be its main thread"
  (`UiThread.java:40-44`). An app that owns windows on two `Looper` threads and binds a class for the first time on
  both at once runs two unsynchronized `LinkedHashMap.put`s.
- Effect: the usual result is a lost cache entry, which only costs a second reflective lookup, because the cached value
  for a class is always the same constructor. Corruption of the map from concurrent puts is
  `java.util.LinkedHashMap`'s documented non-thread-safety, not ButterKnife logic.
- Why not tested: the race is outside the main-thread usage the library documents. Also, the map is static, so it
  survives between invocations (L20 is only partly fixed). The race needs class loading and `Constructor.newInstance`
  inside the operation.
- Upstream: none found. GitHub issue searches (GET) for "ConcurrentModificationException", "multithread" and
  "background thread" in `JakeWharton/butterknife` return nothing about the cache. #1388 (caching of `null`, fixed by
  e9c1533 in 9.0.0) is the only cache issue.

### O2. `DebouncingOnClickListener.enabled` crosses threads when a view lives on a non-main looper
- Code: `if (enabled) { enabled = false; MAIN.post(ENABLE_AGAIN); doClick(v); }`
  (`DebouncingOnClickListener.java:18-26`), with `ENABLE_AGAIN = () -> enabled = true` and
  `MAIN = new Handler(Looper.getMainLooper())` (12-13).
  Since 10.2.2 the reset always runs on the main looper ("Views detached while processing click callbacks will no
  longer disable future clicks on other views", `CHANGELOG.md`, 10.2.2). Before, it ran through `View.post`.
- Normal use: clicks are dispatched on the main thread, so the flag is read and written by one thread.
- Off the main thread: if a view hierarchy runs on another `Looper` thread, the reset is a plain write on the main
  thread. The next click reads it on the other thread with no happens-before edge. So the JMM allows a stale `false`,
  and that click would be swallowed. In practice the store becomes visible at once on real hardware. Each click is a
  separate pass of the looper, so the JIT cannot hoist the read.
- Why not tested: `butterknife.internal` documents no threading. A test would need a fake `Handler`/`Looper`, which is
  exactly the behaviour under test (`GUIDE-RUN3.md` §3).
- Upstream: #766 and #1511 ("enabled gets set to false", still open on GitHub) were caused by `View.post` on a detached
  view. 10.2.2 fixed that cause. Neither issue is about threads.

## Tool gaps and limitations met
None. No checker was run.

## Notes
- **Calls: 0 of 18.** No `hunt-fetch`, `hunt-javac`, `hunt-compile`, `hunt-run`, `hunt-run-class` or `hunt-jcstress`.
- **Sources.** The three AARs, their sources jars and POMs were downloaded with `curl` (GET) into `upstream-dl/`. The
  sources jars are unpacked into `sources/`. The unpublished modules were read from the codeload source archive of the
  pinned commit, unpacked into `upstream/` and deleted after use. `upstream-files.txt` lists its 164 Java/Kotlin files.
  No git command was used.
- **Upstream checks** were GET requests only: `gh api` for the default-branch HEAD, the 10.2.3 tag, the compare between
  them, issue searches, and issues #766, #1511 and #1388.
- **No vendored library.** No JCTools, Agrona, Disruptor or ConcurrentLinkedHashMap copy, so no earlier finding applies.
