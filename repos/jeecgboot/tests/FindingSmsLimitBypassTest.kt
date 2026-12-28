// jeecgboot/JeecgBoot @ 909c804 — org.jeecg.common.util.DySmsLimit.canSendSms, the per-IP SMS rate limiter
// ("the same IP may not send more than 5 SMS within 1 minute"): two concurrent requests read the same count and
// both are allowed, so a sixth SMS goes out within the minute.
import org.jeecg.common.util.DySmsLimit
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSmsLimitBypassTest {
    init {
        // The limiter is static. clearSendSmsCount (DySmsLimit.java:116-120) sets the IP's count to 0 and its window
        // start to now, so every execution starts inside a fresh one-minute window with no SMS sent.
        DySmsLimit.clearSendSmsCount(IP)
    }

    /**
     * One SMS request from [IP], as `LoginController.sms` (`/sys/sms`, line 374) and
     * `SysUserController.changePassword` (line 496) make it.
     */
    @Operation fun send(): Boolean = DySmsLimit.canSendSms(IP)

    // Four SMS already sent in this minute; two more requests arrive at the same time.
    // Sequentially the fifth request is allowed and the sixth refused (count 5 is not < MAX_MESSAGE_PER_MINUTE = 5).
    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            addCustomScenario {
                initial {
                    actor(FindingSmsLimitBypassTest::send)
                    actor(FindingSmsLimitBypassTest::send)
                    actor(FindingSmsLimitBypassTest::send)
                    actor(FindingSmsLimitBypassTest::send)
                }
                parallel {
                    thread { actor(FindingSmsLimitBypassTest::send) }
                    thread { actor(FindingSmsLimitBypassTest::send) }
                }
                post { actor(FindingSmsLimitBypassTest::send) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val IP = "10.0.0.7"

        init {
            // Class initialisation (the three ConcurrentHashMaps, the SLF4J logger) outside the analysed executions.
            DySmsLimit.clearSendSmsCount("10.0.0.1")
            DySmsLimit.canSendSms("10.0.0.1")
        }
    }
}
