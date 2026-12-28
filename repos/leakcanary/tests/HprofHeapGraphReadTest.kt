// LeakCanary main @7534888 (unreleased) — shark.HprofHeapGraph read from several threads. Since commit 91f6932f
// (2026-07-29) the graph is documented as readable "from several threads at the same time: the index is read only,
// and the object record cache and the reader that fills it are both thread safe" (HprofHeapGraph.kt:31-34).
// A record read goes through the synchronized LruCache (shark.internal.LruCache) and, on a miss, through
// RandomAccessHprofReader.readRecord, which borrows a Buffer + HprofRecordReader pair from a ConcurrentLinkedQueue
// pool (RandomAccessHprofReader.kt:40-73), reads the bytes from the CancelableSourceProvider/ByteArraySourceProvider
// source and puts the parsed record into the cache.
//
// The heap dump is written once, in memory, with shark's own HprofWriter (three Holder instances, value 10 + k,
// next = holder (k + 1) % 3); the graph is indexed per invocation in the test's constructor. The record cache holds
// a single record (INTERNAL_LRU_CACHE_SIZE = 1, set before any graph is opened), so the reads keep evicting each
// other's records and go through the reader pool.
import okio.Buffer
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import shark.ByteArraySourceProvider
import shark.CancelSignal
import shark.GcRoot
import shark.HprofHeader
import shark.HprofHeapGraph
import shark.HprofHeapGraph.Companion.openHeapGraph
import shark.HprofRecord.HeapDumpRecord.GcRootRecord
import shark.HprofRecord.HeapDumpRecord.ObjectRecord.ClassDumpRecord
import shark.HprofRecord.HeapDumpRecord.ObjectRecord.ClassDumpRecord.FieldRecord
import shark.HprofRecord.HeapDumpRecord.ObjectRecord.InstanceDumpRecord
import shark.HprofRecord.LoadClassRecord
import shark.HprofRecord.StringRecord
import shark.HprofVersion
import shark.HprofWriter
import shark.PrimitiveType
import shark.ValueHolder.IntHolder
import shark.ValueHolder.ReferenceHolder

/** A tiny JDK heap dump: java.lang.Object, a class Holder(value: int, next: Holder) and three Holder instances. */
object TinyHeapDump {
    const val HOLDER = "Holder"
    val holderIds = longArrayOf(100, 101, 102)
    val bytes: ByteArray = write()

    private fun write(): ByteArray {
        val sink = Buffer()
        val header = HprofHeader(heapDumpTimestamp = 0L, version = HprofVersion.JDK_6, identifierByteSize = 4)
        HprofWriter.openWriterFor(sink, header).use { writer ->
            writer.write(StringRecord(1, "java.lang.Object"))
            writer.write(StringRecord(2, HOLDER))
            writer.write(StringRecord(3, "value"))
            writer.write(StringRecord(4, "next"))
            writer.write(LoadClassRecord(1, 10, 1, 1))
            writer.write(LoadClassRecord(2, 11, 1, 2))
            writer.write(
                ClassDumpRecord(
                    id = 10, stackTraceSerialNumber = 1, superclassId = 0, classLoaderId = 0, signersId = 0,
                    protectionDomainId = 0, instanceSize = 0, staticFields = emptyList(), fields = emptyList()
                )
            )
            writer.write(
                ClassDumpRecord(
                    id = 11, stackTraceSerialNumber = 1, superclassId = 10, classLoaderId = 0, signersId = 0,
                    protectionDomainId = 0, instanceSize = 8, staticFields = emptyList(),
                    fields = listOf(
                        FieldRecord(3, PrimitiveType.INT.hprofType),
                        FieldRecord(4, PrimitiveType.REFERENCE_HPROF_TYPE)
                    )
                )
            )
            writer.write(GcRootRecord(GcRoot.StickyClass(10)))
            writer.write(GcRootRecord(GcRoot.StickyClass(11)))
            for (k in 0..2) {
                val fieldValues = writer.valuesToBytes(listOf(IntHolder(10 + k), ReferenceHolder(holderIds[(k + 1) % 3])))
                writer.write(InstanceDumpRecord(id = holderIds[k], stackTraceSerialNumber = 1, classId = 11, fieldValues = fieldValues))
            }
        }
        return sink.readByteArray()
    }
}

@Param(name = "k", gen = IntGen::class, conf = "0:2")
class HprofHeapGraphReadTest {
    // A non-NEVER signal, as RealHeapAnalysisJob passes one: the source is then wrapped in a CancelableSourceProvider.
    private val graph = ByteArraySourceProvider(TinyHeapDump.bytes).openHeapGraph(cancelSignal = CancelSignal { null })

    private fun valueOf(objectId: Long): Int =
        graph.findObjectById(objectId).asInstance!![TinyHeapDump.HOLDER, "value"]!!.value.asInt!!

    /** Reads one record: holder k. */
    @Operation fun value(@Param(name = "k") k: Int): Int = valueOf(TinyHeapDump.holderIds[k])

    /** Reads two records: holder k, then the holder its `next` field points to. */
    @Operation fun nextValue(@Param(name = "k") k: Int): Int {
        val next = graph.findObjectById(TinyHeapDump.holderIds[k]).asInstance!![TinyHeapDump.HOLDER, "next"]!!
            .value.asObjectId!!
        return valueOf(next)
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 5
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Both threads miss the cache twice and read through two pooled record readers at the same time.
            addCustomScenario {
                parallel {
                    thread { actor(HprofHeapGraphReadTest::nextValue, 0) }
                    thread { actor(HprofHeapGraphReadTest::nextValue, 1) }
                }
                post { actor(HprofHeapGraphReadTest::value, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Static, read when a graph is opened: set once, before the first graph.
            HprofHeapGraph.INTERNAL_LRU_CACHE_SIZE = 1
            // Reads the dump once, single threaded and outside the checked executions: the expected values, and the
            // classes the reads use are loaded before the first execution.
            ByteArraySourceProvider(TinyHeapDump.bytes).openHeapGraph().use { graph ->
                val values = TinyHeapDump.holderIds.map { id ->
                    graph.findObjectById(id).asInstance!![TinyHeapDump.HOLDER, "value"]!!.value.asInt!!
                }
                check(values == listOf(10, 11, 12)) { "unexpected values $values" }
            }
        }
    }
}
