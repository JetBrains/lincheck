// ThingsBoard master @03fddb46 — TbMsgPackProcessingContext: the consumer commits a pack although one of its
// messages failed. onFailure() decrements the pending count (TbMsgPackProcessingContext.java:83) before it puts the
// message into failedMap (line 84); the last callback opens the latch (line 88), and the consumer finds both
// pendingMap and failedMap empty: TbRuleEngineProcessingResult.isSuccess() is true (TbRuleEngineProcessingResult.java:30).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPackCommitsFailedMessageTest {
    companion object {
        init { warmUpPack() }
    }

    private val pack = Pack()

    @Operation fun success(i: Int) = pack.success(i)
    @Operation fun failure(i: Int) = pack.failure(i)
    @Operation fun analyze(): String = pack.analyze()

    // A pack of two messages: one rule-engine thread fails message 0, another completes message 1, and the consumer
    // thread checks the pack. In every order the consumer sees "in flight" or "retry failed=[0]", never "commit".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingPackCommitsFailedMessageTest::failure, 0) }
                    thread { actor(FindingPackCommitsFailedMessageTest::success, 1) }
                    thread { actor(FindingPackCommitsFailedMessageTest::analyze) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
