// Verifier's reproduction of F1 (dataease @ 22b2fe0, io.dataease.exportCenter.manage.ExportTaskExecutionService):
// an export task cancelled while it waits in the pool's queue is never drained. No concurrency is needed: each
// method asserts the documented outcome and fails.
//
// Contract, ExportTaskExecutionService.java:20-21: the service "submits, registers, looks up and removes execution
// handles ... after the task has really exited, the wrapper removes the handle"; line 107, drainCompleted() "returns
// the taskIds that have ended and been removed, for the caller to push status and clean up".
//
// plain():   no Lincheck. (a) ManualPool (tests/ExportSupport.kt), one thread: submit, cancel, run the queue, drain.
//            (b) the service's own init() pool, a real ThreadPoolExecutor with one worker: export 1 holds the worker,
//            export 2 waits in the queue and is cancelled, then the pool finishes and terminates, then drain.
// classic(): scenario (a) under Lincheck's classic checker.
import io.dataease.exportCenter.manage.ExportTaskExecutionService
import org.jetbrains.lincheck.Lincheck
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class QueuedCancelRun(val drained: List<String>, val active: Int, val expected: List<String>, val text: String) {
    val documented: Boolean get() = drained == expected && active == 0
}

/** One thread, the pool's worker played by ManualPool.runQueued(). */
fun manualPoolRun(): QueuedCancelRun {
    val pool = ManualPool()
    val service = ExportSupport.service(pool)
    service.submit("2", Runnable { })
    val cancelled = service.cancel("2")
    val ran = pool.runQueued()
    val drained = service.drainCompleted().sorted()
    val handle = service.get("2")
    val text = "[ManualPool] cancel(2)=$cancelled ran=$ran drainCompleted()=$drained activeCount()=${service.activeCount()} " +
        "handle2.state=${handle?.state} handle2.exited=${handle?.exited} future2.isCancelled=${handle?.future?.isCancelled}"
    return QueuedCancelRun(drained, service.activeCount(), listOf("2"), text)
}

/** The service's own ThreadPoolExecutor (init()), with one worker so that export 2 has to wait in the queue. */
fun realPoolRun(): QueuedCancelRun {
    val service = ExportTaskExecutionService()
    // The @Value defaults (10, 10, 100, 600) need Spring; one worker makes the second export queue.
    for ((name, value) in listOf("core" to 1, "max" to 1, "queueSize" to 100, "keepAliveSeconds" to 600)) {
        ExportTaskExecutionService::class.java.getDeclaredField(name).apply { isAccessible = true }.setInt(service, value)
    }
    service.init()
    val pool = ExportTaskExecutionService::class.java.getDeclaredField("executor")
        .apply { isAccessible = true }.get(service) as ThreadPoolExecutor
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    service.submit("1", Runnable { started.countDown(); release.await() })
    started.await()                                   // the only worker runs export 1
    service.submit("2", Runnable { })                 // export 2 waits in the queue
    val queuedBefore = pool.queue.size
    val state2 = service.get("2").state
    val cancelled = service.cancel("2")
    release.countDown()
    pool.shutdown()
    val terminated = pool.awaitTermination(30, TimeUnit.SECONDS)
    val drained = service.drainCompleted().sorted()
    val handle = service.get("2")
    val text = "[ThreadPoolExecutor core=max=1] queue=$queuedBefore state2BeforeCancel=$state2 cancel(2)=$cancelled " +
        "poolTerminated=$terminated completedTasks=${pool.completedTaskCount} drainCompleted()=$drained " +
        "activeCount()=${service.activeCount()} handle2.state=${handle?.state} handle2.exited=${handle?.exited} " +
        "future2.isCancelled=${handle?.future?.isCancelled}; second drainCompleted()=${service.drainCompleted()}"
    return QueuedCancelRun(drained, service.activeCount(), listOf("1", "2"), text)
}

class VerifyExportQueuedCancelTest {
    @Test fun plain() {
        val runs = listOf(manualPoolRun(), realPoolRun())
        runs.forEach { println("RUN ${it.text}") }
        check(runs.all { it.documented }) {
            "a cancelled queued export is never drained: " + runs.joinToString { "drained=${it.drained} (expected ${it.expected}) active=${it.active}" }
        }
    }

    @Test fun classic() {
        println("WARM-UP ${manualPoolRun().text}")
        Lincheck.runConcurrentTest(10) {
            val r = manualPoolRun()
            check(r.documented) { "a cancelled queued export is never drained: ${r.text}" }
        }
    }
}
