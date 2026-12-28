// Checker pitfall found with spring-cloud-alibaba's NacosRefreshHistory (first version of the refresh-history test,
// out/logs/com.alibaba.cloud.nacos.refresh.NacosRefreshHistoryTest.{sc,jmm}.log): a user `ignore()` guarantee on
// ThreadLocal.get made sc and jmm fail with "Expected to replay event ... Write(Date::fastTime, <t1>) but got
// Write(Date::fastTime, <t2>)" ("You've caught a bug in Lincheck"), even on a one-operation scenario, while classic ran
// the same section silently. The write is in Date.<init> under Calendar.getTime under the SimpleDateFormat constructor
// that ThreadLocal.get's supplier (a lambda of NacosRefreshHistory) calls; the stored value is the real clock minus
// 80 years (SimpleDateFormat.initializeDefaultCentury), not Lincheck's constant 1337, so it differs on every replay.
// Attempted reductions, a CAS race making the checker explore (and replay) more than one execution:
//  - `sc`: an ignored method of a user class stores System.nanoTime() into a fresh object. PASSED (2 executions,
//    out/logs/ToolGapIgnoredSectionClockTest.sc.log): an ignored user method alone is not the gap.
//  - `scThreadLocal`: the original shape, an ignored ThreadLocal.get whose supplier, a lambda of an instrumented class,
//    allocates the stamp. PASSED too (3 executions, out/logs/ToolGapIgnoredSectionClockTest.scThreadLocal.log).
// So this file is NOT a reproducer: the gap needs more of the JDK path under the SimpleDateFormat constructor
// (Calendar, the Date it allocates). It is kept so that the next reduction does not repeat these two.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Holder of a time stamp, allocated inside the ignored section like Calendar.getTime()'s Date. */
class Stamp(val nanos: Long)

object IgnoredClock {
    @JvmStatic fun stamp(): Stamp = Stamp(System.nanoTime())
}

class ToolGapIgnoredSectionClockTest {
    private val counter = AtomicInteger()

    @Operation fun stampAndCount(): Int {
        IgnoredClock.stamp()
        return counter.incrementAndGet()
    }

    private fun options(ignored: Boolean) = LincheckSettings {
        modelChecking {
            if (ignored) addGuarantee(forClasses { it == "IgnoredClock" }.allMethods().ignore())
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapIgnoredSectionClockTest::stampAndCount) }
                    thread { actor(ToolGapIgnoredSectionClockTest::stampAndCount) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(true), this::class.java)
    @Test fun sc() = options(true).model(Model.SC).checkOrFail(this::class.java)
    @Test fun scControl() = options(false).model(Model.SC).checkOrFail(this::class.java)
    @Test fun scThreadLocal() = ToolGapIgnoredThreadLocalClock.options().model(Model.SC)
        .checkOrFail(ToolGapIgnoredThreadLocalClock::class.java)
}

/** The original shape: the ignored ThreadLocal.get runs a supplier lambda of this (instrumented) class. */
class ToolGapIgnoredThreadLocalClock {
    private val stamp = ThreadLocal.withInitial { Stamp(System.nanoTime()) }
    private val counter = AtomicInteger()

    @Operation fun stampAndCount(): Int {
        stamp.get()
        return counter.incrementAndGet()
    }

    companion object {
        fun options() = LincheckSettings {
            modelChecking {
                addGuarantee(forClasses { it == "java.lang.ThreadLocal" }.methods("get").ignore())
            }
            scenarioGeneration {
                randomScenarios = 0
                invocationsPerScenario = 100
                addCustomScenario {
                    parallel {
                        thread { actor(ToolGapIgnoredThreadLocalClock::stampAndCount) }
                        thread { actor(ToolGapIgnoredThreadLocalClock::stampAndCount) }
                    }
                }
            }
        }
    }
}
