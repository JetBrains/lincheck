# Lead verification — aeron-io/agrona 2.7.1

Checked on 2026-11-18 against the agent's `RESULT.md`, the tests, the logs in `out/logs/`, and the sources.

| Agent finding | Lead verdict | What was re-checked |
|---|---|---|
| F1 `OneToOneConcurrentArrayQueue` offer-full / poll-empty | Confirmed as a real store-buffering outcome (jcstress log: 27,349,905 of 230,496,788 samples). Reported in the queue family finding; not counted as a contract violation of its own because upstream (#216) calls offer/poll of this library "not sequentially consistent" on purpose. | `out/logs/jcstress.OfferFull.log`; `herd/OfferFullSb.java.litmus` re-run (Sometimes); source lines 59–92. |
| F2 same outcome in many-to-one / many-to-many | Confirmed, by design (class Javadoc relaxes the contract). jcstress: 11.08% and 0.05%. | jcstress log; `herd/OfferFullSbAfterCas.java.litmus` re-run (Sometimes). |
| F3 `ManyToManyConcurrentArrayQueue.peek` returns null / a non-head element | Confirmed: BUG-JMM-WEAK. The element is loaded with a plain load between two volatile loads of `head`; JAM21 and the Arm model (also with `CASAL`) allow the reader's plain load to be satisfied late. | Litmus files read and re-run (all Sometimes); `peek`/`poll` source lines 120–185. The release store is `DMB ISH; STR` in HotSpot, covered by `PeekNotHead-dmb.litmus`. |
| F4 `DynamicCompositeAgent` remove processed before add | Confirmed: BUG-SC, low severity. `doWork` reads the add slot, then the remove slot; both requests can land in between. | Source lines 144–160, 225–335; Javadoc of `tryRemove` quoted correctly. |
| Tool gap: `Unsafe.unpark(Object)` breaks instrumentation of the calling class | Accepted as reported (reproducer `tests/ToolGapUnsafeUnparkTest.kt`, `sc` fails). | Reproducer read; `ParkingTransformer` handles `unpark` call sites. |
| Tool gap: `long` inside a `byte[]` | Accepted (ClassCastException in `EventStructureObjectTracker.getOrRegisterValueID`). | Log `AtomicCounterTest.sc.log`. |
