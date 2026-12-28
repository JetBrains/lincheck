// Elasticsearch 9.5.6 — org.elasticsearch.action.support.SubscribableListener: a lock-free listener that fans its
// result out to subscribers. Subscribers wait in a linked list whose head is CASed through a volatile field,
// while the links themselves (`Cell.next`) are plain fields that the completing thread reads and rewrites.
//
// NOT RUN. The results a SubscribableListener stores are Java records (SuccessResult, FailureResult), and the
// experimental checker cannot access record fields (see RESULT.md, tool gaps), so `sc` and `jmm` would only crash;
// the class would also have been a fourth structure, beyond the limit of this pass. Kept for a later run.
import hunt.Case
import hunt.EsBootstrap
import hunt.Hunt
import org.elasticsearch.action.ActionListener
import org.elasticsearch.action.support.SubscribableListener
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.Model
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** A subscriber that remembers the last result it was completed with and how often it was completed. */
class RecordingListener : ActionListener<Int> {
    @Volatile private var result = 0
    private val completions = AtomicInteger()

    override fun onResponse(response: Int) {
        result = response
        completions.incrementAndGet()
    }

    override fun onFailure(e: Exception) {
        result = FAILED
        completions.incrementAndGet()
    }

    /** `10 * result + number of completions`; 0 for a subscriber that was never completed. */
    fun code(): Int = 10 * result + completions.get()

    companion object {
        const val FAILED = 9
    }
}

class SubscribableListenerTest {
    private val listener = SubscribableListener<Int>()
    private val subscribers: Array<RecordingListener> = arrayOf(RecordingListener(), RecordingListener(), RecordingListener())
    private val failure = Exception("failed")

    /** Subscribes one of three pre-created subscribers. */
    @Operation fun add(slot: Int) { listener.addListener(subscribers[slot]) }
    @Operation fun complete(value: Int) { listener.onResponse(value) }
    @Operation fun fail() { listener.onFailure(failure) }
    @Operation fun isDone(): Boolean = listener.isDone()

    /** [RecordingListener.code] of the three subscribers as the decimal digit pairs of one number: s2 s1 s0. */
    @Operation fun state(): Int = subscribers[0].code() + 100 * subscribers[1].code() + 10000 * subscribers[2].code()

    private fun base(): LincheckSettings = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = Hunt.cap(3000)
        }
    }

    private fun cases(): List<Case> = listOf(
        // Two threads subscribe while one of them completes: every subscriber gets the result exactly once.
        Case("subscribe-vs-complete") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread {
                                actor(SubscribableListenerTest::add, 0)
                                actor(SubscribableListenerTest::add, 1)
                            }
                            thread {
                                actor(SubscribableListenerTest::add, 2)
                                actor(SubscribableListenerTest::complete, 7)
                            }
                        }
                        post {
                            actor(SubscribableListenerTest::isDone)
                            actor(SubscribableListenerTest::state)
                        }
                    }
                }
            }
        },
        // Two competing completions, one of them a failure, and a late subscriber: one result for everybody.
        Case("complete-vs-fail") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        initial {
                            actor(SubscribableListenerTest::add, 0)
                            actor(SubscribableListenerTest::add, 1)
                        }
                        parallel {
                            thread { actor(SubscribableListenerTest::complete, 1) }
                            thread {
                                actor(SubscribableListenerTest::fail)
                                actor(SubscribableListenerTest::add, 2)
                            }
                        }
                        post {
                            actor(SubscribableListenerTest::state)
                        }
                    }
                }
            }
        },
        // The same subscriber twice, and a subscriber added by the completing thread after the completion.
        Case("double-subscribe-vs-complete") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread {
                                actor(SubscribableListenerTest::add, 0)
                                actor(SubscribableListenerTest::add, 0)
                            }
                            thread {
                                actor(SubscribableListenerTest::complete, 7)
                                actor(SubscribableListenerTest::add, 1)
                            }
                        }
                        post {
                            actor(SubscribableListenerTest::state)
                        }
                    }
                }
            }
        },
        // Three threads: two subscribers race for the list head while a third thread completes.
        Case("two-subscribers-vs-complete") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread { actor(SubscribableListenerTest::add, 0) }
                            thread { actor(SubscribableListenerTest::add, 1) }
                            thread { actor(SubscribableListenerTest::complete, 7) }
                        }
                        post {
                            actor(SubscribableListenerTest::state)
                        }
                    }
                }
            }
        },
    )

    @Test fun classic() = Hunt.run(SubscribableListenerTest::class.java, null, cases())
    @Test fun sc() = Hunt.run(SubscribableListenerTest::class.java, Model.SC, cases())
    @Test fun jmm() = Hunt.run(SubscribableListenerTest::class.java, Model.JMM, cases())

    companion object {
        init {
            // Class initializers must not run for the first time inside a checked execution.
            EsBootstrap.ensure()
            val succeeded = SubscribableListenerTest()
            succeeded.add(0)
            succeeded.add(1)
            succeeded.add(2)
            succeeded.complete(7)
            succeeded.add(0)
            succeeded.isDone()
            succeeded.state()
            val failed = SubscribableListenerTest()
            failed.add(0)
            failed.fail()
            failed.add(1)
            failed.state()
        }
    }
}
