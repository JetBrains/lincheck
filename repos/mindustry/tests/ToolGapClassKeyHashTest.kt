// Tool gap G1 (small reproducer): a hash map filled before the run cannot find a key that has no own
// hashCode(), such as a Class object, inside the run. In analysed code every hashCode() call goes to
// Injections.hashCodeDeterministic, which returns identityHashCodeDeterministic(obj) = 0 for an object whose
// hashCode() equals its identity hash (bootstrap/src/sun/nio/ch/lincheck/Injections.java:1058-1075, 1110-1114) —
// also for objects created before the run, whose real identity hash the map used when the key was put.
// Mindustry: Net.getPacketId (Net.java:73-76) looks the packet class up in the static ObjectIntMap packetToId,
// filled by Net's static initialiser, and throws "Unknown packet type" under every checker.
// The reproducer looks a Class key up in a java.util.HashMap and in Arc's ObjectIntMap (the map type of packetToId),
// both filled before the run. Expected: "1/1". Observed under the checkers: a miss.
import arc.struct.ObjectIntMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Filled when the class is initialised, before any checker runs. */
val registry: HashMap<Class<*>, Int> = HashMap<Class<*>, Int>().apply { put(Thread::class.java, 1) }
val arcRegistry: ObjectIntMap<Class<*>> = ObjectIntMap<Class<*>>().apply { put(Thread::class.java, 1) }

fun lookUp(): String {
    val a = registry[Thread::class.java]
    val b = arcRegistry.get(Thread::class.java, -1)
    return (if (a == null) "missing" else a.toString()) + "/" + (if (b == -1) "missing" else b.toString())
}

class ToolGapClassKeyHashTest {
    private fun exploreAll(model: Model) {
        val all = explore(model, invocations = 100) { lookUp() }
        println("== outcomes under $model")
        println(all)
        check(all.failure == null && all.exceptions.isEmpty() && all.distinctValues == setOf("1/1")) {
            "lookup of a key put before the run: ${all.distinctValues}"
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(100) { val o = lookUp(); check(o == "1/1") { "lookup of a key put before the run: $o" } }
    @Test fun sc() = exploreAll(Model.SC)
    @Test fun jmm() = exploreAll(Model.JMM)

    companion object {
        init { check(lookUp() == "1/1") }
    }
}
