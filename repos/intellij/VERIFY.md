# Lead verification — JetBrains/intellij-community (sources of `master` at c181c0d211)

Checked on 2026-11-18 against the agent's `RESULT.md` (a scouting pass), the logs and the sources.

| Agent candidate | Lead verdict | What was re-checked |
|---|---|---|
| F1 `ConcurrentThreeStateBitSet.get` returns `false` for an index that only ever held `true` | Confirmed: BUG-SC, low severity. `get` reads the status bit and the value bit in two unlocked steps; a `clear()` in between swaps in an empty array, and the second read returns `false` instead of `null`. The second scenario (a torn pair without `clear`) assumes a linearizable `get`, which the documentation does not state. One upstream user, behind non-default settings (the agent's search). | `ConcurrentThreeStateBitSetImpl.kt` (`get`, `clear`); log statuses (all three FAIL for both scenarios). |
| F2 `AtomicClearableLazyValue.isCached()` returns `true`, then `false`, with no `drop()` | Not counted: JMM-SPEC-ONLY. Two plain reads of one field would have to disagree in the wrong order (JAM21: Sometimes; Arm model: Never, per the agent's litmus files). | Log statuses (`classic` PASS, `sc` PASS, `jmm` FAIL). |
| F3 `LockFreeCopyOnWriteArrayList.remove(Object)` removes the last occurrence, not the first | Confirmed: sequential bug, low severity. The Javadoc of the method says "Removes the first occurrence … the element with the lowest index"; `createArrayRemove` searches from the end. | `LockFreeCopyOnWriteArrayList.java` lines 392–432; log statuses (all three FAIL against `ArrayList` as the specification). |
| C1 `EventDispatcher.getMulticaster()` publishes a proxy through a data race | Not verified by anyone: source reading and litmus only; the checker cannot see inside the JDK proxy. Listed under unverified candidates. | — |
