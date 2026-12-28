// fastjson 1.2.84 — JavaBeanSerializer.getFieldSerializer(long) is broken for good after two threads use it for the
// first time together. Each thread that finds hashArray == null publishes a new, still empty array
// (`this.hashArray = new long[index]`, JavaBeanSerializer.java:672) and only then fills it (line 673). A thread that
// builds hashArrayMapping (lines 681-711) while the other one publishes its empty array searches the empty array,
// keeps -1 in the slot of every name it searches there and publishes that mapping; nothing rebuilds it, so every
// later lookup of those names returns null.
// The parallel calls drop their results: only the state they leave behind is checked by the post part.
// The bean has one property `id` (hashArray = hashes of "id" and "Id"), the smallest case, so that the classic checker,
// which needs three thread switches here, gets to them within its invocations.
import com.alibaba.fastjson.serializer.JavaBeanSerializer
import com.alibaba.fastjson.util.TypeUtils
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBeanSerializerMappingTest {
    private val serializer = JavaBeanSerializer(Fj.tagInfo)

    /** A first lookup whose result is dropped. */
    @Operation
    fun warm(name: String) {
        serializer.getFieldSerializer(TypeUtils.fnv1a_64(name))
    }

    /** The name of the property found for the hash of [name], or null. */
    @Operation
    fun field(name: String): String? = serializer.getFieldSerializer(TypeUtils.fnv1a_64(name))?.fieldInfo?.name

    // A fresh serializer; two threads look up a property for the first time; then one thread looks both up again.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingBeanSerializerMappingTest::warm, "id") }
                    thread { actor(FindingBeanSerializerMappingTest::warm, "Id") }
                }
                post {
                    actor(FindingBeanSerializerMappingTest::field, "id")
                    actor(FindingBeanSerializerMappingTest::field, "Id")
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { Fj.ensure() } }
}
