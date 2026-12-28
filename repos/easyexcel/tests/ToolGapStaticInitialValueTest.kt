// Checker behaviour check, not a library test. Under `sc` and `jmm`, FindingReadConverterCrossTalkTest failed with a
// ClassCastException in Locale.getDefault() (called by EasyExcel's GlobalConfiguration constructor): the read of the
// static Locale.defaultLocale returned CacheLocationEnum.THREAD_LOCAL, the static final enum constant that the same
// constructor reads two lines later (out/logs/FindingReadConverterCrossTalkTest.sc.log, events T0:124 and T0:130).
// Scenario 1 is a library-free copy of that constructor's shape, scenario 2 is the EasyExcel constructor itself.
// `classic` must pass both; a ClassCastException or a wrong value under `sc`/`jmm` is the checker's.
import com.alibaba.excel.enums.CacheLocationEnum
import com.alibaba.excel.metadata.GlobalConfiguration
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Locale

enum class CacheMode { THREAD_LOCAL, MEMORY }

/** The shape of GlobalConfiguration.<init> (GlobalConfiguration.java:52-58): a JDK static read, then an enum constant. */
class PlainConfiguration {
    val autoTrim: Any? = java.lang.Boolean.TRUE
    val use1904windowing: Any? = java.lang.Boolean.FALSE
    val locale: Locale = Locale.getDefault()
    val useScientificFormat: Any? = java.lang.Boolean.FALSE
    val mode: CacheMode = CacheMode.THREAD_LOCAL
}

class ToolGapStaticInitialValueTest {
    companion object {
        init {
            PlainConfiguration()
            GlobalConfiguration()
        }
    }

    @Operation
    fun plain(): String {
        val c = PlainConfiguration()
        return describe((c.locale as Any?) is Locale, (c.mode as Any?) is CacheMode)
    }

    @Operation
    fun library(): String {
        val c = GlobalConfiguration()
        return describe((c.locale as Any?) is Locale, (c.filedCacheLocation as Any?) is CacheLocationEnum)
    }

    /** Constant strings only: no string concatenation (invokedynamic) inside the operations. */
    private fun describe(localeOk: Boolean, modeOk: Boolean): String = when {
        localeOk && modeOk -> "locale ok, mode ok"
        localeOk -> "locale ok, mode wrong type"
        modeOk -> "locale wrong type, mode ok"
        else -> "both wrong type"
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapStaticInitialValueTest::plain) }
                    thread { actor(ToolGapStaticInitialValueTest::plain) }
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapStaticInitialValueTest::library) }
                    thread { actor(ToolGapStaticInitialValueTest::library) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
