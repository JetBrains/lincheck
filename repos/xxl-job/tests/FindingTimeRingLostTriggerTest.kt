// xuxueli/xxl-job @ 693d276 — JobScheduleHelper's time ring (xxl-job-admin): a job that the schedule thread pushes
// into the ring while the ring thread takes out the same second is never triggered, and the ring thread's beat can
// throw ConcurrentModificationException and drop a job pushed before the beat.
//
// pushTimeRing gets the second's list from the ConcurrentHashMap (computeIfAbsent, JobScheduleHelper.java:304-306)
// and adds the job to it afterwards, outside the map (line 309). The ring thread removes the list from the map
// (line 221) and streams it (line 224). Nothing orders the add against the remove and the stream.
import com.xxl.job.admin.business.scheduler.thread.JobScheduleHelper
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingTimeRingLostTriggerTest {
    private val helper = JobScheduleHelper()
    private val ringData = ringDataOf(helper)

    /** The schedule thread pushes [jobId], which fires in second 10, into the ring (line 134). */
    @Operation(nonParallelGroup = "schedule")
    fun push(jobId: Int) {
        PUSH_TIME_RING.invoke(helper, RING_SECOND, jobId)
    }

    /** The ring thread's beat at second [nowSecond]: the jobs it triggers, or `error: …` (it then triggers none). */
    @Operation(nonParallelGroup = "ring")
    fun beat(nowSecond: Int): String = ringBeat(ringData, nowSecond)

    // Job 3 is already in second 10. The schedule thread pushes job 2 into second 10 while the ring thread beats at
    // second 10; the beat at second 11 then looks at second 10 again (the "compensation" of lines 220-221).
    // Sequentially: beat(10) = [3, 2] and beat(11) = [], or beat(10) = [3] and beat(11) = [2].
    private fun options(): LincheckSettings {
        warmUp()
        return LincheckSettings {
            modelChecking {
                loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }
            }
            scenarioGeneration {
                randomScenarios = 0
                invocationsPerScenario = 5000
                minimizeFailedScenario = false
                addCustomScenario {
                    initial { actor(FindingTimeRingLostTriggerTest::push, 3) }
                    parallel {
                        thread { actor(FindingTimeRingLostTriggerTest::push, 2) }
                        thread { actor(FindingTimeRingLostTriggerTest::beat, 10) }
                    }
                    post { actor(FindingTimeRingLostTriggerTest::beat, 11) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
