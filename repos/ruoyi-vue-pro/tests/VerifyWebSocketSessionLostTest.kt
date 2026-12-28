// Verifier's check of F1 without Lincheck: WebSocketSessionManagerImpl loses a session that is added while the
// user's last session is removed.
// 1. hook(): one thread, deterministic. removeSession(s0) reads user.getId() at line 79 and again at line 85, after the
//    empty check of line 84; a LoginUser subclass runs addSession(s1) at that second call, i.e. exactly between the
//    check (line 84) and the conditional removal (line 85).
// 2. realThreads(): the same two calls on two real threads, many rounds, counting the rounds that lose s1.
// realJvm() asserts the contract (the user's list ends as [s1] in either order), so it FAILS when the bug shows.
import cn.iocoder.yudao.framework.security.core.LoginUser
import cn.iocoder.yudao.framework.websocket.core.session.WebSocketSessionManagerImpl
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** A login user whose second `getId()` call after [armed] runs [hook] (removeSession reads it at lines 79 and 85). */
class HookLoginUser(private val hook: () -> Unit) : LoginUser() {
    var armed = false
    private var calls = 0
    override fun getId(): Long? {
        if (armed && ++calls == 2) { armed = false; hook() }
        return super.getId()
    }
}

class VerifyWebSocketSessionLostTest {
    private fun state(m: WebSocketSessionManagerImpl, s1: FakeWebSocketSession): String =
        "user=" + m.getSessionList(2, 3L).map { it.id } + " byId(s1)=" + (m.getSession("s1") != null)

    private fun hook(): String {
        val m = WebSocketSessionManagerImpl()
        val plainUser = LoginUser().apply { id = 3L; userType = 2; tenantId = 1L }
        val s1 = FakeWebSocketSession("s1", plainUser)
        val hookUser = HookLoginUser { m.addSession(s1) }.apply { id = 3L; userType = 2; tenantId = 1L }
        val s0 = FakeWebSocketSession("s0", hookUser)
        m.addSession(s0)
        hookUser.armed = true
        m.removeSession(s0)          // runs addSession(s1) between line 84 and line 85
        return state(m, s1)
    }

    @Volatile private var round = 0
    @Volatile private var stop = false
    private val done = AtomicInteger()
    @Volatile private var manager = WebSocketSessionManagerImpl()
    @Volatile private var s0 = FakeWebSocketSession("s0", LoginUser())
    @Volatile private var s1 = FakeWebSocketSession("s1", LoginUser())

    private fun worker(adder: Boolean, rounds: Int) = Thread {
        for (r in 1..rounds) {
            while (round != r) { if (stop) return@Thread; Thread.onSpinWait() }
            if (adder) manager.addSession(s1) else manager.removeSession(s0)
            done.incrementAndGet()
        }
    }

    private fun realThreads(rounds: Int, maxMillis: Long): Pair<Int, String> {
        val user = LoginUser().apply { id = 3L; userType = 2; tenantId = 1L }
        val t1 = worker(true, rounds)
        val t2 = worker(false, rounds)
        t1.start(); t2.start()
        var lost = 0
        var firstLost = -1
        val start = System.nanoTime()
        var r = 0
        while (r < rounds && System.nanoTime() - start < maxMillis * 1_000_000) {
            r++
            val m = WebSocketSessionManagerImpl()
            val a = FakeWebSocketSession("s0", user)
            val b = FakeWebSocketSession("s1", user)
            m.addSession(a)
            manager = m; s0 = a; s1 = b
            done.set(0)
            round = r
            while (done.get() != 2) Thread.onSpinWait()
            if (m.getSessionList(2, 3L).isEmpty() && m.getSession("s1") != null) {
                lost++
                if (firstLost < 0) firstLost = r
            }
        }
        stop = true
        t1.join(); t2.join()
        val ms = (System.nanoTime() - start) / 1_000_000
        return lost to "rounds=$r lost=$lost firstLostRound=$firstLost millis=$ms"
    }

    @Test fun realJvm() {
        val h = hook()
        println("HOOK (addSession(s1) between lines 84 and 85 of removeSession(s0)): $h")
        val (lost, r) = realThreads(1_000_000, 30_000)
        println("REAL THREADS (add(s1) || remove(s0), user has only s0): $r")
        check(h == "user=[s1] byId(s1)=true" && lost == 0) { "s1 lost from the user index. hook: $h; real threads: $r" }
    }
}
