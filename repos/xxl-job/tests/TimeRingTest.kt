// xuxueli/xxl-job @ 693d276 — JobScheduleHelper's time ring (xxl-job-admin): the schedule thread pushes pre-read jobs
// into ringData (pushTimeRing, JobScheduleHelper.java:302-311), the ring thread takes them out once per second
// (lines 214-231). Random scenarios; one schedule thread and one ring thread, as start() creates (lines 52, 199).
import com.xxl.job.admin.business.scheduler.thread.JobScheduleHelper
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "job", gen = IntGen::class, conf = "2:3")
@Param(name = "second", gen = IntGen::class, conf = "10:11")
class TimeRingTest {
    private val helper = JobScheduleHelper()
    private val ringData = ringDataOf(helper)

    /** The schedule thread pre-reads [jobId], which fires in second 10, and pushes it into the ring (line 134). */
    @Operation(nonParallelGroup = "schedule")
    fun push(@Param(name = "job") jobId: Int) {
        PUSH_TIME_RING.invoke(helper, RING_SECOND, jobId)
    }

    /** The ring thread's beat at second [nowSecond]: the jobs it triggers. */
    @Operation(nonParallelGroup = "ring")
    fun beat(@Param(name = "second") nowSecond: Int): String = ringBeat(ringData, nowSecond)

    private fun options(): LincheckSettings {
        warmUp()
        return LincheckSettings {
            modelChecking {
                loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }
            }
            scenarioGeneration {
                randomScenarios = 8
                invocationsPerScenario = 1000
                threads = 2
                operationsPerThread = 2
                operationsBefore = 1
                operationsAfter = 1
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
