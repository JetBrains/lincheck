# Lead verification — google/guava 33.8.0-jre

Checked on 2026-11-18 against the agent's `RESULT.md`, the tests, the logs and the sources.

| Agent finding | Lead verdict | What was re-checked |
|---|---|---|
| F1 `ImmutableNetwork` with parallel edges: a lazily built `HashMultiset` is published through the plain `@LazyInit` field `adjacentNodesReference` | Confirmed: BUG-JMM-WEAK (unsafe publication of a mutable object). Wrong answers (`hasEdgeConnecting` false), `NullPointerException` and `ConcurrentModificationException` are all executions of the relaxed model; none exists under SC. The Arm model allows it for plain stores and dependent plain loads. | `UndirectedMultiNetworkConnections.java` lines 59–73 and `DirectedMultiNetworkConnections.java` lines 62–90 read; test and litmus outcome sets in the logs; herd files re-run. |
| F2 `LocalCache.isEmpty()` / `MapMakerInternalMap.isEmpty()` return true for a map that is never empty | Kept as a relaxed-memory finding of negligible practical weight: the two-pass `modCount` check reads a plain field after a volatile one, and the model lets the plain read take a value from several operations later. Allowed by JAM21 and the Arm model, but the reader's load would have to stay unsatisfied across five complete map operations of another thread. Listed as JMM-SPEC-ONLY. | Agent's explanation and litmus re-run; `LocalCache.java` lines 3930–3945 not re-read. |
