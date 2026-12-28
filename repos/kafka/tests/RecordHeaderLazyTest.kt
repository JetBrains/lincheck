// Apache Kafka 4.4.0 (kafka-clients) — org.apache.kafka.common.header.internals.RecordHeader:
// key() and value() deserialize lazily from ByteBuffers with hand-rolled double-checked locking;
// `key`, `value` and `valueBuffer` are volatile, `keyBuffer` is a plain field read and cleared under the lock
// (RecordHeader.java:27-30, 43-65).
//
// Contract, ConsumerRecord Javadoc (ConsumerRecord.java:49-51): "each individual Header instance is read
// thread-safe; that is, it is safe for multiple threads to read the same header's key or value concurrently
// as long as no thread modifies it."
// One header, built from buffers before the threads start (as the consumer builds it from the fetched record),
// then read concurrently; every read must return the decoded key / value.
import org.apache.kafka.common.header.internals.RecordHeader
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.nio.ByteBuffer

class RecordHeaderLazyTest {
    companion object {
        // The key buffer is array-backed, the value buffer is a read-only view: Utils.toArray then copies with
        // ByteBuffer.get instead of System.arraycopy on an array the checker has never seen (see RESULT.md, Notes).
        private fun newHeader() = RecordHeader(
            ByteBuffer.wrap(byteArrayOf(107)),                          // "k"
            ByteBuffer.wrap(byteArrayOf(118, 49)).asReadOnlyBuffer(),   // "v1"
        )

        private fun decode(bytes: ByteArray?): String =
            if (bytes == null) "null" else String(bytes, Charsets.ISO_8859_1)

        init {
            // Load and initialize every class the operations use (Utils with its logger, charsets)
            // before the checker starts, and check the sequential behaviour on the way.
            val header = newHeader()
            check(header.key() == "k" && header.key() == "k")
            check(decode(header.value()) == "v1" && decode(header.value()) == "v1")
        }
    }

    private val header = newHeader()

    @Operation fun key(): String = header.key()
    @Operation fun value(): String = decode(header.value())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(RecordHeaderLazyTest::key); actor(RecordHeaderLazyTest::value) }
                    thread { actor(RecordHeaderLazyTest::key); actor(RecordHeaderLazyTest::value) }
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(RecordHeaderLazyTest::value); actor(RecordHeaderLazyTest::key) }
                    thread { actor(RecordHeaderLazyTest::key); actor(RecordHeaderLazyTest::value) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
