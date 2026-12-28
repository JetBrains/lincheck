// fastjson 1.2.84 — F1 on real threads, through the public API only (verifier). No Lincheck: two plain threads.
// Each trial makes a fresh SerializeConfig, serializes the bean once with JSON.toJSONString (which creates and caches
// its JavaBeanSerializer, as an application's first serialization does; it does not touch the lookup tables), and then
// two threads evaluate a JSONPath on the bean for the first time together: "$.userName" and "$.user_name".
// Afterwards the main thread evaluates every property name and its snake_case alias twice through the same config.
// A trial is "broken" when one of them returns null although the bean property is set: the serializer's lookup table
// (JavaBeanSerializer.getFieldSerializer(long), JavaBeanSerializer.java:651-719) is wrong, and it is never rebuilt.
// ASM is disabled in the per-trial configs to avoid generating a class per trial; the generated ASM serializers
// extend JavaBeanSerializer and inherit getFieldSerializer(long) unchanged.
import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONPath
import com.alibaba.fastjson.parser.ParserConfig
import com.alibaba.fastjson.serializer.SerializeConfig
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** A bean with eight properties: a larger table makes the window of the race wider. */
class Wide {
    var userName: String = "u"
    var firstName: String = "f"
    var lastName: String = "l"
    var emailAddress: String = "e"
    var phoneNumber: String = "p"
    var streetName: String = "s"
    var cityName: String = "c"
    var zipCode: String = "z"
}

private class Rendezvous {
    @Volatile var round = 0
    @Volatile var stop = false
    @Volatile var config: SerializeConfig? = null
    val done = AtomicInteger()
    val racingNulls = AtomicInteger()
}

class RealThreadsBeanSerializerTest {
    @Test
    fun realThreads() {
        val bean = Wide()
        val parserConfig = ParserConfig.getGlobalInstance()
        val names = listOf("userName", "firstName", "lastName", "emailAddress", "phoneNumber", "streetName", "cityName", "zipCode")
        val snake = names.map { n -> n.replace(Regex("([A-Z])")) { "_" + it.value.lowercase() } }
        val expected = JSON.toJSONString(bean).let { JSON.parseObject(it) }
        val r = Rendezvous()
        val racingPaths = listOf("$.userName", "$.user_name")
        val workers = (0..1).map { i ->
            Thread {
                var seen = 0
                while (true) {
                    while (r.round == seen) Thread.onSpinWait()
                    seen = r.round
                    if (r.stop) break
                    val v = JSONPath(racingPaths[i], r.config, parserConfig, true).eval(bean)
                    if (v == null) r.racingNulls.incrementAndGet()
                    r.done.incrementAndGet()
                }
            }.apply { isDaemon = true; start() }
        }
        var trials = 0
        var broken = 0
        var transient = 0
        var firstBroken: String? = null
        val deadline = System.nanoTime() + 60_000_000_000L
        while (System.nanoTime() < deadline && trials < 200_000) {
            val config = SerializeConfig()
            config.setAsmEnable(false)
            JSON.toJSONString(bean, config)
            r.config = config
            r.done.set(0)
            r.round = r.round + 1
            while (r.done.get() < 2) Thread.onSpinWait()
            trials++
            val missing = mutableListOf<String>()
            for (pass in 0..1) {
                for ((k, name) in names.withIndex()) {
                    for (alias in listOf(name, snake[k])) {
                        val v = JSONPath("$.$alias", config, parserConfig, true).eval(bean)
                        if (v != expected[name]) missing += "pass$pass:$alias=$v"
                    }
                }
            }
            // A name still missing in the second pass is missing for good: nothing rebuilds the table.
            if (missing.any { it.startsWith("pass1:") }) {
                broken++
                if (firstBroken == null) firstBroken = "trial $trials: $missing"
            } else if (missing.isNotEmpty()) {
                transient++
            }
        }
        r.stop = true
        r.round = r.round + 1
        workers.forEach { it.join(1000) }
        println("trials=$trials broken=$broken transient=$transient racingNulls=${r.racingNulls.get()} (of ${2 * trials} racing evaluations)")
        println("first broken trial: $firstBroken")
        check(broken == 0 && r.racingNulls.get() == 0) {
            "JSONPath returned null for a set bean property: $broken of $trials serializers broken for good, " +
                "${r.racingNulls.get()} racing evaluations returned null"
        }
    }
}
