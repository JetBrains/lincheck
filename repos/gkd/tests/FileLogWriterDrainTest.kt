// gkd-kit/gkd @301e7e0a — li.gkd.app.logging.FileLogWriter: concurrent append() against the worker thread that drains
// the bounded queue into the log file, with eviction and drops (see Support.kt for the programs and the checks).
//
// "slots": a queue of one entry. T1 appends DEBUG <d1>, INFO <i1>; T2 appends ERROR <e1>, DEBUG <d2>.
// "bytes": a byte budget of 256 for entries of 163-164 bytes. T1 appends INFO <i1> (large), DEBUG <d1>;
//          T2 appends ERROR <e1> (large), which must evict <d1> and then <i1> to fit.
// Property of every execution: no entry is lost or written twice (written + dropped + still queued = appended),
// each thread's entries keep their order in the file, ERROR <e1> is never dropped, loss summaries add up.
// Control, under every checker: some execution of "slots" drops an entry (the check `dropped == 0` must be caught).
// It shows that executions complete and reach the eviction and drop paths of append() (FileLogWriter.kt:99-122).
//
// All three checkers run the lambda form of Lincheck.runConcurrentTest with ignoringJdkIo() (Support.kt): the first
// version (out/logs/first-run/) explored the JDK date formatting and file streams too, and timed out under all three.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckAssertionError
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FileLogWriterDrainTest {
    private fun slots(path: String) = program(path, slotsLimits(), slotsFirst(), slotsSecond(), setOf("e1"))
    private fun bytes(path: String) = program(path, bytesLimits(), bytesFirst(), bytesSecond(), setOf("e1"))

    private fun runAll(settings: LincheckSettings, name: String, control: Int, slots: Int, bytes: Int) {
        val path = logDirFor(name)
        warmUp(path)
        var t = System.nanoTime()
        fun lap(): Long = ((System.nanoTime() - t) / 1_000_000).also { t = System.nanoTime() }
        var controlCaught = false
        try {
            Lincheck.runConcurrentTest(control, settings) {
                val r = slots(path)
                check(r.dropped == 0L) { "control: $r" }
            }
        } catch (e: LincheckAssertionError) {
            val report = e.toString()
            println("control (an execution with a drop), failure after ${lap()} ms:\n" +
                report.lineSequence().take(6).joinToString("\n"))
            // Only the control's own check counts; a hang or a checker error is not the expected execution.
            controlCaught = "control: Run(" in report
        }
        check(controlCaught) { "control: no execution with a drop reported in $control invocations (see above)" }
        Lincheck.runConcurrentTest(slots, settings) {
            val r = slots(path)
            check(r.problems.isEmpty()) { "slots: $r" }
        }
        println("slots: $slots invocations, no problem (${lap()} ms)")
        Lincheck.runConcurrentTest(bytes, settings) {
            val r = bytes(path)
            check(r.problems.isEmpty()) { "bytes: $r" }
        }
        println("bytes: $bytes invocations, no problem (${lap()} ms)")
    }

    @Test fun classic() = runAll(ignoringJdkIo(), "drain-classic", control = 100, slots = 150, bytes = 100)
    @Test fun sc() = runAll(ignoringJdkIo().model(Model.SC), "drain-sc", control = 30, slots = 40, bytes = 30)
    @Test fun jmm() = runAll(ignoringJdkIo().model(Model.JMM), "drain-jmm", control = 30, slots = 40, bytes = 30)
}
