// elunez/eladmin @ 248ebd3 — vip.eladmin.common.utils.SpringBeanHolder, the static holder of the Spring context with a
// registry of "context ready" callbacks: addCallBacks (lines 99-116) parks a callback until setApplicationContext
// (lines 145-163) runs it, or runs it at once when the context is already there. Check-then-act on the static flag
// `addCallback` and the static list CALL_BACKS, both under `synchronized (SpringBeanHolder.class)`; the parked
// callbacks run after the lock is released. Contract (Javadoc, lines 94-98): "注册 Spring 容器就绪后的回调；若容器已完成
// 初始化则立即执行" (register a callback for when the Spring container is ready; if it is already initialised, run it at
// once): every registered callback runs exactly once as soon as a context is set.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import vip.eladmin.common.utils.SpringBeanHolder
import java.util.concurrent.atomic.AtomicIntegerArray

/** Callback [i]: counts its runs. */
class CountingCallBack(private val runs: AtomicIntegerArray, private val i: Int) : SpringBeanHolder.CallBack {
    override fun executor() {
        runs.incrementAndGet(i)
    }
}

@Param(name = "i", gen = IntGen::class, conf = "0:1")
class SpringBeanHolderCallbackTest {
    private val runs = AtomicIntegerArray(2)
    private val holder = SpringBeanHolder()
    private val context = OneBeanContext("bean")

    init {
        // The holder is static: start every execution from the state of a fresh JVM (DisposableBean.destroy, line 140).
        holder.destroy()
    }

    /** A component registers callback [i] (`SpringBeanHolder.addCallBacks`). */
    @Operation fun register(@Param(name = "i") i: Int) = SpringBeanHolder.addCallBacks(CountingCallBack(runs, i))

    /** Spring injects the context (`ApplicationContextAware.setApplicationContext`). */
    @Operation fun inject() = holder.setApplicationContext(context)

    /** How often each callback has run. */
    @Operation fun runs(): String = "" + runs.get(0) + "," + runs.get(1)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Sequentially, every callback registered before or after inject() runs once: runs() = "1,1".
            addCustomScenario {
                initial { actor(SpringBeanHolderCallbackTest::register, 0) }
                parallel {
                    thread { actor(SpringBeanHolderCallbackTest::register, 1) }
                    thread { actor(SpringBeanHolderCallbackTest::inject) }
                }
                post { actor(SpringBeanHolderCallbackTest::runs) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(SpringBeanHolderCallbackTest::register, 0); actor(SpringBeanHolderCallbackTest::register, 1) }
                    thread { actor(SpringBeanHolderCallbackTest::inject) }
                }
                post { actor(SpringBeanHolderCallbackTest::runs) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Class initialisation of the holder (its logger) outside the analysed executions.
            val t = SpringBeanHolderCallbackTest()
            t.register(0)
            t.inject()
            t.register(1)
            check(t.runs() == "1,1")
            t.holder.destroy()
        }
    }
}
