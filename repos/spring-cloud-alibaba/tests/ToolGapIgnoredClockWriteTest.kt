// Verifier's reduction of the testing agent's tool gap 1 (no spring-cloud-alibaba code): under sc/jmm,
// NacosRefreshHistoryTest failed with "Expected to replay event ... Write(Date@39::fastTime, t1) but got
// Write(Date@39::fastTime, t2)", where t1 and t2 are the real clock minus 80 years: the write is in Date.<init> under
// Calendar.getTime under SimpleDateFormat.initializeDefaultCentury under the SimpleDateFormat constructor
// (out/logs/com.alibaba.cloud.nacos.refresh.NacosRefreshHistoryTest.sc.log, lines 33-58).
// The agent blamed the ignore() guarantee on java.lang.ThreadLocal.get. That guarantee never matched: Lincheck
// matches a guarantee's class predicate against the receiver's runtime class (ShadowStack.kt:126,
// owner?.javaClass?.canonicalName), and ThreadLocal.withInitial returns a ThreadLocal.SuppliedThreadLocal.
// The other guarantee of that set, java.text.SimpleDateFormat allMethods().ignore(), did match.
// Every variant: an init actor and two parallel actors, each runs `make` and then an AtomicInteger increment (so sc
// explores, and replays, more than one execution). On a real JVM every variant is linearizable.
//   ctorClassIgnored     new SimpleDateFormat(p) called directly, guarantee java.text.SimpleDateFormat allMethods
//   ctorInIgnoredMethod  new SimpleDateFormat(p) inside an ignored method of a user class (the brief's suggestion)
//   agentShape           ThreadLocal.withInitial { SimpleDateFormat(p) } with the agent's three guarantees
//   calendarInIgnored    Calendar.getInstance() + setTimeInMillis(currentTimeMillis()) + getTime() in an ignored method
// The method `variants` runs each variant under sc (and ctorClassIgnored under classic too), prints one TOOLGAP line
// per run, and fails when any run fails.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KFunction

/** A user class whose methods are ignored in variants ctorInIgnoredMethod and calendarInIgnored. */
class ClockWriteMaker {
    fun simpleDateFormat(): Any = SimpleDateFormat("yyyy-MM-dd HH:mm:ss")

    fun calendarDate(): Any {
        val c = Calendar.getInstance()
        c.timeInMillis = System.currentTimeMillis()
        c.add(Calendar.YEAR, -80)
        return c.time
    }
}

class ClockWriteCtorDirect {
    private val counter = AtomicInteger()
    @Operation fun op(): Int {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss")
        return counter.incrementAndGet()
    }
}

class ClockWriteCtorInIgnoredMethod {
    private val counter = AtomicInteger()
    @Operation fun op(): Int {
        ClockWriteMaker().simpleDateFormat()
        return counter.incrementAndGet()
    }
}

class ClockWriteAgentShape {
    private val format = ThreadLocal.withInitial<DateFormat> { SimpleDateFormat("yyyy-MM-dd HH:mm:ss") }
    private val counter = AtomicInteger()
    @Operation fun op(): Int {
        format.get()
        return counter.incrementAndGet()
    }
}

class ClockWriteCalendarInIgnored {
    private val counter = AtomicInteger()
    @Operation fun op(): Int {
        ClockWriteMaker().calendarDate()
        return counter.incrementAndGet()
    }
}

class ToolGapIgnoredClockWriteTest {
    companion object {
        init {
            // Class initialisation (locale data, calendar providers) before any run.
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(java.util.Date())
            ClockWriteMaker().calendarDate()
        }
    }

    private fun options(op: KFunction<*>, guarantees: LincheckSettings.TestingStrategy.ModelChecking.() -> Unit) =
        LincheckSettings {
            modelChecking { guarantees() }
            scenarioGeneration {
                randomScenarios = 0
                invocationsPerScenario = 200
                minimizeFailedScenario = false
                addCustomScenario {
                    initial { actor(op) }
                    parallel {
                        thread { actor(op) }
                        thread { actor(op) }
                    }
                }
            }
        }

    private val sdfIgnored: LincheckSettings.TestingStrategy.ModelChecking.() -> Unit = {
        addGuarantee(forClasses { it == "java.text.SimpleDateFormat" }.allMethods().ignore())
    }
    private val makerIgnored: LincheckSettings.TestingStrategy.ModelChecking.() -> Unit = {
        addGuarantee(forClasses { it == "ClockWriteMaker" }.allMethods().ignore())
    }
    private val agentSet: LincheckSettings.TestingStrategy.ModelChecking.() -> Unit = {
        addGuarantee(forClasses { it == "java.lang.ThreadLocal" }.methods("get").ignore())
        addGuarantee(forClasses { it == "java.text.DateFormat" || it == "java.text.SimpleDateFormat" }.allMethods().ignore())
        addGuarantee(forClasses { it == "java.security.MessageDigest" }.methods("getInstance").ignore())
    }

    @Test
    fun variants() {
        val runs: List<Pair<String, () -> Unit>> = listOf(
            "ctorClassIgnored/classic" to {
                Lincheck.runConcurrentTest(options(ClockWriteCtorDirect::op, sdfIgnored), ClockWriteCtorDirect::class.java)
            },
            "ctorClassIgnored/sc" to {
                options(ClockWriteCtorDirect::op, sdfIgnored).model(Model.SC).checkOrFail(ClockWriteCtorDirect::class.java)
            },
            "ctorInIgnoredMethod/sc" to {
                options(ClockWriteCtorInIgnoredMethod::op, makerIgnored).model(Model.SC)
                    .checkOrFail(ClockWriteCtorInIgnoredMethod::class.java)
            },
            "agentShape/sc" to {
                options(ClockWriteAgentShape::op, agentSet).model(Model.SC).checkOrFail(ClockWriteAgentShape::class.java)
            },
            "calendarInIgnored/sc" to {
                options(ClockWriteCalendarInIgnored::op, makerIgnored).model(Model.SC)
                    .checkOrFail(ClockWriteCalendarInIgnored::class.java)
            },
        )
        val failed = mutableListOf<String>()
        for ((name, run) in runs) {
            println("TOOLGAP begin run=$name")
            val outcome = try {
                run()
                "PASS"
            } catch (t: Throwable) {
                println(t.message)
                failed += name
                "FAIL"
            }
            println("TOOLGAP run=$name outcome=$outcome")
        }
        if (failed.isNotEmpty()) throw AssertionError("tool gap reproduced under $failed")
    }
}
