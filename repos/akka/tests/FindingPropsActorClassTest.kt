// akka-actor 2.8.8 — akka.actor.Props: "immutable, so it is thread-safe and fully shareable", yet
// actorClass() fills a plain (non-volatile) cache field and then reads that field a second time
// (Props.scala:136-141): `if (_cachedActorClass eq null) _cachedActorClass = ...; _cachedActorClass`.
import akka.actor.Props
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.concurrent.thread

object PropsFixture {
    /** `akka.actor.Props.EmptyActor`, the concrete actor class behind `Props.empty`. */
    @JvmField val ACTOR_CLASS: Class<*> = Class.forName("akka.actor.Props\$EmptyActor")

    /** Loads and initialises `Props` and what it needs once, outside the model checker. */
    fun warmUp() {
        check(Props.create(ACTOR_CLASS).actorClass() == ACTOR_CLASS)
    }
}

/** One `Props`, created through the Java API and handed to two threads that both ask for its actor class. */
class FindingPropsActorClassTest {
    private val props: Props = Props.create(PropsFixture.ACTOR_CLASS)   // a fresh Props per invocation

    @Operation fun actorClass(): String {
        val c: Class<*>? = props.actorClass()
        return c?.name ?: "null"
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingPropsActorClassTest::actorClass) }
                    thread { actor(FindingPropsActorClassTest::actorClass) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/** The same program as a litmus test: the complete set of outcomes instead of the first failure. */
class PropsActorClassLitmusTest {
    private fun outcomes(model: Model): Exploration<String> {
        PropsFixture.warmUp()
        val e = explore(model, invocations = 5_000) {
            val props = Props.create(PropsFixture.ACTOR_CLASS)
            var a: Class<*>? = null
            var b: Class<*>? = null
            val t1 = thread { a = props.actorClass() }
            val t2 = thread { b = props.actorClass() }
            t1.join(); t2.join()
            (if (a == null) "null" else "class") + "/" + (if (b == null) "null" else "class")
        }
        println(e); println(e.stats)
        assertNull(e.failure)
        assertTrue(e.exceptions.isEmpty())
        return e
    }

    @Test fun sc() = assertEquals(setOf("class/class"), outcomes(Model.SC).distinctValues)
    @Test fun jmm() = assertEquals(setOf("class/class"), outcomes(Model.JMM).distinctValues)
}
