// Checker behaviour check, not a library test: inside the analysed code every hashCode() call on an object that
// does not override it returns 0 (Injections.hashCodeDeterministic -> identityHashCodeDeterministic), also for
// objects created before the run, such as Class objects and enum constants. A key whose hashCode() is built from
// them hashes differently inside the run than when it was put into a map before the run, so the lookup misses.
// EasyExcel's ConverterKey (Class + CellDataTypeEnum) is such a key, and its default converter maps are filled in a
// static initialiser. Expected with the behaviour: "missing" under every checker, in the single-threaded part.
import com.alibaba.excel.converters.ConverterKeyBuild
import com.alibaba.excel.converters.DefaultConverterLoader
import com.alibaba.excel.enums.CellDataTypeEnum
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A key whose hash code is the identity hash code of a Class object. */
data class ClassKey(val type: Class<*>)

class ToolGapPreexistingKeyHashTest {
    companion object {
        /** Filled before any run, with the real identity hash code of java.lang.Integer. */
        private val PLAIN = java.util.HashMap<ClassKey, String>()

        init {
            PLAIN[ClassKey(Int::class.javaObjectType)] = "found"
            DefaultConverterLoader.loadDefaultReadConverter()
        }
    }

    /** A library-free lookup of a key put before the run. */
    @Operation fun plainLookup(): String = PLAIN[ClassKey(Int::class.javaObjectType)] ?: "missing"

    /** EasyExcel's lookup of its default Integer <- STRING read converter (as in ConverterUtils.java:173). */
    @Operation
    fun libraryLookup(): String =
        if (DefaultConverterLoader.loadDefaultReadConverter()[
                ConverterKeyBuild.buildKey(Int::class.javaObjectType, CellDataTypeEnum.STRING)] == null) "missing"
        else "found"

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                initial {
                    actor(ToolGapPreexistingKeyHashTest::plainLookup)
                    actor(ToolGapPreexistingKeyHashTest::libraryLookup)
                }
                parallel {
                    thread { actor(ToolGapPreexistingKeyHashTest::plainLookup) }
                    thread { actor(ToolGapPreexistingKeyHashTest::libraryLookup) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
