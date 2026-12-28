# Verification — skylot/jadx (jadx-core 1.5.6, jadx-gui 1.5.6)

Verifier's re-check of the testing agent's candidates (`RESULT.md`, `findings.json`).
Sources read: `sources/` (the 1.5.6 sources jars); upstream checked with GET requests only.
The tested files (`InfoStorage`, `BufferCodeCache`, `AttrNode`, `AttributeStorage`) are byte-for-byte the same
in v1.5.7 (2026-11-18, the newest release) and on master `58ac0c97` (2026-12-09).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `ClassInfo.fromType` hands out two `ClassInfo` objects for one type (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source of `fromType`/`getCls`/`putCls`; classic re-run FAIL; commits `7844e554aa`, `459d133b5d`; issue search; v1.5.7 and master unchanged |
| F2 `BufferCodeCache` serves removed or older code (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source of `get`/`remove`/`add`; both classic re-runs FAIL; jadx-gui call paths (corrected: background tasks are serialised); issue search; unchanged upstream |
| F3 attributes added to one node at the same time are lost (BUG-SC) | **WRONG-TEST** | the race is real (classic re-run FAIL), but `AttrNode` promises no thread safety; jadx guards a class's nodes with the class's decompilation lock (fix of #2363) |
| F4 attribute reader throws NPE beside the first `add` (BUG-JMM-WEAK) | **WRONG-TEST** | jmm re-run FAIL, classic re-run PASS, herd re-run (JAM21 and Arm Sometimes); no contract for reads beside writes |
| F5 `fromType` returns a `ClassInfo` with `fullName == null` (JMM-SPEC-ONLY) | **SPEC-ONLY** | herd re-run: JAM21 Sometimes, Arm Never (constructor-exit barrier of a class with a final field) |

No tool gaps were reported, and none were met (`"tool_gaps": []`).

## F1. `ClassInfo.fromType` hands out two different `ClassInfo` objects for one class type

**Source.** `ClassInfo.fromType` (`ClassInfo.java:31-40`) calls `InfoStorage.getCls` (`InfoStorage.java:21-23`, a
plain `HashMap.get`, no lock). On a miss it builds a new `ClassInfo` (line 38) and calls `putCls`
(`InfoStorage.java:25-30`):

```java
synchronized (classes) {
    ClassInfo prev = classes.put(cls.getType(), cls);
    return prev == null ? cls : prev;
}
```

`put` replaces the registered object; `putCls` returns the old one to its caller but leaves the new one in the map.
The agent's explanation is correct. The sibling methods `putMethod` (lines 44-53) and `getField` (55-64) do the lookup
and the insert in one locked step and keep the first instance.

**Contract.** No Javadoc. Evident from the code: `putCls`'s own return value (`prev == null ? cls : prev`, line 28)
says the first instance wins; commit `7844e554aa` (2015) is "core: refactor info classes for store only one
instance"; renames are stored on the object (`ClassInfo.java:82, 92, 102`, `this.alias = newAlias`), and commit
`459d133b5d` (2017) fixed renames lost because references held another `ClassInfo`. `fromType` runs on the parallel
decompilation threads (instruction decoding inside `ProcessClass.process`, which locks only the class being processed,
`ProcessClass.java:53`).

**Checker artefacts.** None: a plain interleaving; the `RootNode` is built in the test's constructor (fresh per
invocation), no static state on the path (the `InfoStorage` belongs to the `RootNode`).

**Evidence.** classic re-run: FAIL (`out/verify-logs/FindingClassInfoDuplicateTest.classic.log`). T2's first lookup
misses (`InfoStorage.java:22`); T1's whole `same(2)` runs (builds `ClassInfo#1`, `putCls` stores and returns `#1`,
second lookup returns `#1`: `true`); T2 builds `ClassInfo#2`, `putCls(#2)` returns `#1` while `HashMap.putVal` sets
`e.value = #2`; T2's second lookup returns `#2`: `false`. The agent's sc and jmm logs fail the same way.

**Upstream.** Not found (issues searched for `InfoStorage`, `putCls`, `ClassInfo fromType`; #868 is a different
`InfoStorage` failure). Unchanged in v1.5.7 and on master.

**Severity.** high: the core lookup returns an object other than the one the cache keeps for the type.
Impact note: equality is by type (`ClassInfo.java:304-317`), so maps keyed by `ClassInfo` still work; identity and
the alias stored on the object do not. App classes are registered single-threaded at load
(`RootNode.loadClasses`), so the tested route concerns types first met during decompilation; the resize route
(a `getCls` during another thread's `HashMap.resize` misses a long-registered type, after which `putCls` replaces the
`ClassNode`'s own instance) is by reading only.

`explanations/F1.md` and `stories/F1.json` checked against the source and the classic trace: every line number and
step is right; no change needed. `--check-story`: 6 steps, 0 problems.

## F2. `BufferCodeCache` keeps serving code that a completed `remove()` dropped, or the older version after `add()`

**Source.** `get` (`BufferCodeCache.java:51-61`) misses the front `ConcurrentHashMap` (line 52), reads the back cache
(line 56) and copies what it read into the front map with `addInternal` (line 58 → `cache.put`, line 28;
`buffer.addLast`, line 29). `remove` (73-76) removes from the front, then the back; `add` (45-48) writes the front,
then the back. A `remove` or `add` between lines 56 and 58 is undone in the front map, and later `get`s return the
stale value at lines 52-54 until 20 other classes push it out (lines 30-33). The agent's explanation is correct.

**Contract.** No Javadoc on `ICodeCache` or `BufferCodeCache`. Evidently thread-safe: built from concurrent
collections (lines 20-21), jadx-gui's default code cache (`JadxSettingsData.java:93` `CodeCacheMode.DISK`;
`JadxWrapper.java:144, 152-153`), shared by the parallel decompilation threads. A cache must not hand out an entry
after its `remove` completed: `ClassNode.unloadFromCache` (`ClassNode.java:373-379`) exists so that the next
`decompile` regenerates the code.

**Reachability (by reading; corrected).** In every cache mode `BufferCodeCache.get` is reached only from
`ClassNode.decompile(true)` (synchronized on the node, lines 381-391) and from the public `getCodeFromCache`
(lines 447-456), which jadx itself never calls. `add` happens in `decompile` under the same node lock, so the `add`
case needs an outside reader (a plugin). The `remove` case is reachable: `unloadFromCache` takes no lock and runs from
the rename refresh (`RenameService.java:171` → `JClass.unload` → `JavaClass.unload`, `JavaClass.java:89-92` →
`ClassNode.unloadCode`, line 356) and from `JadxDecompiler.reloadPasses` → `RootNode.restartVisitors` (line 411).
The agent wrote that "other threads decompile" while the refresh runs; but jadx-gui runs its background tasks one at a
time on one thread (`BackgroundExecutor.java:113`, `newFixedThreadPool(1, …"bg")`), so the `get` must come from
another thread, e.g. the Swing thread through `JavaClass.getCodeInfo` (lines 57-62) → `decompile(true)`
(`CodeArea.java:409`: "blocks the UI thread for a potentially expensive decomp"). Corrected in `explanations/F2.md`.

**Checker artefacts.** None: plain interleavings, objects created in the test constructor.

**Evidence.** classic re-runs, both FAIL:
`out/verify-logs/FindingBufferCodeCacheResurrectTest.classic.log` (`get(2): v0 ‖ remove(2)`, then `get(2): v0`: T2
removes from the front map, switches inside the back cache's `ConcurrentHashMap.replaceNode`, T1's whole `get` copies
`v0` into the front, T2 finishes) and `out/verify-logs/FindingBufferCodeCacheStaleTest.classic.log`
(`get(2): v0 ‖ add(2, 1)`, then `get(2): v0`: T1's `addInternal` overwrites the `v1` that T2's `add` put in the front).

**Upstream.** Not found (issues searched for `BufferCodeCache`, `unloadFromCache`, code cache and rename; #2715 is an
unrelated search freeze). Unchanged in v1.5.7 and on master.

**Severity.** high: a completed `remove` (or `add`) is lost in the front buffer and `get` returns the removed or
older code until it is evicted. In jadx-gui: a class keeps showing its code from before a rename.

`explanations/F2.md`: line numbers verified; the reachability paragraph rewritten as above. `stories/F2.json` matches
the classic trace; `--check-story`: 6 steps, 0 problems.

## F3. Attributes added to one jadx node from two threads are lost

**Source.** Confirmed: `AttrNode.initStorage` (`AttrNode.java:81-88`) reads the plain field `storage` and, if it is
the shared empty storage, stores a new `AttributeStorage` (lines 84-85); `unloadIfEmpty` (90-94) swaps an empty storage
for the shared one. Neither takes a lock; `AttributeStorage.writeAttributes` (`AttributeStorage.java:141-151`)
synchronises only the map inside one storage. classic re-run FAIL
(`out/verify-logs/FindingAttrNodeLostAttrTest.classic.log`: T2 creates `AttributeStorage#1`, T1's whole `add(2)`
runs, T2 stores `#1` over it; `has(2)` is `false`).

**Contract.** None, and the design says the opposite of thread safety for one node:

- `AttributeStorage` flags are a plain `EnumSet` (`add(AFlag)`, lines 52-54), and reads (`contains`, `get`, lines
  89-100) take no lock; the #2001 fix (commit `95c07a4e76`, "fix: synchronize attributes map writes") only keeps two
  writers from corrupting one storage's map.
- jadx serialises access to a class's nodes with the class's decompilation lock: `ProcessClass.java:53`
  `synchronized (cls.getClassInfo())`, and `ClassNode.java:478` `synchronized (clsInfo) { // decompilation sync`,
  which the maintainer added (commit `73966fda89`) as the fix of #2363 with this diagnosis: "Missing synchronization:
  If search dialog closes after selecting class, it also executes clean task and unloads all classes, but opened class
  can be still decompiling and this may fail decompilation." (https://github.com/skylot/jadx/issues/2363). That is,
  the maintainers treat an unload racing with a decompile of the same class as a missing lock in the caller, not as
  something `AttrNode` must survive.

The test writes one node from two threads without that lock. A real jadx bug would need a jadx caller that writes one
node from two threads at once without the class's lock. The agent cites cross-class writes (`InsnGen.java:224`,
`OverrideMethodVisitor.java:218, 232`) but shows no second writer of the same node at that moment; the `InsnGen` write
is a flag, which was never synchronised; the pre-decompile passes that write on other classes' methods run
single-threaded (`RootNode.runPreDecompileStage`, lines 370-390). Verdict: **WRONG-TEST**.
`explanations/F3.md` and `stories/F3.json` should not be published.

