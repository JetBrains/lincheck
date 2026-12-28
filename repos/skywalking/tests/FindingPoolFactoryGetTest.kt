// SkyWalking OAP 10.1.0 — consumer.ConsumerPoolFactory ("global management for all Consumer Pool"):
// createIfAbsent() is synchronized, get() reads the same java.util.HashMap without any lock.
// Twelve pools are registered; one thread registers the thirteenth (the HashMap grows from 16 to 32 buckets)
// while another thread looks up the first pool, which has been registered all the time.
import org.apache.skywalking.oap.server.library.datacarrier.consumer.ConsumerPool
import org.apache.skywalking.oap.server.library.datacarrier.consumer.ConsumerPoolFactory
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.Callable

private val UNSAFE: sun.misc.Unsafe =
    sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as sun.misc.Unsafe }

/** Pool names with their hash codes already cached, so that every invocation performs the same memory accesses. */
private val NAMES: List<String> = List(13) { "pool-$it" }.onEach { it.hashCode() }

/**
 * ConsumerPoolFactory is an enum with the single constant INSTANCE, whose map would leak from one invocation into
 * the next. Every invocation therefore gets its own instance in the state the enum constructor leaves behind
 * (`pools = new HashMap<>()`); createIfAbsent() and get() are the library's unmodified methods.
 */
private fun freshFactory(): ConsumerPoolFactory {
    val factory = UNSAFE.allocateInstance(ConsumerPoolFactory::class.java) as ConsumerPoolFactory
    val pools = ConsumerPoolFactory::class.java.getDeclaredField("pools")
    UNSAFE.putObject(factory, UNSAFE.objectFieldOffset(pools), HashMap<String, ConsumerPool>())
    return factory
}

class FindingPoolFactoryGetTest {
    private val factory = freshFactory()

    @Operation fun createIfAbsent(n: Int): Boolean = factory.createIfAbsent(NAMES[n], Callable<ConsumerPool> { ManualPool<Any>() })
    @Operation fun isRegistered(n: Int): Boolean = factory.get(NAMES[n]) != null

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { for (n in 0 until 12) actor(FindingPoolFactoryGetTest::createIfAbsent, n) }
                parallel {
                    thread { actor(FindingPoolFactoryGetTest::createIfAbsent, 12) }
                    thread { actor(FindingPoolFactoryGetTest::isRegistered, 0) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
