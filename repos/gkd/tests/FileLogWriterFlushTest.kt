// gkd-kit/gkd @301e7e0a — li.gkd.app.logging.FileLogWriter.flush(): "Wait for entries and loss summaries accepted
// before this call; later traffic cannot starve it." (FileLogWriter.kt:144-147).
//
// T1 appends INFO <a1> and calls flush(); when flush returns, <a1> must be in the log file. T2 appends <b1>, <b2>.
// The queue holds 16 entries, so nothing is dropped. The checks of Support.kt (nothing lost, order kept) apply too.
//
// flush() waits with TimeUnit.timedWait(lock, remaining) inside synchronized(lock) (FileLogWriter.kt:149-161):
// a timed Object.wait. On a JVM it releases the monitor while it waits, so the worker can finish the batch.
// The checkers of this kit return from a timed wait at once without releasing the monitor (ToolGapTimedWaitTest),
// so this test shows whether the flush barrier can be checked at all with this Lincheck build.
// Same settings as FileLogWriterDrainTest (ignoringJdkIo(), Support.kt).
import li.gkd.app.logging.LogLevel
import li.gkd.app.logging.LogLimits
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FileLogWriterFlushTest {
    private fun flushProgram(path: String) = program(
        path,
        LogLimits(queueEntries = 16, queueBytes = 4096, entryBytes = 256, fileBytes = 65536, totalBytes = 65536),
        listOf(Line(LogLevel.INFO, "a1")),
        listOf(Line(LogLevel.INFO, "b1"), Line(LogLevel.INFO, "b2")),
        mustSurvive = setOf("a1", "b1", "b2"),
        flushFirst = true,
    )

    private fun prepare(name: String): String {
        val path = logDirFor(name)
        warmUp(path)
        val native = flushProgram(path)
        check(native.problems.isEmpty()) { "on real threads: $native" }
        return path
    }

    private fun runFlush(settings: LincheckSettings, name: String, invocations: Int) {
        val path = prepare(name)
        Lincheck.runConcurrentTest(invocations, settings) {
            val r = flushProgram(path)
            check(r.problems.isEmpty()) { "flush: $r" }
        }
        println("flush: $invocations invocations, no problem")
    }

    @Test fun classic() = runFlush(ignoringJdkIo(), "flush-classic", 100)
    @Test fun sc() = runFlush(ignoringJdkIo().model(Model.SC), "flush-sc", 30)
    @Test fun jmm() = runFlush(ignoringJdkIo().model(Model.JMM), "flush-jmm", 30)
}
