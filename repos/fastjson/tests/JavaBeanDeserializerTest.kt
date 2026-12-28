// fastjson 1.2.84 — com.alibaba.fastjson.parser.deserializer.JavaBeanDeserializer: smartMatch(String), which
// parseField calls for every JSON key of a bean (JavaBeanDeserializer.java:1130-1137) and which matches keys that
// differ from the property name in case, '_' or '-' (lines 1290-1360), and getFieldDeserializer(long), used by
// JSONPath.set on beans (JSONPath.java:4158). Both build lazy hash tables on first use and publish them through plain
// fields (smartMatchHashArray / smartMatchHashArrayMapping, hashArray / hashArrayMapping, lines 34-38).
// Deserializers are cached in the shared ParserConfig.global. A fresh deserializer per invocation, no operation
// before the parallel part.
import com.alibaba.fastjson.parser.deserializer.JavaBeanDeserializer
import com.alibaba.fastjson.util.TypeUtils
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "0:3")
class JavaBeanDeserializerTest {
    private val deserializer = JavaBeanDeserializer(Fj.parserConfig, Fj.beanInfo)

    /** The property that JSON key k ("user_name", "ID", "x", "x") is parsed into, or null. */
    @Operation
    fun smartMatch(@Param(name = "key") k: Int): String? = deserializer.smartMatch(Fj.smartKey(k))?.fieldInfo?.name

    /** The property found for the hash of name k ("id", "userName", "user_name", "x"), or null. */
    @Operation
    fun byHash(@Param(name = "key") k: Int): String? =
        deserializer.getFieldDeserializer(TypeUtils.fnv1a_64(Fj.serializerName(k)))?.fieldInfo?.name

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { Fj.ensure() } }
}
