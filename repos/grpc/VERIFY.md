# Lead verification — grpc/grpc-java 1.85.1

Checked on 2026-11-18 against the agent's `RESULT.md` (a scouting pass), the logs and the sources
(`grpc-core` from the sources jar; `OkHttpServerTransport.java` of tag `v1.85.1` from the agent's copy in `upstream/`).

| Agent candidate | Lead verdict | What was re-checked |
|---|---|---|
| F1 OkHttp server: the max-connection-idle timer closes a connection that has an active call | Confirmed: BUG-SC. `MaxConnectionIdleManager` keeps its state in plain fields and was written for the Netty transport, where the timer runs on the event loop. `OkHttpServerTransport` starts it with a shared `ScheduledExecutorService` (line 254) and calls `onTransportActive`/`onTransportIdle` from transport threads under its own lock (lines 464–467, 816–819, 1094–1097), which the timer task does not take. A `shutdownDelayed = true` written between the task's check and its `shutdownDelayed = false` is lost. | `MaxConnectionIdleManager.java` lines 39–110; the call sites in `OkHttpServerTransport.java`; log statuses (all three FAIL). The test drives the real class with a hand-written scheduler; `OkHttpServerTransport` itself was not run. |
| F2 OkHttp server: the idle timer is lost, an idle connection is never closed | Confirmed: BUG-SC, same root cause. `onTransportIdle` re-arms only when `shutdownFuture.isDone()`, which is false while the task body is still running; a task that has just seen `isActive == true` re-arms nothing either. | Same lines; log statuses (all three FAIL). The `isDone()` behaviour of the test's future follows `FutureTask` (state leaves `NEW` after the body returns). |
| F3 OkHttp server: a PING strike reset is lost | Confirmed: BUG-SC, low severity. `pingStrikes++` on the frame reader (line 958, outside the lock) against `resetCounters()` on a writing thread (lines 197–210). The client must already be sending early PINGs. | `KeepAliveEnforcer.java` lines 36–38, 58–81; call sites; log statuses (all three FAIL). |
| No tool gap | — | — |