## F4. A reader of a node's attributes throws `NullPointerException` beside the first `add`

**Source.** Confirmed: `writeAttributes` stores `new IdentityHashMap<>(2)` into the plain field `attributes`
(`AttributeStorage.java:143-144`, under `synchronized (this)`); `contains` (line 94) reads the field and the map's
`table` with no lock. jmm re-run FAIL (`out/verify-logs/AttributeStoragePublishTest.jmm.log`:
`NullPointerException` at `IdentityHashMap.containsKey(IdentityHashMap.java:356)` ← `AttributeStorage.contains
(AttributeStorage.java:94)`; the graph's reader takes the map from the plain write at line 144 and `table` from the
allocation). classic re-run PASS (10,000 invocations). herd re-run: `AttributeStoragePublish.java.litmus` JAM21
Sometimes, `AttributeStoragePublish.litmus` Arm Sometimes (C1/C2 writer: the array's allocation barrier precedes both
stores, `IdentityHashMap` has no final field), `AttributeStoragePublish-interpreter.litmus` Arm Never. The litmus
files match addendum §B1 and `herd/README.md`.

**Contract.** None. As F3: reads were never synchronised against writes, and jadx relies on the class lock. An
unsynchronised `IdentityHashMap` read beside a `put`/`remove` is unsafe even under plain interleavings, so the reads
were not designed to run beside writers. Had a contract existed, the shape would be BUG-JMM-WEAK.
Verdict: **WRONG-TEST**. `explanations/F4.md` and `stories/F4.json` should not be published.

