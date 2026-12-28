# Lead verification — ReactiveX/RxJava, rxjava 3.1.12

Checked on 2026-11-18 against the agent's `RESULT.md`, the tests, the logs and the sources.

| Agent finding | Lead verdict | What was re-checked |
|---|---|---|
| F1 `SpscArrayQueue` offer-full / poll-empty | Confirmed as a real store-buffering outcome (jcstress log: 21,637,379 of 204,368,821 samples, 10.59%). Reported in the queue family; the documentation says `offer` fails "likely due to reaching the queue capacity", so it is not counted as a contract violation. | `out/logs/jcstress.*.log`; `SimpleQueue` Javadoc lines 33–34. |
| F2 `UnicastSubject`: `hasObservers()` stays true and the observer stays referenced after `dispose()` raced with `subscribe()` | Confirmed: BUG-JMM-SB. `subscribeActual` publishes the observer with `lazySet` (line 287, comment "full barrier in drain") and then reads `disposed`; `dispose()` writes `disposed` and clears `downstream`. The sibling `UnicastProcessor` uses a volatile `set` at the same place (line 482). | Source lines 284–291, 448–453, 537–549; jcstress logs (18,957 of 141,764,209 and 158,744 of 44,210,708 samples); `herd/UnicastSubjectStaleObserver.java.litmus` (Sometimes) and the volatile-set twin (Never). |
| F3 `SpscLinkedArrayQueue.size()` returns −1 | Confirmed: BUG-SC, minor. `offer` stores the element before the producer index; a `poll` in between makes the consumer index larger than the producer index. | Source lines 99–103, 140–148, 204–221. |
| C1 growing `ArrayList` read racily in `ReplaySubject` / `VolatileSizeArrayList` | Not verified (the checker cannot see inside `Arrays.copyOf`); kept as an unverified candidate. | — |
