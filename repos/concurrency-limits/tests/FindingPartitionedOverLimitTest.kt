// concurrency-limits 0.5.4 — AbstractPartitionedLimiter with a global limit of 1 and one partition "a" (100%).
// Two requests of partition "a" arrive at the same time. Run one after the other, the first is admitted and the
// second is rejected (the global limit is reached and so is the partition's limit of 1).
// Suspicion: acquire() checks getInflight() >= getLimit() and increments the in-flight count only later in
// createListener(), so both requests can pass the check and both are admitted.
import com.netflix.concurrency.limits.limit.SettableLimit
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPartitionedOverLimitTest {
    private val limiter = PartitionedBuilder()
        .partitionResolver(IdentityResolver())
        .partition("a", 1.0)
        .limit(SettableLimit.startingAt(1))
        .nanoClock(ConstClock())
        .metricRegistry(NoopRegistry())
        .build()

    @Operation fun acquire(): Boolean = limiter.acquire("a").isPresent

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingPartitionedOverLimitTest::acquire) }
                    thread { actor(FindingPartitionedOverLimitTest::acquire) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
