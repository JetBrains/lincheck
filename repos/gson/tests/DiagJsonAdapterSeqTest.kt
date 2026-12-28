// Diagnostic only (not a result): JsonAdapterFactoryMapTest.classic reported "Invalid execution results" for results that
// equal the ones every sequential order should give (toJson 2125, foreignDelegate 4125, fromTree 3125). This prints the
// results of the two sequential orders run directly, and runs the classic checker on the same actors in one thread.
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class DiagJsonAdapterSeqTest {
    @Test fun diag() {
        GsonSupport.ensure()
        for (order in listOf("ftr", "tfr")) {
            val inst = JsonAdapterFactoryMapTest()
            val res = order.map { op ->
                runCatching {
                    when (op) {
                        'f' -> inst.foreignDelegate()
                        't' -> inst.toJson()
                        else -> inst.fromTree()
                    }
                }.fold({ it.toString() }, { it.stackTraceToString().take(2500) })
            }
            println("DIAG manual $order -> $res")
        }
        for (first in listOf(JsonAdapterFactoryMapTest::foreignDelegate, JsonAdapterFactoryMapTest::toJson)) {
            val second = if (first == JsonAdapterFactoryMapTest::toJson) JsonAdapterFactoryMapTest::foreignDelegate else JsonAdapterFactoryMapTest::toJson
            val s = LincheckSettings {
                modelChecking()
                scenarioGeneration {
                    randomScenarios = 0
                    invocationsPerScenario = 3
                    minimizeFailedScenario = false
                    addCustomScenario {
                        parallel { thread { actor(first); actor(second) } }
                        post { actor(JsonAdapterFactoryMapTest::fromTree) }
                    }
                }
            }
            val f = runCatching { s.failureOrNull(JsonAdapterFactoryMapTest::class.java) }
            println("DIAG classic one thread, ${first.name} first -> ${f.getOrNull()?.take(4000)} ${f.exceptionOrNull()}")
        }
    }
}
