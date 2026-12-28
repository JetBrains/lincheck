// WxJava 4.8.7.B, weixin-java-common — StandardSessionManager.getSession(String), the session store that
// WxMpMessageRouter (and the cp/miniapp/channel routers) hand to every message handler, keyed by the sender's openid.
// WxSessionManager.java promises "获取某个sessionId对应的session,如果sessionId没有对应的session，则新建一个并返回"
// (get the session of the sessionId; if there is none, create one and return it). getSession is
// find-then-create (StandardSessionManager.java:90-111) and the create ends in sessions.put (line 202), which replaces
// a session another thread has just created: two handlers of one user get two sessions and one session's
// attributes are lost.
import me.chanjar.weixin.common.session.StandardSessionManager
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Collections
import java.util.TreeSet

class FindingSessionDoubleCreateTest {
    private val manager = withoutCleanerThread(StandardSessionManager())

    /** A message handler that remembers something in the user's session. */
    @Operation fun rememberA() = manager.getSession(USER).setAttribute("a", "1")

    /** Another handler of the same user, e.g. a second async rule of WxMpMessageRouter (lines 253-264). */
    @Operation fun rememberB() = manager.getSession(USER).setAttribute("b", "1")

    /** The attribute names of the user's session, or "no session". */
    @Operation fun attributes(): String {
        val session = manager.getSession(USER, false) ?: return "no session"
        return TreeSet(Collections.list(session.attributeNames)).toString()
    }

    // No session yet; two handlers of one user run at the same time. Sequentially the first creates the session and
    // the second finds it, so the session ends with both attributes: [a, b].
    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingSessionDoubleCreateTest::rememberA) }
                    thread { actor(FindingSessionDoubleCreateTest::rememberB) }
                }
                post { actor(FindingSessionDoubleCreateTest::attributes) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    /**
     * Added by the verifier: the same scenario with two real threads released together by a spin barrier.
     * Fails when a round ends with a session that lacks one of the two attributes.
     */
    @Test fun realThreads() {
        val rounds = 20000
        val outcomes = java.util.TreeMap<String, Int>()
        repeat(rounds) {
            val m = withoutCleanerThread(StandardSessionManager())
            val ready = java.util.concurrent.atomic.AtomicInteger()
            val go = java.util.concurrent.atomic.AtomicBoolean()
            fun handler(name: String) = Thread {
                ready.incrementAndGet()
                while (!go.get()) Thread.onSpinWait()
                m.getSession(USER).setAttribute(name, "1")
            }
            val t1 = handler("a")
            val t2 = handler("b")
            t1.start(); t2.start()
            while (ready.get() < 2) Thread.onSpinWait()
            go.set(true)
            t1.join(); t2.join()
            val session = m.getSession(USER, false)
            val outcome = if (session == null) "no session" else TreeSet(Collections.list(session.attributeNames)).toString()
            outcomes[outcome] = (outcomes[outcome] ?: 0) + 1
        }
        println("real threads: $rounds rounds, outcomes: $outcomes")
        check(outcomes.keys == setOf("[a, b]")) { "attributes lost: $outcomes" }
    }

    companion object {
        const val USER = "oUser-openid"

        init {
            // Class initialisation (StringManager, SLF4J, the session classes) outside the analysed executions.
            val warm = withoutCleanerThread(StandardSessionManager())
            warm.getSession("warm").setAttribute("x", "1")
            warm.getSession("warm", false).attributeNames
        }
    }
}
