# CymChad/BaseRecyclerViewAdapterHelper — github:CymChad/BaseRecyclerViewAdapterHelper@40997b531652019b10ed2fdd2712da5709dd90d3 (library sources)

A sparse clone made on 2026-12-12 got the pinned commit as `HEAD` of `master`, so the branch has not moved since the brief.
No class qualified for a class-level Lincheck test, so nothing was compiled or run:
0 of the 18 `hunt-*` calls were used (no fetch, no `hunt-javac`, no compile, no run). JDK: not applicable (17 by default).
No candidate, no tool gap. One defect found by reading is listed under Findings as observation O1.
It is a sequential, single-thread defect, not a concurrency one, so it is not a candidate.

## Scope
BRVAH is an Android UI library: base classes for `RecyclerView.Adapter`, plus load-more adapters,
drag-and-swipe support and a `ConcatAdapter` helper.
The pinned commit has 91 `.java`/`.kt` files (`upstream-files.txt`), all under `*/src/main/`, and no other JVM language:
- 30 in `library/` (27 Kotlin, 3 Java), package `com.chad.library.adapter4`: the published library;
- 61 in `app/` (39 Kotlin, 22 Java): the demo application. It is a sample, so it is out of scope by `GUIDE-RUN3.md` §2.
  I read it anyway.

The brief says the code is not published. In fact the library module is on Maven Central as an Android `.aar`:
`io.github.cymchad:BaseRecyclerViewAdapterHelper4`. Its newest release is `4.4.2`, the same `versionName` as
`library/build.gradle.kts:11` at the pinned commit, and the README asks users to depend on it.
Nothing was tested, so nothing was downloaded. All line numbers below come from the sources at the pinned commit.

The survey grep of `GUIDE-RUN3.md` §2 matched 7 files: 5 in the library, 2 in the demo app.
It found 44 hits, and every one is the word `notify`: `RecyclerView.Adapter.notifyItem*` / `notifyDataSetChanged` calls,
plus the word "notify" in two comments (`LoadStateAdapter.kt:16`, `TrailingLoadStateAdapter.kt:122`).
There is no `synchronized`, `volatile`/`@Volatile`, `Atomic*`, lock, latch, `Concurrent*` collection, `VarHandle`,
`Unsafe` or atomicfu anywhere in the repository.

A second grep looked for threads: `Thread`, `Executor`, `AsyncListDiffer`, `Handler`, `post`, `Looper`, coroutines,
`lazy`, `ThreadLocal`, `Timer`, `Future`, `Runnable`, Rx and weak references. In the library it found only these:
- **`AsyncListDiffer`.** `BaseQuickAdapter` uses AndroidX's `AsyncListDiffer` in its "diff mode"
  (`BaseQuickAdapter.kt:61-62`).
- **`commitCallback: Runnable?` parameters.** They are passed through to the differ.
- **One `WeakReference`.** `BaseMultiItemAdapter.kt:73, 161` holds a back-pointer to the adapter.
- **`recyclerView.post { }` calls in the load-state adapters.** `View.post` runs the block on the main thread
  (`TrailingLoadStateAdapter.kt:91, 131, 137`, `LeadingLoadStateAdapter.kt:63`).

The only work off the main thread is AndroidX's: `AsyncListDiffer` (recyclerview 1.4.0, the version in
`gradle/libs.versions.toml`) runs `DiffUtil.calculateDiff` on the config's background executor.
By default that is a static `Executors.newFixedThreadPool(2)` (`AsyncDifferConfig.java:128-134`).
It posts the result back through a `Handler` on the main looper (`AsyncListDiffer.java:121-131, 289-354`).
On the background thread, the differ reads only its two captured lists and the user's `DiffUtil.ItemCallback`.
BRVAH supplies no `ItemCallback` of its own, and it never mutates a list after handing it to the differ:
every diff-mode mutator submits a fresh `toMutableList()` copy.
So no BRVAH code runs on the background thread, and no BRVAH state is shared with it.
The 3.x race of upstream issue #3584 does not exist in v4. In 3.x, `BrvahAsyncDiffer` read the adapter's mutable
`data` list on the background thread while the main thread mutated it; that class is gone.

