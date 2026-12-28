// vert.x 5.2.3 — io.vertx.core.eventbus.impl.clustered.DefaultNodeSelector ("Node selector implementation that
// preserves the ordering of select operations"), used by the clustered event bus for every send/publish.
// Per address it keeps a Node { AtomicInteger wip; MPSC queue of pending selects/updates; Object value }:
// `value` is a plain field, written by the thread that owns the node before it releases `wip`
// (DefaultNodeSelector.java:63-65, "We write the value before writing wip to ensure visibility since wip is read")
// and read without ownership on the fast path (lines 110-112, "wip == 0 implies we can safely read a value").
//
// Contract (NodeSelector.selectForSend): "The provided promise succeeds with a node id of selected node among the
// list of nodes available for the provided address, the value is null when the list of nodes is empty or is
// not know by the cluster manager."
//
// The checks are assertions over the outcomes of three litmus programs (the operations complete through
// callbacks, possibly on another thread, so they are not Lincheck operations).
import io.vertx.core.Completable
import io.vertx.core.eventbus.impl.clustered.DefaultNodeSelector
import io.vertx.core.spi.cluster.ClusteredNode
import io.vertx.core.spi.cluster.NodeInfo
import io.vertx.core.spi.cluster.RegistrationInfo
import io.vertx.core.spi.cluster.RegistrationUpdateEvent
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

/** The cluster manager of a program: it keeps the pending getRegistrations call; the program answers it. */
class FakeClusteredNode : ClusteredNode {
    @JvmField var pending: Completable<List<RegistrationInfo>>? = null

    override fun getNodeId(): String = "self"

    override fun getRegistrations(address: String, promise: Completable<List<RegistrationInfo>>) {
        pending = promise
    }

    override fun getNodeInfo(): NodeInfo = throw UnsupportedOperationException()

    override fun getNodeInfo(nodeId: String, promise: Completable<NodeInfo>) {
        throw UnsupportedOperationException()
    }

    override fun getNodes(): List<String> = throw UnsupportedOperationException()
}

/** The promise handed to selectForSend: records how the select was answered ("none" = succeeded with null). */
class SelectResult : Completable<String> {
    @JvmField var state = "pending"

    override fun complete(result: String?, failure: Throwable?) {
        state = if (failure != null) "failed" else if (result == null) "none" else result
    }
}

/** The registrations of the given nodes for one address (none of them local-only). */
fun registrations(vararg nodeIds: String): ArrayList<RegistrationInfo> {
    val list = ArrayList<RegistrationInfo>()
    for (id in nodeIds) list.add(RegistrationInfo(id, 0L, false))
    return list
}

const val INIT_BOTH_N1 = "first=n1 second=n1"

/**
 * The first select creates the node and asks the cluster manager for the registrations. A second select and
 * the cluster manager's answer then race: both selects must be answered with the registered node.
 */
fun selectVsInitialization(): String {
    val cluster = FakeClusteredNode()
    val selector = DefaultNodeSelector()
    selector.init(cluster)
    val first = SelectResult()
    val second = SelectResult()
    selector.selectForSend("addr", first)
    val answer = cluster.pending!!
    val t1 = thread { selector.selectForSend("addr", second) }
    val t2 = thread { answer.succeed(registrations("n1")) }
    t1.join()
    t2.join()
    return "first=${first.state} second=${second.state}"
}

const val UPDATE_OLD = "first=n1 racing=n1 after=n2"
const val UPDATE_NEW = "first=n1 racing=n2 after=n2"

/**
 * On an initialized node (wip == 0) a select races with a registration update: the racing select may see the
 * old or the new node, a select issued after both threads finished must see the new one.
 */
fun selectVsUpdate(): String {
    val cluster = FakeClusteredNode()
    val selector = DefaultNodeSelector()
    selector.init(cluster)
    val first = SelectResult()
    selector.selectForSend("addr", first)
    cluster.pending!!.succeed(registrations("n1"))
    val racing = SelectResult()
    val after = SelectResult()
    val t1 = thread { selector.registrationsUpdated(RegistrationUpdateEvent("addr", registrations("n2"))) }
    val t2 = thread { selector.selectForSend("addr", racing) }
    t1.join()
    t2.join()
    selector.selectForSend("addr", after)
    return "first=${first.state} racing=${racing.state} after=${after.state}"
}

const val EMPTY_ANSWERED = "plain=none afterEmptyUpdate=none"

/**
 * Single-threaded. Control: a select on an unknown address, then the cluster manager answers "no
 * registrations": the select succeeds with null. Same again, but an update event "no registrations" for the
 * address is delivered between the select and the answer: the select must still be answered.
 */
fun selectThenEmptyUpdate(): String {
    val cluster1 = FakeClusteredNode()
    val selector1 = DefaultNodeSelector()
    selector1.init(cluster1)
    val plain = SelectResult()
    selector1.selectForSend("addr", plain)
    cluster1.pending!!.succeed(registrations())

    val cluster2 = FakeClusteredNode()
    val selector2 = DefaultNodeSelector()
    selector2.init(cluster2)
    val afterEmptyUpdate = SelectResult()
    selector2.selectForSend("addr", afterEmptyUpdate)
    selector2.registrationsUpdated(RegistrationUpdateEvent("addr", registrations()))
    cluster2.pending!!.succeed(registrations())
    return "plain=${plain.state} afterEmptyUpdate=${afterEmptyUpdate.state}"
}

class DefaultNodeSelectorLitmusTest {
    private fun verify(model: Model) {
        val problems = Problems()
        litmus("selectVsInitialization", model, problems, 20_000, { selectVsInitialization() }, { it == INIT_BOTH_N1 })
        litmus("selectVsUpdate", model, problems, 20_000, { selectVsUpdate() }, { it == UPDATE_OLD || it == UPDATE_NEW })
        litmus("selectThenEmptyUpdate", model, problems, 20_000, { selectThenEmptyUpdate() }, { it == EMPTY_ANSWERED })
        problems.failIfAny()
    }

    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)

    /** The mature model checker: the block throws on an outcome outside the specification. */
    @Test fun classic() {
        val problems = Problems()
        classicLitmus("selectVsInitialization", problems, 10_000) {
            val outcome = selectVsInitialization()
            check(outcome == INIT_BOTH_N1) { "outcome not allowed: $outcome" }
        }
        classicLitmus("selectVsUpdate", problems, 10_000) {
            val outcome = selectVsUpdate()
            check(outcome == UPDATE_OLD || outcome == UPDATE_NEW) { "outcome not allowed: $outcome" }
        }
        classicLitmus("selectThenEmptyUpdate", problems, 10_000) {
            val outcome = selectThenEmptyUpdate()
            check(outcome == EMPTY_ANSWERED) { "outcome not allowed: $outcome" }
        }
        problems.failIfAny()
    }

    companion object {
        init {
            // Static initialisers (Netty PlatformDependent, vert.x classes) and every code path once on the
            // plain JVM, before a checker is attached.
            NettyEnv.touch()
            println(
                "WARMUP selectVsInitialization=${selectVsInitialization()} selectVsUpdate=${selectVsUpdate()} " +
                    "selectThenEmptyUpdate=${selectThenEmptyUpdate()}"
            )
        }
    }
}
