// Flink 2.3.1 (flink-runtime) — TaskMailboxImpl: put() of an urgent mail from a thread that is not the
// mailbox thread reads the mailbox thread's private `batch` deque without any lock (TaskMailboxImpl.java:318,
// `Mail peek = batch.peek();`, evaluated before the `isMailboxThread()` check of line 319).
// The mailbox thread changes `batch` without the lock (putFirst into the batch, line 326; createBatch, lines
// 193-196, which moves mails into it at lines 262-275). When it adds the 17th mail, java.util.ArrayDeque replaces its 17-slot array by a 36-slot one and
// moves `head` from 16 to 35 (ArrayDeque.grow). A reader that loaded the old array and then the new `head`
// indexes the 17-slot array at 35: ArrayIndexOutOfBoundsException, thrown out of TaskMailbox.put(), which the
// interface allows from any thread ("Mails can be added from any thread.", TaskMailbox.java:176).
//
// The program: the calling thread is the mailbox thread (TaskMailboxImpl() binds Thread.currentThread()).
// It puts 16 normal mails and moves them into the batch with createBatch() (16 of the 17 slots used).
// Then a second thread puts an urgent mail while the mailbox thread puts an urgent mail of its own, which goes
// straight into the batch (lines 319-326) and makes it grow.
// Expected: both puts return, 18 mails in the mailbox: "ok ok 18".
import org.apache.flink.api.common.operators.MailboxExecutor
import org.apache.flink.streaming.runtime.tasks.mailbox.Mail
import org.apache.flink.streaming.runtime.tasks.mailbox.TaskMailboxImpl
import org.apache.flink.util.function.ThrowingRunnable
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

private fun newMail(urgent: Boolean, id: Int): Mail = Mail(
    if (urgent) MailboxExecutor.MailOptions.urgent() else MailboxExecutor.MailOptions.options(),
    ThrowingRunnable<Exception> { },
    0,
    "mail %s",
    id,
)

/** Returns "<mailbox thread's put> <other thread's put> <size>"; "ok" or the simple name of the exception thrown. */
fun putUrgentDuringBatchGrow(): String {
    val mailbox = TaskMailboxImpl()
    var i = 0
    while (i < 16) {
        mailbox.put(newMail(false, i))
        i++
    }
    mailbox.createBatch()
    val urgentFromOther = newMail(true, 100)
    val urgentFromMailbox = newMail(true, 101)
    var other = "none"
    val producer = thread {
        other = try {
            mailbox.put(urgentFromOther); "ok"
        } catch (e: RuntimeException) {
            e.javaClass.simpleName
        }
    }
    val own = try {
        mailbox.put(urgentFromMailbox); "ok"
    } catch (e: RuntimeException) {
        e.javaClass.simpleName
    }
    producer.join()
    return "$own $other ${mailbox.size()}"
}

class FindingMailboxPutUrgentDuringBatchGrowTest {
    private fun checkAll(model: Model) {
        val e = explore(model, invocations = 20_000) { putUrgentDuringBatchGrow() }
        println("MODEL $model")
        println(e)
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exception, see above" }
        check(e.distinctValues == setOf("ok ok 18")) { "outcomes ${e.distinctValues}; expected only 'ok ok 18'" }
    }

    // The first classic run (20 000 invocations, default loop settings) printed thousands of "Cannot reproduce the
    // interleaving" warnings and timed out (out/logs/first-run/): the program runs bounded loops (16 puts,
    // createBatch's move loop, ArrayDeque.grow's 19-slot clearing loop), probably cut by the classic checker's loop
    // heuristics into forced thread switches (GUIDE-RUN3 §6). Loops of up to 100 iterations now run without one.
    @Test fun classic() = Lincheck.runConcurrentTest(
        5_000,
        LincheckSettings { modelChecking { loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 } } },
    ) {
        val outcome = putUrgentDuringBatchGrow()
        check(outcome == "ok ok 18") { "outcome '$outcome'; expected 'ok ok 18'" }
    }
    @Test fun sc() = checkAll(Model.SC)
    @Test fun jmm() = checkAll(Model.JMM)
}
