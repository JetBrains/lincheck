# scwang90/SmartRefreshLayout — github:scwang90/SmartRefreshLayout@224db48f8af897a930b810a6b6fc55af8cef0d57 (library sources)

A sparse clone made on 2026-12-12 got the pinned commit as `HEAD` of `main`, so the branch has not moved since the brief.
No class qualified for a class-level Lincheck test, so nothing was compiled or run:
0 of the 18 `hunt-*` calls were used (no fetch, no `hunt-javac`, no compile, no run). JDK: not applicable (17 by default).
No candidate, no tool gap. One race found by reading is listed under Findings as an observation, not a candidate.

## Scope
SmartRefreshLayout is an Android UI library: a pull-to-refresh `ViewGroup` plus a few dozen header and footer views.
All its JVM code is Java: 160 `.java` files at the pinned commit (`upstream-files.txt`), no Kotlin, no other language.
Production code is 132 files under `*/src/main/`:
- 68 in the library modules: `refresh-layout-kernel` (28), `refresh-header` (21), `refresh-header-classics`,
  `-falsify`, `-material`, `-radar`, `-two-level`, `refresh-footer-ball`, `-classics`, `refresh-drawable-paint`, `-path`;
- 64 in `app/`, the demo application (a sample, out of scope by `GUIDE-RUN3.md` §2; read anyway).

The brief says the code is not published. In fact the modules are on Maven Central as Android `.aar`s
(`io.github.scwang90:refresh-layout-kernel`, newest release `3.0.0-alpha`, the same `SMART_VERSION` as
`gradle.properties` at the pinned commit). Since nothing was tested, nothing was downloaded; the sources read are the
pinned commit.

The survey grep of `GUIDE-RUN3.md` §2 matched 4 production files, and every hit is a false positive:
- `SmartRefreshLayout.java` (45 hits): `notifyStateChanged(...)`, the parameter name `notify`,
  and `//noinspection ConstantConditions`;
- `TaurusHeader.java` (1): `//noinspection ConstantConditions`;
- `app/.../BaseRecyclerAdapter.java` (10), `app/.../FlyRefreshStyleActivity.java` (1): `RecyclerView.Adapter.notify*`.

There is no `synchronized`, `volatile`, `Atomic*`, lock, latch, `Concurrent*` collection, `VarHandle` or `Unsafe` in
the repository. A second grep for threads (`new Thread`, `Executor`, `AsyncTask`, `ThreadLocal`, `Timer`,
`HandlerThread`, `runOnUiThread`, `Future`, `Callable`, Rx, coroutines) found nothing either.
The only thread-related object is one `Handler` bound to the main looper in `SmartRefreshLayout`
(`SmartRefreshLayout.java:187, 245`).

So the search went on by reading for shared mutable state: every `static` field that is not a `final` primitive or
string (library and demo app), every `Runnable`/`post`/`postDelayed`, `SharedPreferences` and reflection use.
Everything with state of its own is in the inventory.

None of it qualifies for a test (`GUIDE-RUN3.md` §2.3–2.4):
- **All library code is Android view code that runs on the main thread.** The layout's state machine
  (`mState`, `mViceState`, `reboundAnimator`, the spinner offsets) is mutated by touch events, `ValueAnimator`
  callbacks and `Runnable`s posted to the main-looper `Handler`. No class or document promises thread safety:
  `README.md`, `README_EN.md` and `art/*.md` contain no word about threads, and the README's usage sample calls
  `finishRefresh(2000)` from the `onRefresh` callback, on the main thread (`README.md:180-195`).
  Testing it would need the Android runtime (`Context`, `Looper`, `Scroller`, `VelocityTracker`, `ValueAnimator`).
- **The static fields are set-once configuration or immutable tables.** A plain static store followed by plain
  reads from views constructed later; the README sets them in a `static {}` block of the `Application`
  (`README.md:200-218`).
