// EasyExcel 4.0.3 — two readers register converters for two different custom types at the same time. Both
// converters go into the process-wide default converter map, a plain java.util.HashMap
// (AbstractReadHolder.java:97-109, DefaultConverterLoader.java:60, 67-68). When the two keys fall into the same
// bucket, the unsynchronised HashMap.put of one reader can overwrite the other's new node, and that reader's own
// converter is gone: its cells of that type fail with "Converter not found" (ConverterUtils.java:172-178).
import com.alibaba.excel.context.xlsx.DefaultXlsxReadContext
import com.alibaba.excel.converters.Converter
import com.alibaba.excel.converters.ConverterKeyBuild
import com.alibaba.excel.converters.ConverterKeyBuild.ConverterKey
import com.alibaba.excel.converters.DefaultConverterLoader
import com.alibaba.excel.enums.CellDataTypeEnum
import com.alibaba.excel.support.ExcelTypeEnum
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingReadConverterLostPutTest {
    companion object {
        private val CANDIDATES: Array<Class<*>> = arrayOf(
            Any::class.java, Number::class.java, CharSequence::class.java, StringBuilder::class.java,
            StringBuffer::class.java, Thread::class.java, Runnable::class.java, Exception::class.java,
            RuntimeException::class.java, Error::class.java, Throwable::class.java, Void::class.java,
            Class::class.java, ClassLoader::class.java, Math::class.java, System::class.java, Runtime::class.java,
            java.lang.Iterable::class.java, java.lang.Comparable::class.java, Cloneable::class.java,
            AutoCloseable::class.java, java.lang.Enum::class.java, Process::class.java, Character::class.java,
            java.util.UUID::class.java, java.util.Optional::class.java, java.util.Random::class.java,
            java.net.URI::class.java, java.util.Locale::class.java, java.util.Currency::class.java,
            java.time.Duration::class.java, java.time.Instant::class.java, java.time.LocalTime::class.java,
            java.time.ZonedDateTime::class.java, java.time.Period::class.java, java.util.Calendar::class.java,
            java.util.TimeZone::class.java, java.util.regex.Pattern::class.java, java.nio.charset.Charset::class.java,
            java.io.File::class.java,
        )

        /**
         * The bucket of the key of [type] in the 64-slot table of the default read converter map
         * (37 entries, `new HashMap<>(54)`: MapUtils.java:72-73, capacity(40) = 54), with this JVM's real hash codes.
         */
        private fun bucket(type: Class<*>): Int {
            val h = ConverterKeyBuild.buildKey(type, CellDataTypeEnum.STRING).hashCode()
            return (h xor (h ushr 16)) and 63
        }

        /** Two custom types whose keys share a bucket in this JVM, so the scenario is one a real JVM can run. */
        private val PAIR: Array<Class<*>> = run {
            for (i in CANDIDATES.indices) for (j in i + 1 until CANDIDATES.size) {
                if (bucket(CANDIDATES[i]) == bucket(CANDIDATES[j])) return@run arrayOf(CANDIDATES[i], CANDIDATES[j])
            }
            arrayOf(CANDIDATES[0], CANDIDATES[1])
        }
        private val TYPE_A = PAIR[0]
        private val TYPE_B = PAIR[1]

        init {
            warmUp()
            println("FindingReadConverterLostPutTest: types ${TYPE_A.name} (bucket ${bucket(TYPE_A)}) and " +
                "${TYPE_B.name} (bucket ${bucket(TYPE_B)}) of the 64-slot read converter table")
        }
    }

    private var mapA: Map<ConverterKey, Converter<*>>? = null
    private var mapB: Map<ConverterKey, Converter<*>>? = null

    /** Removes both custom converters from the process-wide map, so every invocation starts the same. */
    @Operation
    fun reset() {
        val map = DefaultConverterLoader.loadDefaultReadConverter()
        map.remove(ConverterKeyBuild.buildKey(TYPE_A, CellDataTypeEnum.STRING))
        map.remove(ConverterKeyBuild.buildKey(TYPE_B, CellDataTypeEnum.STRING))
    }

    /** Reader A opens an xlsx workbook with a converter for its custom type A. */
    @Operation
    fun readA(): String {
        val map = open("A", TYPE_A)
        mapA = map
        return tagOf(map, ConverterKeyBuild.buildKey(TYPE_A, CellDataTypeEnum.STRING))
    }

    /** Reader B opens an xlsx workbook with a converter for its custom type B. */
    @Operation
    fun readB(): String {
        val map = open("B", TYPE_B)
        mapB = map
        return tagOf(map, ConverterKeyBuild.buildKey(TYPE_B, CellDataTypeEnum.STRING))
    }

    /** Reader A converts a STRING cell to its type A: the converter its holder finds. */
    @Operation fun convertA(): String = tagOf(mapA!!, ConverterKeyBuild.buildKey(TYPE_A, CellDataTypeEnum.STRING))

    /** Reader B converts a STRING cell to its type B. */
    @Operation fun convertB(): String = tagOf(mapB!!, ConverterKeyBuild.buildKey(TYPE_B, CellDataTypeEnum.STRING))

    private fun open(tag: String, type: Class<*>): Map<ConverterKey, Converter<*>> {
        val context = DefaultXlsxReadContext(
            readWorkbookWith(TagConverter(tag, type, CellDataTypeEnum.STRING)), ExcelTypeEnum.XLSX)
        return context.readWorkbookHolder().converterMap()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingReadConverterLostPutTest::reset) }
                parallel {
                    thread { actor(FindingReadConverterLostPutTest::readA) }
                    thread { actor(FindingReadConverterLostPutTest::readB) }
                }
                post {
                    actor(FindingReadConverterLostPutTest::convertA)
                    actor(FindingReadConverterLostPutTest::convertB)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