None of the code qualifies for a test (`GUIDE-RUN3.md` §2.3–2.4):
- **All library state is per-instance state of a `RecyclerView.Adapter`, `ViewHolder` or `ItemTouchHelper.Callback`.**
  It is mutated on the main thread only, by `RecyclerView` callbacks, touch events and main-looper posts.
  No class, KDoc, README or wiki page (`Home`, `BaseQuickAdapter`, `BaseDifferAdapter`, `BaseNodeAdapter`) promises
  thread safety, and none says a method may be called off the main thread.
  `RecyclerView.Adapter.notify*` is main-thread API.
  Two threads calling an adapter would be a wrong test (`GUIDE.md` §3 rule 1).
- **The classes cannot be built without the Android runtime.** `BaseQuickAdapter` extends `RecyclerView.Adapter`,
  whose observable extends `android.database.Observable`, and it uses `SparseArray`, `View` and `Context`.
  The class initializer of `AsyncListDiffer` builds `new Handler(Looper.getMainLooper())` (`AsyncListDiffer.java:121-131`).
  `GUIDE-RUN3.md` §3 forbids stubbing handlers and loopers.
- **The static state is immutable.** The only statics are `LoadState.NotLoading.Complete`/`Incomplete`
  (`LoadState.kt:57-63`, immutable singletons) and `const`/`private` companion constants.
- **The thread-using code in the demo app is a sample.** Its own comment says
  "模拟加载数据的类，不用特别关注" ("a class that simulates loading data, no need to pay attention to it").

