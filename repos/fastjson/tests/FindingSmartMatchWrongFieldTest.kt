// fastjson 1.2.84 — JavaBeanDeserializer.smartMatch publishes its lazily built index table through a plain field.
// The first thread that matches a key builds `short[] mapping`, fills it with -1, stores the field indexes and then
// stores the array into smartMatchHashArrayMapping (JavaBeanDeserializer.java:1325-1335), all with plain stores.
// A second thread that reads the new reference may read the array's default 0 or the -1 instead of the index, and
// returns field 0 (`id`) or nothing for the key "user_name" of field 1 (`userName`) (lines 1337-1342).
// The init part builds smartMatchHashArray (a miss builds the hash array but not the mapping, lines 1301-1323).
import com.alibaba.fastjson.parser.deserializer.JavaBeanDeserializer
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSmartMatchWrongFieldTest {
    private val deserializer = JavaBeanDeserializer(Fj.parserConfig, Fj.beanInfo)

    /** The property that JSON key [key] is parsed into, or null. */
    @Operation
    fun smartMatch(key: String): String? = deserializer.smartMatch(key)?.fieldInfo?.name

    // A fresh deserializer that has seen one unknown key; two threads then parse the key "user_name".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingSmartMatchWrongFieldTest::smartMatch, "x") }
                parallel {
                    thread { actor(FindingSmartMatchWrongFieldTest::smartMatch, "user_name") }
                    thread { actor(FindingSmartMatchWrongFieldTest::smartMatch, "user_name") }
                }
                post { actor(FindingSmartMatchWrongFieldTest::smartMatch, "user_name") }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { Fj.ensure() } }
}
