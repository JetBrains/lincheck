// Verifier's reduction of the agent's G2 (FindingServerAckRollbackTest.classic: "The execution has hung"; one thread
// at the entry of the synchronized MemoryClientIdentityBatch.removePositionRange, the other inside it, parked by
// Injections.onAwaitLoopPath inside CLDRLocaleProviderAdapter.<clinit>, which the String.format of
// MemoryMetaManager.java:152 runs the first time a number is formatted in the JVM).
//
// The program: thread 2 formats a number inside a synchronized method, thread 1 calls another synchronized method
// of the same object. Both return at once in the JVM. `classicCold` is the first formatting of a number in the JVM
// (inside the run); `classicWarm` formats a number before the run, so the JDK locale providers are initialised
// outside it.
import org.jetbrains.lincheck.Lincheck
import org.junit.Test

class FormatGuard {
    @Synchronized fun format(): String = String.format("%d", 1)
    @Synchronized fun touch(): Int = 1
}

class FormatToucher(private val g: FormatGuard, private val out: IntArray) : Runnable {
    override fun run() { out[0] = g.touch() }
}

class FormatFormatter(private val g: FormatGuard, private val out: Array<String?>) : Runnable {
    override fun run() { out[0] = g.format() }
}

fun formatProgram(): String {
    val g = FormatGuard()
    val touched = IntArray(1)
    val formatted = arrayOfNulls<String>(1)
    val t1 = Thread(FormatToucher(g, touched))
    val t2 = Thread(FormatFormatter(g, formatted))
    t1.start(); t2.start()
    t1.join(); t2.join()
    return "" + touched[0] + "/" + formatted[0]
}

/** Whether the JDK's CLDR locale provider is still uninitialised (sun.misc.Unsafe.shouldBeInitialized), or "unknown". */
fun cldrUninitialised(): String = try {
    val f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
    f.isAccessible = true
    val unsafe = f.get(null)
    val c = Class.forName("sun.util.cldr.CLDRLocaleProviderAdapter", false, null)
    "" + unsafe.javaClass.getMethod("shouldBeInitialized", Class::class.java).invoke(unsafe, c)
} catch (e: Throwable) {
    "unknown ($e)"
}

class ToolGapClinitHangTest {
    private fun runClassic() = Lincheck.runConcurrentTest(200) {
        val r = formatProgram()
        check(r == "1/1") { "unexpected result $r" }
    }

    @Test fun classicCold() {
        println("HUNT_CLDR uninitialised before the run: ${cldrUninitialised()}")
        runClassic()
        println("HUNT_SUMMARY classicCold passed")
    }

    @Test fun classicWarm() {
        check(String.format("%d", 1) == "1")
        println("HUNT_CLDR uninitialised before the run: ${cldrUninitialised()}")
        runClassic()
        println("HUNT_SUMMARY classicWarm passed")
    }
}
