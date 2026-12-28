# Lead verification — reactor/reactor-core 3.8.8

Checked on 2026-11-18 against the agent's `RESULT.md`, the tests, the logs and the sources.

| Agent finding | Lead verdict | What was re-checked |
|---|---|---|
| F1 `SpscArrayQueue` (behind `Queues.get(n)`) offer-full / poll-empty | Confirmed real (jcstress: 1.26% at capacity 8, 8.11% at capacity 2); no documentation promises more than `java.util.Queue`; goes into the queue family table. | jcstress logs. |
| F2 `SinkManyBestEffort`: a subscriber arriving during `tryEmitError` gets `onComplete` | Accepted as reported: BUG-SC, known upstream (open PR #4480 of 2026-11-12, checked through the GitHub API). | Upstream PR title; not re-derived. |
| F3 `Sinks.many().unicast().onBackpressureError()`: `tryEmitNext`/`tryEmitComplete` throw `NullPointerException` when the subscriber cancels or subscribes concurrently | Confirmed: BUG-SC. `subscribe` moves the state to SUBSCRIBED before storing `actual`; `cancel` moves it to CANCELLED before clearing `actual`; the emitters read state and `actual` in two steps. | Source lines 77–90, 99–104, 112–130, 166–180. |
| F4 `SpscArrayQueue.size()` returns −1 | Accepted: BUG-SC, low severity (same window as RxJava's). | Not re-derived. |