No vendored library: the repository ships no copy of JCTools, Agrona, Disruptor or ConcurrentLinkedHashMap,
so no earlier finding applies.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.chad.library.adapter4.BaseQuickAdapter` (diff mode) | other (adapter backed by an async differ) | `AsyncListDiffer` (`BaseQuickAdapter.kt:61-62`): `items` returns `mDiffer.currentList` (70-72); every mutator copies `currentList`, edits the copy and calls `mDiffer.submitList` (682-952). AndroidX diffs on a background pool and latches the result on the main looper, discarding stale generations (`AsyncListDiffer.java:254, 289-354`). The list listener (210-224) runs on the main thread | no: main-thread `RecyclerView.Adapter`, no thread-safety promise; the async part is AndroidX code, and BRVAH code never runs on its thread; needs the Android runtime (`Handler`/`Looper` in `AsyncListDiffer`'s class initializer). Sequential defect O1 noted by reading |
| `com.chad.library.adapter4.BaseQuickAdapter` (plain mode, listeners) | other (adapter) | plain `_items` list, cast to `ArrayList` and mutated in place by `mutableItems` (961-968); plain fields for the click listeners, `SparseArray`s of child-click listeners (56-57, 984-1004), an `ArrayList` of attach listeners (58-59, 1006-1021), the animation position `mLastPosition` | no: main-thread adapter state |
| `com.chad.library.adapter4.BaseNodeAdapter` | other (tree adapter) | per-instance `NodeSet`s `openedSet`/`closedSet` (`BaseNodeAdapter.kt:28-68`) updated at once; the visible list goes through `BaseQuickAdapter`'s mutators (`open` 295-308, `closeInternal` 350-382, `closeAll` 388-395) | no: main-thread adapter state; in diff mode `closeAll` hits O1 |
| `com.chad.library.adapter4.BaseMultiItemAdapter` | registry | `SparseArray` of view-type listeners (`BaseMultiItemAdapter.kt:32-33`) filled by `addItemType` (69-78); `WeakReference` back-pointer `OnMultiItem.weakA` (73, 161) | no: set-up-time registry of a main-thread adapter |
| `com.chad.library.adapter4.BaseSingleItemAdapter` | other | plain `mItem` (`BaseSingleItemAdapter.kt:15`); list mutators throw (62-108) | no: main-thread adapter state |
| `com.chad.library.adapter4.QuickAdapterHelper` (and `Builder`) | registry | `ArrayList`s of before/after adapters (`QuickAdapterHelper.kt:65-66`) around one `ConcatAdapter` (72); plain listener fields (105-107) | no: main-thread composition of adapters |
| `com.chad.library.adapter4.loadState.LoadStateAdapter` | state machine | plain `loadState` with a setter that calls `notifyItem*` and the listeners (`LoadStateAdapter.kt:23-45`); `ArrayList` of listeners (60) | no: main-thread adapter state |
| `com.chad.library.adapter4.loadState.trailing.TrailingLoadStateAdapter`, `...leading.LeadingLoadStateAdapter` | state machine | plain flags `mNotFullPageNextLoadFlag`/`mDelayNextLoadFlag` (`TrailingLoadStateAdapter.kt:52-54`, `LeadingLoadStateAdapter.kt:34`), set and cleared in `recyclerView.post { }` blocks (Trailing 90-93, 126-144; Leading 62-66) | no: every access is on the main thread (`View.post`) |
| `com.chad.library.adapter4.util.DebouncedClickListener` (private, behind `setOnDebouncedItemClick`/`addOnDebouncedChildClick`) | rate limiter | plain `mLastClickTime` (`ItemClickUtils.kt:15`), check-then-set against `System.currentTimeMillis()` (25-33) | no: click callbacks run on the main thread |
| `com.chad.library.adapter4.dragswipe.QuickDragAndSwipe` | state machine | plain flags and positions (`QuickDragAndSwipe.kt:20-41`) driven by `ItemTouchHelper` callbacks | no: main-thread touch handling |
| `com.chad.library.adapter4.viewholder.QuickViewHolder`, `layoutmanager.QuickGridLayoutManager` | cache, other | `SparseArray<View>` view cache (`QuickViewHolder.kt:34`); plain `adapter` field and span lookup (`QuickGridLayoutManager.kt:32-34`) | no: per-view main-thread state |
| `com.chad.library.adapter4.loadState.LoadState` | other | immutable sealed class; `@JvmStatic` companion singletons `Complete`/`Incomplete` (`LoadState.kt:57-63`) | no: immutable |
| demo app: `...activity.loadmore.AutoLoadMoreRefreshUseActivity.Request`, `...NoAutoAutoLoadMoreRefreshUseActivity.Request` | other (simulated network) | `Thread` subclasses (`AutoLoadMoreRefreshUseActivity.kt:175`, `NoAutoAutoLoadMoreRefreshUseActivity.kt:181`) that read and write the plain static flags `mFirstPageNoMore`/`mFirstError` (205-206, 212-213) on their own threads, then post to a main-looper `Handler` | no: sample application (out of scope), self-described as a simulation |
| demo app: `...utils.ClickableMovementMethod`, `...activity.dragswipe.HeaderDragAndSwipeActivity.Request` | lazy init, other | unsynchronised lazy singleton `sInstance` (`ClickableMovementMethod.java:13-20`); `GlobalScope.launch(Dispatchers.IO)` then `withContext(Dispatchers.Main)` (`HeaderDragAndSwipeActivity.kt:190-194`) | no: sample application; the singleton is used from views on the main thread |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|

No test was written. The repository has no concurrent primitive of its own.
Its only multi-threaded path is AndroidX's `AsyncListDiffer`, which runs no BRVAH code off the main thread.
No class with state can be built and driven without the Android runtime (see Scope and Inventory).

## Findings
None. The checkers ran on nothing, so there is no candidate.

Observation from reading. **Not a candidate and not run.** It is a sequential defect, not a concurrency bug.
Showing it would need the Android runtime. It was not reproduced.

### O1. In diff mode, mutations made in one main-thread task overwrite each other; `BaseNodeAdapter.closeAll` does this itself
- **Code.** In diff mode every mutator reads `mDiffer.currentList`, copies it, edits the copy and submits it.
  For example, `add(data)` runs `mDiffer.currentList.toMutableList().also { it.add(data); mDiffer.submitList(it, commitCallback) }`
  (`BaseQuickAdapter.kt:737-740`). The same holds for `set`, `add(position, …)`, `addAll`, `removeAt`, `remove`,
  `removeAtRange`, `swap` and `move` (682-684, 712-714, 774-776, 805-807, 835-837, 856-858, 895-897, 919-923, 947-952).
- **Why the copy can be stale.** `AsyncListDiffer.getCurrentList()` changes only when a diff has been latched
  (`AsyncListDiffer.java:204-217`, `latchList` 360-370). Latching runs later, as a message on the main looper (347-354).
  Each `submitList` raises `mMaxScheduledGeneration` (254), and the latch of an older generation is dropped (350).
- **What goes wrong.** Two mutators called in the same main-thread task both copy the same old `currentList`.
  The second submission replaces the first, so the first change is lost.
  Example: an empty list, then `add(a); add(b)` ends with `[b]`.
  (The first `add` goes async too: the constructor's `submitList(_items)`, line 226, already made `mList` non-null.)
- **The library's own case.** `BaseNodeAdapter.closeAll()` calls `closeInternal` once per opened node in one loop
  (`BaseNodeAdapter.kt:388-395`). Each call removes the node from `openedSet` at once (371) and then calls
  `removeAtRange` (377), which in diff mode copies the stale `currentList`.
  Take items `[A, a1, a2, B, b1]` with `A` and `B` open. `closeAll()` submits `[A, B, b1]` and then `[A, a1, a2, B]`.
  Only the second is latched. So `a1, a2` stay visible while `openedSet` says `A` is closed.
  Tapping `A` (`openOrClose` → `open`, 295-308) then inserts `a1, a2` a second time.
  Plain mode (`BaseNodeAdapter()`, the demo's `NodeAdapter`) is not affected: it mutates `_items` synchronously.
- **Contract.** None found. The wiki lists `add`, `addAll`, `remove`, `removeAt`, `swap` and `move` as ordinary data operations
  ("数据操作", wiki page `BaseQuickAdapter`), with no warning about consecutive calls in diff mode.
  The deprecated `BaseDifferAdapter` page calls the differ suitable for "超频繁的数据刷新列表"
  ("lists refreshed very frequently"); that is about whole-list `submitList`, which does not read `currentList`.
  AndroidX documents that `getCurrentList` lags behind `submitList`. The defect is that BRVAH builds its mutators on it.
- **Upstream.** No issue found. I searched the issues for `closeAll`, `BaseNodeAdapter diff`, `AsyncListDiffer`,
  `currentList`, `diff add`, `submitList add`, `丢失`, `连续`, `线程`, `thread` and `ConcurrentModificationException`.
  Open #4045 ("连续下拉刷新后 Adapter.submitList会出现重复数据": duplicated items after repeated refreshes) may be related,
  but it has no reproducer. #6819 (a differ callback after detach used the non-null `recyclerView` getter) was fixed in 4.4.0,
  and the listener now uses `_recyclerView?.scrollToPosition(0)` (`BaseQuickAdapter.kt:216`).
- **Why it was not tested.** It is not a race between threads: both the mutators and the latch run on the main thread.
  The interleaving is fixed by the message queue, not by a scheduler, so Lincheck has nothing to explore.
  A plain JUnit reproducer would need `AsyncListDiffer`, whose class initializer creates a main-looper `Handler`,
  and `RecyclerView.Adapter`'s `android.database.Observable`: that means the Android runtime or forbidden stubs.

## Tool gaps and limitations met
None. No checker was run.

## Notes
- **Calls: 0 of 18.** No `hunt-fetch`, `hunt-javac`, `hunt-compile`, `hunt-run`, `hunt-run-class` or `hunt-jcstress`; no herd.
- **Sources.** `upstream/` was a sparse clone (`--depth 1 --filter=blob:none`) of the pinned commit.
  Checked out: `library/**`, `app/src/main/java/**`, the Gradle files, `README.md`, `AGENTS.md` and `CLAUDE.md`.
  I deleted it after use. `upstream-files.txt` lists the 91 `.java`/`.kt` files at the pinned commit.
  The AndroidX `recyclerview-1.4.0-sources.jar` and four wiki pages were read from `upstream-dl/` (URLs in
  `coordinates.txt`) and deleted afterwards.
- **Upstream checks** were GET requests only: `gh api search/issues` (queries listed under O1),
  `gh api repos/CymChad/BaseRecyclerViewAdapterHelper/issues/{3584,3697,4045,6819}` and the `commits/master` and `tags` endpoints.
