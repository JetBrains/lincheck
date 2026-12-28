// Netty 4.2.21.Final — io.netty.util.DefaultAttributeMap: a copy-on-write sorted array of attributes behind one
// volatile field updated by CAS; every attribute is an AtomicReference.
// Contract: AttributeMap "Implementations must be Thread-safe"; attr(key) "will never return null, but may return
// an Attribute which does not have a value set yet"; hasAttr "Returns true if and only if the given Attribute
// exists in this AttributeMap"; Attribute "may be updated atomically and so is thread-safe".
// Left out: the deprecated remove()/getAndRemove(), whose Javadoc warns that a removed attribute keeps being
// used by threads that already hold it ("special caution should be taken").
import io.netty.util.AttributeKey
import io.netty.util.DefaultAttributeMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "k", gen = IntGen::class, conf = "0:1")
@Param(name = "v", gen = IntGen::class, conf = "1:2")
class DefaultAttributeMapTest {
    companion object {
        init { NettyWarmUp.touch() }
        private val KEY0: AttributeKey<Int> = AttributeKey.valueOf("jmmhunt.key0")
        private val KEY1: AttributeKey<Int> = AttributeKey.valueOf("jmmhunt.key1")
    }

    private val map = DefaultAttributeMap()
    private fun key(k: Int): AttributeKey<Int> = if (k == 0) KEY0 else KEY1

    @Operation fun hasAttr(@Param(name = "k") k: Int): Boolean = map.hasAttr(key(k))
    @Operation fun get(@Param(name = "k") k: Int): Int? = map.attr(key(k)).get()
    @Operation fun set(@Param(name = "k") k: Int, @Param(name = "v") v: Int) = map.attr(key(k)).set(v)
    @Operation fun getAndSet(@Param(name = "k") k: Int, @Param(name = "v") v: Int): Int? = map.attr(key(k)).getAndSet(v)
    @Operation fun setIfAbsent(@Param(name = "k") k: Int, @Param(name = "v") v: Int): Int? =
        map.attr(key(k)).setIfAbsent(v)
    @Operation fun compareAndSet(
        @Param(name = "k") k: Int, @Param(name = "v") expected: Int, @Param(name = "v") update: Int,
    ): Boolean = map.attr(key(k)).compareAndSet(expected, update)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
