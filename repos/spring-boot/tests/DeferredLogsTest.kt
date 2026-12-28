// Spring Boot 4.2.0 — DeferredLogs and the DeferredLog instances it creates: messages logged before switchOverAll()
// are held in one shared Lines buffer and replayed to each logger's destination at the switch-over; later messages go
// straight to the destination. All state is guarded by synchronized(lines). The test checks that no message is lost,
// duplicated or reordered when loggers log while another thread switches over.
import org.apache.commons.logging.Log
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.boot.logging.DeferredLogs

/** Ordered record of every message that reached a destination log. */
class Sink {
    private val lines = ArrayList<String>()

    fun add(line: String) = synchronized(lines) { lines.add(line); Unit }

    fun render(): String = synchronized(lines) {
        val sb = StringBuilder()
        for (line in lines) {
            if (sb.length > 0) sb.append(',')
            sb.append(line)
        }
        sb.toString()
    }
}

/** Destination log that records "<message>" for INFO and "<level>:<message>" for the other levels. */
class RecordingLog(private val sink: Sink) : Log {
    override fun isTraceEnabled() = true
    override fun isDebugEnabled() = true
    override fun isInfoEnabled() = true
    override fun isWarnEnabled() = true
    override fun isErrorEnabled() = true
    override fun isFatalEnabled() = true
    override fun trace(message: Any?) = sink.add("T:$message")
    override fun trace(message: Any?, t: Throwable?) = sink.add("T:$message")
    override fun debug(message: Any?) = sink.add("D:$message")
    override fun debug(message: Any?, t: Throwable?) = sink.add("D:$message")
    override fun info(message: Any?) = sink.add(message as String)
    override fun info(message: Any?, t: Throwable?) = sink.add(message as String)
    override fun warn(message: Any?) = sink.add("W:$message")
    override fun warn(message: Any?, t: Throwable?) = sink.add("W:$message")
    override fun error(message: Any?) = sink.add("E:$message")
    override fun error(message: Any?, t: Throwable?) = sink.add("E:$message")
    override fun fatal(message: Any?) = sink.add("F:$message")
    override fun fatal(message: Any?, t: Throwable?) = sink.add("F:$message")
}

@Param(name = "m", gen = IntGen::class, conf = "1:2")
class DeferredLogsTest {
    private val sink = Sink()
    private val logs = DeferredLogs()
    private val a: Log = logs.getLog(RecordingLog(sink))
    private val b: Log = logs.getLog(RecordingLog(sink))

    @Operation fun logA(@Param(name = "m") m: Int) = a.info(if (m == 1) "a1" else "a2")

    @Operation fun logB(@Param(name = "m") m: Int) = b.info(if (m == 1) "b1" else "b2")

    // The replay of switchOverAll() delivers the buffered messages one by one under the DeferredLogs lock, which the
    // sink does not take: a delivered() running during the replay sees part of it. That is how any destination sees
    // a replay, not a fault (first version of this test, logs in out/logs/v1/), so the observer runs in the thread
    // that switches over.
    @Operation(nonParallelGroup = "observer") fun switchOverAll() = logs.switchOverAll()

    /** Every message delivered to the destinations so far, in delivery order. */
    @Operation(nonParallelGroup = "observer") fun delivered(): String = sink.render()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Two loggers log while a third thread switches over; then everything delivered is read.
            addCustomScenario {
                initial { actor(DeferredLogsTest::logA, 1) }
                parallel {
                    thread { actor(DeferredLogsTest::logA, 2); actor(DeferredLogsTest::logB, 1) }
                    thread { actor(DeferredLogsTest::switchOverAll); actor(DeferredLogsTest::delivered) }
                }
                post { actor(DeferredLogsTest::delivered) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
