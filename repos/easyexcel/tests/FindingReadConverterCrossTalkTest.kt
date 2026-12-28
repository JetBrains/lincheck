// EasyExcel 4.0.3 — two readers that each register their own converter for Integer <- STRING cells start at the
// same time. The workbook-level read holder puts every custom converter into the process-wide default converter
// map (AbstractReadHolder.java:97-109, DefaultConverterLoader.java:180-191), so a reader can end up with the other
// reader's converter in place of its own.
import com.alibaba.excel.context.xlsx.DefaultXlsxReadContext
import com.alibaba.excel.converters.ConverterKeyBuild
import com.alibaba.excel.converters.DefaultConverterLoader
import com.alibaba.excel.enums.CellDataTypeEnum
import com.alibaba.excel.support.ExcelTypeEnum
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingReadConverterCrossTalkTest {
    companion object {
        private val TYPE: Class<*> = Int::class.javaObjectType // java.lang.Integer

        /** The library's own Integer <- STRING converter (IntegerStringConverter), captured before any run. */
        private val ORIGINAL = DefaultConverterLoader.loadDefaultReadConverter()[
            ConverterKeyBuild.buildKey(TYPE, CellDataTypeEnum.STRING)]

        init {
            warmUp()
        }
    }

    /** Puts the library's converter back into the process-wide map, so every invocation starts the same. */
    @Operation
    fun reset() {
        DefaultConverterLoader.loadDefaultReadConverter()[ConverterKeyBuild.buildKey(TYPE, CellDataTypeEnum.STRING)] =
            ORIGINAL
    }

    @Operation fun readA(): String = read("A")
    @Operation fun readB(): String = read("B")

    /**
     * Builds the read context of an xlsx reader that registered a converter tagged [tag]
     * (ExcelAnalyserImpl.java:81, AnalysisContextImpl.java:59-61) and returns the tag of the converter
     * its workbook holder will use for Integer <- STRING cells.
     */
    private fun read(tag: String): String {
        val context = DefaultXlsxReadContext(
            readWorkbookWith(TagConverter(tag, TYPE, CellDataTypeEnum.STRING)), ExcelTypeEnum.XLSX)
        return tagOf(context.readWorkbookHolder().converterMap(), ConverterKeyBuild.buildKey(TYPE, CellDataTypeEnum.STRING))
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingReadConverterCrossTalkTest::reset) }
                parallel {
                    thread { actor(FindingReadConverterCrossTalkTest::readA) }
                    thread { actor(FindingReadConverterCrossTalkTest::readB) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
