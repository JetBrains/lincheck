// vert.x 5.2.3 — minimized test for candidate F2 at the level of io.vertx.core.streams.impl.MessagePassingQueue.MpSc
// (the queue inside OutboundMessageQueue): clear() on the consumer thread racing with add() on a producer thread.
//
// add() takes the ownership with wipCompareAndSet(0, 1) (MessagePassingQueue.java:193) and only then stores the
// element into the plain field `overflow` (line 194). clear() ("// From event loop thread", lines 321-338) reads
// `overflow` without owning the queue (line 325) and, when it is null, polls `wip` elements from the inner queue
// (lines 332-334) — but an element counted by the CAS of line 193 is never in the inner queue.
//
// clear(): "Clear the queue and return all the removed elements." The litmus program checks exactly that:
// the element is returned by the racing clear() or by a second clear() after both threads finished, never
// both, and no clear() returns anything else.
import io.vertx.core.streams.impl.MessagePassingQueue
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.Predicate
import kotlin.concurrent.thread

const val CLEAR_REMOVED_IT = "first=[m] second=[]"
const val CLEAR_CAME_FIRST = "first=[] second=[m]"
const val CLEAR_RETURNED_NULL = "first=[null] second=[m]"

fun showElements(list: List<String?>): String {
    var s = "["
    for (i in 0 until list.size) {
        if (i > 0) s += ","
        s += list[i]
    }
    return "$s]"
}

fun clearVsAdd(): String {
    val queue = MessagePassingQueue.MpSc<String>(Predicate<String> { true })
    val producer = thread { queue.add("m") }
    val first = queue.clear()       // the consumer thread, as OutboundMessageQueue.close() -> releaseMessages()
    producer.join()
    val second = queue.clear()      // what the queue still holds once both threads are done
    return "first=${showElements(first)} second=${showElements(second)}"
}

const val CLEAR_LOST_IT = "first=[null] second=[]"
const val CLEAR_RETURNED_IT_TWICE = "first=[m] second=[m]"

/**
 * 0 = allowed;
 * 1 = the racing clear() returned a null element and the element stayed in the queue (the outcome SC has);
 * 2 = the racing clear() returned a null element and the element is gone;
 * 3 = both clear() calls returned the element;
 * 4 = anything else.
 */
fun clearVsAddCategory(outcome: String): Int =
    if (outcome == CLEAR_REMOVED_IT || outcome == CLEAR_CAME_FIRST) 0
    else if (outcome == CLEAR_RETURNED_NULL) 1
    else if (outcome == CLEAR_LOST_IT) 2
    else if (outcome == CLEAR_RETURNED_IT_TWICE) 3
    else 4

class FindingMessageQueueClearTest {
    private fun verify(model: Model) {
        val problems = Problems()
        val found = litmusByCategory("clearVsAdd", model, problems, 20_000, { clearVsAdd() }, { clearVsAddCategory(it) })
        // One execution graph per rejected category; the blocks capture nothing (constants only).
        if (1 in found) witness("clearVsAdd", model, 20_000, "$CLEAR_RETURNED_NULL (category 1)", { clearVsAdd() }, { clearVsAddCategory(it) != 1 })
        if (2 in found) witness("clearVsAdd", model, 20_000, "$CLEAR_LOST_IT (category 2)", { clearVsAdd() }, { clearVsAddCategory(it) != 2 })
        if (3 in found) witness("clearVsAdd", model, 20_000, "$CLEAR_RETURNED_IT_TWICE (category 3)", { clearVsAdd() }, { clearVsAddCategory(it) != 3 })
        if (4 in found) witness("clearVsAdd", model, 20_000, "another rejected outcome (category 4)", { clearVsAdd() }, { clearVsAddCategory(it) != 4 })
        problems.failIfAny()
    }

    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)

    /** The mature model checker: the block throws on an outcome outside the specification. */
    @Test fun classic() {
        val problems = Problems()
        classicLitmus("clearVsAdd", problems, 10_000) {
            val outcome = clearVsAdd()
            check(clearVsAddCategory(outcome) == 0) { "outcome not allowed: $outcome" }
        }
        problems.failIfAny()
    }

    companion object {
        init {
            // Static initialisers (Netty PlatformDependent, vert.x classes) and the code path once on the plain
            // JVM, before a checker is attached.
            NettyEnv.touch()
            println("WARMUP clearVsAdd=${clearVsAdd()}")
        }
    }
}
