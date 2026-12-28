// Apache Kafka 4.4.0 (kafka-clients) — org.apache.kafka.common.TopicPartition.hashCode():
// the hash is cached in the plain field `hash` and the fast path reads that field twice
// (TopicPartition.java:51-52: `if (hash != 0) return hash;`).
// Contract: java.lang.Object.hashCode — "Whenever it is invoked on the same object more than once during an
// execution of a Java application, the hashCode method must consistently return the same integer".
// One TopicPartition, created before the threads start, two threads ask for its hash code.
import org.apache.kafka.common.TopicPartition
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class TopicPartitionHashTest {
    private val topicPartition = TopicPartition("t", 1)   // hashCode() == 31 * (31 + 1) + "t".hashCode() == 1108

    @Operation fun hash(): Int = topicPartition.hashCode()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(TopicPartitionHashTest::hash) }
                    thread { actor(TopicPartitionHashTest::hash) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
