// EasyExcel 4.0.3 — the write twin of FindingReadConverterCrossTalkTest: two writers that each register their own
// converter for Integer fields start at the same time. The workbook-level write holder puts every custom converter
// into the process-wide default write converter map (AbstractWriteHolder.java:224-235,
// DefaultConverterLoader.java:162-164), so a writer can end up with the other writer's converter.
import com.alibaba.excel.converters.ConverterKeyBuild
import com.alibaba.excel.converters.DefaultConverterLoader
import com.alibaba.excel.enums.CellDataTypeEnum
import com.alibaba.excel.write.metadata.holder.WriteWorkbookHolder
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingWriteConverterCrossTalkTest {
    companion object {
        private val TYPE: Class<*> = Int::class.javaObjectType // java.lang.Integer

        /** The library's own Integer write converter (IntegerNumberConverter), captured before any run. */
        private val ORIGINAL = DefaultConverterLoader.loadDefaultWriteConverter()[ConverterKeyBuild.buildKey(TYPE)]

        init {
            warmUp()
        }
    }

    /** Puts the library's converter back into the process-wide map, so every invocation starts the same. */
    @Operation
    fun reset() {
        DefaultConverterLoader.loadDefaultWriteConverter()[ConverterKeyBuild.buildKey(TYPE)] = ORIGINAL
    }

    @Operation fun writeA(): String = write("A")
    @Operation fun writeB(): String = write("B")

    /**
     * Builds the workbook holder of a writer that registered a converter tagged [tag] (WriteContextImpl.java:107)
     * and returns the tag of the converter it will use for Integer fields (AbstractExcelWriteExecutor.java:313-315).
     */
    private fun write(tag: String): String {
        val holder = WriteWorkbookHolder(writeWorkbookWith(TagConverter(tag, TYPE, CellDataTypeEnum.NUMBER)))
        return tagOf(holder.converterMap(), ConverterKeyBuild.buildKey(TYPE))
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingWriteConverterCrossTalkTest::reset) }
                parallel {
                    thread { actor(FindingWriteConverterCrossTalkTest::writeA) }
                    thread { actor(FindingWriteConverterCrossTalkTest::writeB) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
