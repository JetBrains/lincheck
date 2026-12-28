// Mindustry @19a0f40d — two streams started at the same time can get the same stream id.
// The id of a stream comes from a static, non-atomic counter: `private static int lastid; public int id = lastid++;`
// (Packets.java:92-94), run by the constructor of every StreamBegin. NetConnection.sendStream(Streamable) creates
// the StreamBegin on the calling thread and tags every chunk with its id (NetConnection.java:108-125). The server
// calls it from several threads: the asset streams from mainExecutor tasks (NetServer.java:540-544, 983-990, through
// sendStreamAsync), the world and texture streams from the main thread (NetServer.java:547-550, 560-573).
// SteamConnection (desktop/src/mindustry/desktop/steam/SNet.java:563) keeps this default sendStream; of its send it
// says "Can be called on any thread". The client files chunks by that id (Net.java:292-302), so two streams with one
// id to the same client are mixed up.
// The program creates the two StreamBegin objects directly (the first statement of sendStream, NetConnection.java:111):
// running sendStream itself under the checkers is blocked by tool gap G1 (Net.getPacketId looks the packet class up
// in a map filled before the run; see ToolGapClassKeyHashTest.kt and out/logs/first-run/).
// Litmus form: explore() collects every outcome; the classic method runs the same program under the classic checker.
package mindustry.net

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

/** Two threads start a stream each (new StreamBegin(), as sendStream does); are the two ids the same? */
fun twoStreamBegins(): String {
    var a = -1
    var b = -2
    val t1 = thread { a = Packets.StreamBegin().id }
    val t2 = thread { b = Packets.StreamBegin().id }
    t1.join()
    t2.join()
    return if (a == b) "same id" else "distinct ids"
}

fun requireDistinctIds(o: String): String {
    if (o != "distinct ids") throw IllegalStateException("two concurrent streams got the $o")
    return o
}

class FindingStreamBeginDuplicateIdTest {
    private fun exploreAll(model: Model) {
        val all = explore(model, invocations = 3000) { twoStreamBegins() }
        println("== outcomes under $model")
        println(all)
        println(all.stats)
        if (all.distinctValues.any { it != "distinct ids" }) {
            println("== first execution with a duplicate id under $model")
            println(explore(model, invocations = 3000, stopOnException = true) { requireDistinctIds(twoStreamBegins()) })
        }
        check(all.failure == null && all.exceptions.isEmpty() && all.distinctValues.all { it == "distinct ids" }) {
            "outcomes outside the specification under $model: ${all.distinctValues}"
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(3000) { requireDistinctIds(twoStreamBegins()) }
    @Test fun sc() = exploreAll(Model.SC)
    @Test fun jmm() = exploreAll(Model.JMM)

    companion object {
        // Warm-up outside the checkers (loads every class); its outcome is not checked.
        init { twoStreamBegins() }
    }
}
