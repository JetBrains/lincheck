// Verifier's test (no Lincheck): does Pekko 2.0.0 accept NonBlockingBoundedMailbox for several consumers, and does the
// shared BoundedNodeMessageQueue then lose or duplicate messages on real threads?
//  - actorSystem: the documented BalancingPool route (routing.md, `pool-dispatcher { mailbox = ... }`, RouterDocSpec
//    #config-balancing-pool4) and the deprecated dispatcher route (`type = BalancingDispatcherConfigurator`,
//    `mailbox-type = ...`, as in Pekko's ActorMailboxSpec). Every message is counted by the actor that processes it.
//  - threads: four plain threads drain one pre-filled BoundedNodeMessageQueue.
import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.ActorCell
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.actor.Props
import org.apache.pekko.actor.UntypedAbstractActor
import org.apache.pekko.dispatch.BoundedNodeMessageQueue
import org.apache.pekko.dispatch.Envelope
import org.apache.pekko.routing.FromConfig
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import kotlin.concurrent.thread

object VerifyCounts {
    @Volatile var counts = AtomicIntegerArray(1)
    val processed = AtomicInteger()
    val queues: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val threads: MutableSet<String> = ConcurrentHashMap.newKeySet()
}

class VerifyWorker : UntypedAbstractActor() {
    private var reported = false
    override fun onReceive(message: Any?) {
        if (!reported) {
            reported = true
            val q = (getContext() as ActorCell).mailbox().messageQueue()
            VerifyCounts.queues.add("${q.javaClass.name}@${Integer.toHexString(System.identityHashCode(q))}")
        }
        VerifyCounts.threads.add(Thread.currentThread().name)
        VerifyCounts.counts.incrementAndGet(message as Int)
        VerifyCounts.processed.incrementAndGet()
    }
}

class VerifyBalancingNonBlockingBoundedTest {
    private val n = 2_000_000

    private fun report(route: String, sent: Int): Pair<Int, Int> {
        var missing = 0; var extra = 0; var dupMsgs = 0
        val c = VerifyCounts.counts
        for (i in 0 until sent) {
            val k = c.get(i)
            if (k == 0) missing++
            if (k > 1) { dupMsgs++; extra += k - 1 }
        }
        println("$route: sent=$sent processed=${VerifyCounts.processed.get()} missing=$missing " +
            "duplicated-messages=$dupMsgs extra-deliveries=$extra queues=${VerifyCounts.queues} " +
            "consumer-threads=${VerifyCounts.threads.size}")
        return missing to extra
    }

    private fun drive(route: String, send: (Int) -> Unit): Pair<Int, Int> {
        VerifyCounts.counts = AtomicIntegerArray(n)
        VerifyCounts.processed.set(0); VerifyCounts.queues.clear(); VerifyCounts.threads.clear()
        for (i in 0 until n) send(i)
        // Wait until every message is processed, or until nothing has moved for 3 s (lost messages never arrive).
        var last = -1; var still = 0
        while (VerifyCounts.processed.get() < n && still < 30) {
            Thread.sleep(100)
            val p = VerifyCounts.processed.get()
            if (p == last) still++ else { still = 0; last = p }
        }
        return report(route, n)
    }

    @Test fun actorSystem() {
        val config = ConfigFactory.parseString(
            """
            pekko.loglevel = WARNING
            pekko.log-dead-letters = 10
            nbb-mailbox {
              mailbox-type = "org.apache.pekko.dispatch.NonBlockingBoundedMailbox"
              mailbox-capacity = 4000000
            }
            pekko.actor.deployment {
              /workers {
                router = balancing-pool
                nr-of-instances = 4
                pool-dispatcher {
                  mailbox = nbb-mailbox
                }
              }
            }
            nbb-balancing-dispatcher {
              type = "org.apache.pekko.dispatch.BalancingDispatcherConfigurator"
              mailbox-type = "org.apache.pekko.dispatch.NonBlockingBoundedMailbox"
              mailbox-capacity = 4000000
            }
            """.trimIndent()
        ).withFallback(ConfigFactory.defaultReference())
        val system = ActorSystem.create("verify", config)
        try {
            val router = system.actorOf(FromConfig.getInstance().props(Props.create(VerifyWorker::class.java)), "workers")
            val pool = drive("BalancingPool(pool-dispatcher.mailbox = NonBlockingBoundedMailbox)") { router.tell(it, null) }

            val team = (0 until 4).map {
                system.actorOf(Props.create(VerifyWorker::class.java).withDispatcher("nbb-balancing-dispatcher"), "team$it")
            }
            val disp = drive("BalancingDispatcherConfigurator(mailbox-type = NonBlockingBoundedMailbox)") { team[it and 3].tell(it, null) }

            check(pool.first == 0 && pool.second == 0 && disp.first == 0 && disp.second == 0) {
                "messages lost or duplicated: BalancingPool missing=${pool.first} extra=${pool.second}; " +
                    "dispatcher missing=${disp.first} extra=${disp.second}"
            }
        } finally {
            system.terminate()
            system.getWhenTerminated().toCompletableFuture().get(30, TimeUnit.SECONDS)
        }
    }

    @Test fun threads() {
        val rounds = 200; val m = 20_000; val consumers = 4
        var missing = 0; var extra = 0; var badRounds = 0
        repeat(rounds) {
            val q = BoundedNodeMessageQueue(m)
            for (i in 0 until m) q.enqueue(null, Envelope(i, null))
            val counts = AtomicIntegerArray(m)
            val start = CountDownLatch(1)
            val ts = (0 until consumers).map {
                thread {
                    start.await()
                    while (!q.isEmpty()) {
                        val e = q.dequeue()
                        if (e != null) counts.incrementAndGet(e.message() as Int)
                    }
                }
            }
            start.countDown(); ts.forEach { it.join() }
            var bad = false
            for (i in 0 until m) {
                val k = counts.get(i)
                if (k == 0) { missing++; bad = true }
                if (k > 1) { extra += k - 1; bad = true }
            }
            if (bad) badRounds++
        }
        println("threads: rounds=$rounds messages/round=$m consumers=$consumers missing=$missing " +
            "extra-deliveries=$extra rounds-with-errors=$badRounds")
        check(missing == 0 && extra == 0) { "messages lost or duplicated: missing=$missing extra=$extra" }
    }
}
