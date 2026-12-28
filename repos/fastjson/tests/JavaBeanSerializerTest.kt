// fastjson 1.2.84 — com.alibaba.fastjson.serializer.JavaBeanSerializer.getFieldSerializer(long hash), the lookup
// by property-name hash behind JSONPath on Java beans (JSONPath.getPropertyValue -> JavaBeanSerializer.getFieldValue,
// JSONPath.java:3873, JavaBeanSerializer.java:606-607). It builds two lazy tables on first use: the volatile hashArray
// (JavaBeanSerializer.java:653-674) and the volatile hashArrayMapping (lines 681-711). Serializers are cached in the
// shared SerializeConfig.globalInstance, so every thread that evaluates a JSONPath on a bean uses the same one.
// A fresh serializer per invocation, no operation before the parallel part (the race is in the first calls).
import com.alibaba.fastjson.serializer.JavaBeanSerializer
import com.alibaba.fastjson.util.TypeUtils
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "0:3")
class JavaBeanSerializerTest {
    private val serializer = JavaBeanSerializer(Fj.serializeInfo)

    /** The name of the property found for the hash of name [k] ("id", "userName", "user_name", "x"), or null. */
    @Operation
    fun field(@Param(name = "key") k: Int): String? =
        serializer.getFieldSerializer(TypeUtils.fnv1a_64(Fj.serializerName(k)))?.fieldInfo?.name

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