- **The one real race** (O1, the shared scratch `Region` of `PathsDrawable`) lives in calls to the native
  `android.graphics.Region`; a fake `Region` would replace exactly the shared state that races.

No vendored library: the repository ships no copy of JCTools, Agrona, Disruptor or ConcurrentLinkedHashMap,
so no earlier finding applies.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.scwang.smart.refresh.layout.SmartRefreshLayout` (with its inner `RefreshKernelImpl`, `SmartRefreshLayout.java:3582`) | state machine | plain fields `mState`/`mViceState` (194, 203) and `reboundAnimator`; `Handler(Looper.getMainLooper())` (187, 245) with `postDelayed` when a delay is given and an inline `runnable.run()` otherwise: `finishRefresh` (3101-3105), `finishLoadMore` (3281-3285), `autoRefresh` (3424-3428), `autoLoadMore` (3519-3523); `ValueAnimator`; `removeCallbacksAndMessages(null)` in `onDetachedFromWindow` (767-768) | no: Android `ViewGroup`, main thread only, no thread-safety promise; needs the Android runtime |
| `com.scwang.smart.refresh.layout.SmartRefreshLayout` (static defaults `sHeaderCreator`, `sFooterCreator`, `sRefreshInitializer`, `sDefaultMarginLP`) | registry | plain static fields (226-232) written by static setters (3534-3552) and read in the constructor (271-272) and `onAttachedToWindow` (408-409, 418-419) | no: set-once global configuration (README: `static {}` block of the `Application`); static state; the readers are Android views |
| `com.scwang.smart.drawable.PathsDrawable` | other (shared scratch object) | `protected static final Region REGION` and `MAX_CLIP` (`PathsDrawable.java:29-31`); `onMeasure()` does `REGION.setPath(path, MAX_CLIP)` then `REGION.getBounds()` (42-43) with no lock; reached from `parserPaths` (113) and `setBounds` (89), so from the constructors of `TaurusHeader`, `DeliveryHeader`, `DropBoxHeader` and from `PathsView.parserPaths` | no: `android.graphics.Region`/`Path` are native Android classes; a fake would replace the racing state (see O1) |
| `com.scwang.smart.refresh.header.storehouse.StoreHousePath` | map (lookup table) | `private static final SparseArray<float[]> sPointList` filled in the static initializer (`StoreHousePath.java:14-17, 304-321`), only read afterwards (343, 347) | no: immutable after class initialisation, which happens-before every use |
| `com.scwang.smart.refresh.header.ClassicsHeader`, `com.scwang.smart.refresh.footer.ClassicsFooter` | registry (global texts) + per-instance state | plain `public static String REFRESH_HEADER_*` (`ClassicsHeader.java:50-57`) and `REFRESH_FOOTER_*` (`ClassicsFooter.java:29-35`), read in the constructors (e.g. `ClassicsHeader.java:154-155`, `ClassicsFooter.java:112-113`); per-instance `SharedPreferences` and `SimpleDateFormat` for the last update time (`ClassicsHeader.java:64-65, 208, 237-238, 304`) | no: set-once configuration; the rest is per-instance state of an Android view |
| `com.scwang.smart.refresh.layout.util.SmartUtil` | other | `public static int INTERPOLATOR_VISCOUS_FLUID = 0`, `INTERPOLATOR_DECELERATE = 1` (`SmartUtil.java:36-37`), not `final` but never written; the rest are `static final` constants | no: constants in practice, no coordination |
| other headers, footers and drawables (`refresh-header*`, `refresh-footer*`, `refresh-drawable-*`) | other (animated views) | per-instance plain fields driven by Android `Animation`/`ValueAnimator` callbacks and `invalidate()`; `static` arrays of path strings and colours that are never written | no: Android views, main thread only |
| demo app: `com.scwang.refresh.layout.activity.FragmentActivity`, `com.scwang.refresh.layout.util.DynamicTimeFormat` | map (class cache), other | `private static final Map<String, Class<?>> typeCache = new HashMap<>()` with get-then-put (`FragmentActivity.java:82-86`); `DynamicTimeFormat extends SimpleDateFormat` with a plain static `locale` (17) | no: sample application (out of scope); both used from activities on the main thread |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|

No test was written: the repository has no concurrent primitive, and no class with shared state can be built and
driven without the Android runtime (Scope, Inventory).

## Findings
None. The checkers ran on nothing, so there is no candidate.

Observation from reading. **Not a candidate and not run**: it needs the Android runtime, and it was not reproduced.

### O1. `PathsDrawable` measures every path through one static scratch `Region`
- Code, `refresh-drawable-path/src/main/java/com/scwang/smart/drawable/PathsDrawable.java`:
  `protected static final Region REGION = new Region();` (29), and in `onMeasure()`
  `REGION.setPath(path, MAX_CLIP); Rect bounds = REGION.getBounds();` (42-43). The two calls are separate,
  and nothing is held in between. Every `PathsDrawable` of the process shares the one native region.
- Who calls it: `parserPaths(...)` ends with `return onMeasure();` (113), and `setBounds` calls `onMeasure()` (89).
  `TaurusHeader` parses its paths in its constructor (`TaurusHeader.java:155-156`); so do `DeliveryHeader`
  (107-115) and `DropBoxHeader` (114-142); `PathsView.parserPaths` forwards to it (`PathsView.java:64`).
- When two threads could meet: only if two such views are built or laid out at the same time on two threads.
  Android's `AsyncLayoutInflater` builds the views of a layout on its own background thread while the main thread
  keeps building others, and upstream issue #1129 ("使用AsyncLayoutInflater初始化SmartRefreshLayout导致无法刷新",
  open) shows users inflate SmartRefreshLayout that way. Then one thread can read the bounds of the other thread's
  path (a wrongly sized header), and `android.graphics.Region` (a native `SkRegion`) is not documented as safe for
  concurrent `setPath` either.
- Contract: none found. No document of the library promises that its views can be built off the main thread; the
  only threading fix upstream (#1129, answered "谢谢 很快修复") bound the layout's `Handler` to the main looper
  (`SmartRefreshLayout.java:245`), which concerns `SmartRefreshLayout`, not `PathsDrawable`.
- Upstream: no issue found about `PathsDrawable`/`Region` and threads (issue searches `PathsDrawable`, `Region`,
  `AsyncLayoutInflater`, `子线程`, `线程`, `thread`, `CalledFromWrongThreadException`, `SIGSEGV`; the two
  `PathsDrawable` issues, #1012 and #1047, are device-specific rendering and crash reports, not races).
- Why it was not tested: the racing state is inside the native `Region`; a fake `Region` with a plain `bounds`
  field would test the fake, and `GUIDE-RUN3.md` §3 forbids stubbing behaviour the tested code relies on.

## Tool gaps and limitations met
None. No checker was run.

## Notes
- **Calls: 0 of 18.** No `hunt-fetch`, `hunt-javac`, `hunt-compile`, `hunt-run`, `hunt-run-class` or `hunt-jcstress`.
- **Sources.** `upstream/` was a sparse clone (`--depth 1 --filter=blob:none`) of the pinned commit. Checked out:
  `*/src/main/**/*.java`, the `build.gradle` files, `README.md`, `README_EN.md` and `art/*.md`. It was deleted after
  use; `upstream-files.txt` lists the 160 `.java` files at the pinned commit.
- **Upstream checks** were GET requests only: `gh api search/issues` (queries listed under O1) and
  `gh api repos/scwang90/SmartRefreshLayout/issues/{1129,1591,1012,1047}`.
  #1591 (open) is a StrictMode disk-read violation of `ClassicsHeader` (`getSharedPreferences` in the constructor,
  `ClassicsHeader.java:237`), not a race.
- **`gh` from `/work`** fails in this environment (`gh-wrapper: not a GitHub repo (origin=<none>)`); the calls were
  made from a directory whose `origin` is a GitHub repository.