## F5. `ClassInfo.fromType` can return a `ClassInfo` whose `fullName` is still `null`

Agreed with the agent's JMM-SPEC-ONLY. `fullName` (`ClassInfo.java:183`) is set inside the constructor (line 28);
`ClassInfo` has the final field `type` (line 16), so HotSpot ends the constructor with a StoreStore barrier in every
tier, and the `HashMap.Node` allocation in `putCls` adds another before the publishing stores. herd re-run:
`ClassInfoPublish.java.litmus` JAM21 Sometimes, `ClassInfoPublish.litmus` Arm Never,
`ClassInfoPublish-nobarrier.litmus` Arm Sometimes. Verdict: **SPEC-ONLY**.

## Other observations

- Every log carries `[WARN] Failed to get object field offset for field arg$1` (fields of lambda classes). The agent
  does not present it as a defect; the traces of F1 and F2 do not touch lambdas on the racing path, so it does not
  affect the confirmed findings. Not filed as a tool gap.

## Runs made by the verifier

6 `hunt-run` calls (budget 10), logs in `out/verify-logs/`; no compile (the agent's `out/classes` was current), no
jcstress. `hunt-herd` (free) on all six files in `herd/`.

| Test | Method | Result |
|---|---|---|
| FindingClassInfoDuplicateTest | classic | FAIL (32.5 s) |
| FindingBufferCodeCacheResurrectTest | classic | FAIL (15.3 s) |
| FindingBufferCodeCacheStaleTest | classic | FAIL (16.2 s) |
| FindingAttrNodeLostAttrTest | classic | FAIL (16.4 s) |
| AttributeStoragePublishTest | jmm | FAIL (16.9 s) |
| AttributeStoragePublishTest | classic | PASS (54.2 s, 10,000 invocations) |

| Litmus | Model | Result |
|---|---|---|
| AttributeStoragePublish.java.litmus | JAM21 | Sometimes |
| AttributeStoragePublish.litmus | Arm | Sometimes |
| AttributeStoragePublish-interpreter.litmus | Arm | Never |
| ClassInfoPublish.java.litmus | JAM21 | Sometimes |
| ClassInfoPublish.litmus | Arm | Never |
| ClassInfoPublish-nobarrier.litmus | Arm | Sometimes |
