# Lead verification — eclipse-collections/eclipse-collections 13.0.0

Checked on 2026-11-18 against the agent's `RESULT.md` (a scouting pass), the logs, the sources and the upstream repository.
All findings are plain interleavings; no relaxed-memory finding came out of this repository.

| Agent candidate | Lead verdict | What was re-checked |
|---|---|---|
| F1 `MultiReaderHashBag.trimToSize()` rehashes the bag without the write lock | Confirmed: BUG-SC. The method is `this.delegate.trimToSize();` (lines 130–133); every other mutator takes `lockWrapper.acquireWriteLock()` (e.g. `addOccurrences`, lines 199–205). A reader under the read lock sees the table mid-rehash; a writer under the write lock loses an update of the entry counter. | `MultiReaderHashBag.java`; log statuses (reader scenario: all three FAIL; writer scenario: `sc` FAIL with an ordinary lost update; its `classic` hang report is a checker artefact and its `jmm` report goes through an execution JAM21 forbids, so neither is used). |
| F2 `SynchronizedStack.minOptional()` throws `NoSuchElementException` | Confirmed: BUG-SC. The class does not override `minOptional`/`maxOptional` (no occurrence in the file); the inherited default calls `isEmpty()` and `min()`, two critical sections. | `SynchronizedStack.java` (grep); log statuses (all three FAIL). The default's body in `RichIterable` is quoted from the agent's notes. |
| F3 `ConcurrentHashMap.toString()` throws `NoSuchElementException` | Confirmed: BUG-SC in 13.0.0; the override is gone on `master` (not released), which removes the race. | Log statuses (all three FAIL). The source lines were not re-read by the lead. |
| F4 `SynchronizedStack.getLast()` reads the delegate without the lock | Confirmed: BUG-SC, known and fixed upstream — PR #1980 "Fix SynchronizedStack.getLast() to hold the lock.", merged 2026-10-11 (GitHub API), not in a release. | `SynchronizedStack.java` lines 682–686; log statuses. |
| F5 `ConcurrentHashMapUnsafe.size()` goes backwards | Not counted: two plain reads of one array slot would have to disagree in the wrong order (JAM21: Sometimes; Arm model: Never), and nothing promises monotonic sizes. | herd files re-run: `UnsafeSizeSlotReadTwice` Sometimes, `UnsafeSizeSlotReadTwiceArm` Never. |
