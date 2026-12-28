# Lead verification — Netflix/Hystrix, hystrix-core 1.5.18

Checked on 2026-11-18 against the agent's `RESULT.md` (a scouting pass), the logs, the sources and the litmus files.
The project is in maintenance mode.

| Agent candidate | Lead verdict | What was re-checked |
|---|---|---|
| F1 `LongMaxUpdater.update()` lost | Reclassified: JMM-SPEC-ONLY. A reader reaches a freshly published cell through a plain array slot and reads the default of its volatile `value`. JAM21 allows it; the Arm model answers Never for HotSpot's instruction sequences (CAS as `CASAL` or as LL/SC). The JDK's own `Striped64` has the same shape. | herd files re-run: `LongMaxUpdaterStaleCellValue` Sometimes, `-arm-casal` and `-arm-llsc` Never; log statuses. |
| F2 stale `HystrixRequestContext.state` ("shut down, then alive again" within one thread) | Reclassified: JMM-SPEC-ONLY. It needs later plain reads of one field to return an older value than an earlier read. JAM21 allows it, the Arm model does not. | `PlainReadIncoherence` Sometimes, `-arm` Never; log statuses (`sc` PASS, `jmm` FAIL). |
| F3 `HystrixRequestVariableDefault.get()` throws `NullPointerException` instead of `IllegalStateException` | Confirmed: BUG-SC, low severity. `get()` checks `getContextForCurrentThread() == null` and then calls it again to read `.state`; a `shutdown()` in between nulls the plain field. | `HystrixRequestVariableDefault.java` lines 74–82; `HystrixRequestContext.java` lines 83–92, 141–144; log statuses (all three FAIL). |
| F4 an increment missing from `HystrixRollingNumber.getCumulativeSum()` | Not counted: by design. The class comments accept a "point in time best attempt"; shown by `classic` only with a raised loop bound. | Log statuses. |
| F5 `LongAdder.add()` lost | Agreed: JMM-SPEC-ONLY — JAM21 forbids it (`LongAdderCasFromDefault`: Never); a difference between the checker's model and JAM21, see Lincheck notes. | herd file re-run. |
