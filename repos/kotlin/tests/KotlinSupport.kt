// Shared helpers of the kotlin tests.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.jmmhunt.*

/**
 * Prints which jars the classes under test were loaded from, once per JVM.
 *
 * Lincheck runs on kotlin-stdlib 2.2.0; the newest stdlib and kotlin-reflect (2.5.0) are in `lib-first/`, which the
 * scripts put on the class path before Lincheck's own jars.
 */
object LoadedJars {
    private fun origin(className: String): String = try {
        val c = Class.forName(className)
        val version = c.`package`?.implementationVersion
        "$className loaded from ${c.protectionDomain.codeSource?.location}, Implementation-Version=$version"
    } catch (e: Throwable) {
        "$className not loadable: $e"
    }

    init {
        println("KotlinVersion.CURRENT=${KotlinVersion.CURRENT}")
        for (name in listOf(
            "kotlin.Lazy",
            "kotlin.coroutines.SafeContinuation",
            "kotlin.reflect.full.KClasses",
            "org.jetbrains.kotlin.storage.LockBasedStorageManager",
        )) println(origin(name))
        println("lazy {} is ${lazy { 0 }.javaClass.name}, lazy(PUBLICATION) {} is ${lazy(LazyThreadSafetyMode.PUBLICATION) { 0 }.javaClass.name}")
    }

    fun print() = Unit
}

/** Runs the three checkers of a Lincheck operation test with the same settings. */
abstract class ThreeCheckers {
    protected abstract fun options(): LincheckSettings

    /** The mature model checker: interleavings over real memory. */
    @org.junit.Test fun classic() {
        LoadedJars.print()
        Lincheck.runConcurrentTest(options(), this::class.java)
    }

    /** The experimental (event-structure) checker under sequential consistency. */
    @org.junit.Test fun sc() {
        LoadedJars.print()
        options().model(Model.SC).checkOrFail(this::class.java)
    }

    /** The experimental checker under the relaxed Java memory model. */
    @org.junit.Test fun jmm() {
        LoadedJars.print()
        options().model(Model.JMM).checkOrFail(this::class.java)
    }
}
