// openapi-generator 7.28.0 — GlobalSettings: two threads started by a thread that has already used GlobalSettings
// share that thread's Properties object, so one thread's setProperty shows up in the other thread's getProperty.
//
// GlobalSettings keeps "a set of properties specific to the executing thread" (GlobalSettings.java:31) in an
// InheritableThreadLocal (line 41) without overriding childValue: a child thread inherits the parent's Properties
// object itself, not a copy. The scenario models two code generations that run in parallel on threads created by a
// thread that has read a global setting before (DefaultCodegen's and StringUtils' static initializers read one):
// each restricts the APIs to generate the way CodeGenMojo does (CodeGenMojo.java:887) and then reads the setting
// back the way DefaultGenerator does (DefaultGenerator.java:202).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.openapitools.codegen.config.GlobalSettings
import java.util.Properties
import kotlin.concurrent.thread

private const val APIS = "apis" // CodegenConstants.APIS

/** Returns "what run 1 read back,what run 2 read back,what the parent reads afterwards". */
fun twoRunsAfterParentRead(): String {
    GlobalSettings.reset()                      // start from a fresh copy of the system properties
    GlobalSettings.getProperty("hunt.unused")   // the parent reads a setting: its Properties object now exists
    var seen1: String? = "unset"
    var seen2: String? = "unset"
    val run1 = thread {
        GlobalSettings.setProperty(APIS, "Pet")
        seen1 = GlobalSettings.getProperty(APIS)
    }
    val run2 = thread {
        GlobalSettings.setProperty(APIS, "Store")
        seen2 = GlobalSettings.getProperty(APIS)
    }
    run1.join()
    run2.join()
    val parent = GlobalSettings.getProperty(APIS)
    GlobalSettings.reset()
    return "$seen1,$seen2,$parent"
}

/** Each run must read back its own value: "Pet" and "Store". */
private fun ownValues(outcome: String): Boolean = outcome.startsWith("Pet,Store,")

/**
 * Runs [body] with only a few system properties. GlobalSettings.initialValue copies every system property
 * (GlobalSettings.java:46-47); with the JVM's ~60 properties that copy resizes a ConcurrentHashMap to 128 bins,
 * the experimental checker cut the resize loop at its loop bound inside explore() ("hung", the remainder of L32),
 * and with the bound raised one execution of ~4,000 events hit the invocation timeout. The number of properties
 * does not matter to the sharing.
 */
private fun <T> withFewSystemProperties(body: () -> T): T {
    val saved = System.getProperties()
    val few = Properties()
    for (key in listOf("java.version", "java.home", "os.name", "user.dir", "java.io.tmpdir",
        "file.separator", "path.separator", "line.separator", "file.encoding")) {
        saved.getProperty(key)?.let { few.setProperty(key, it) }
    }
    System.setProperties(few)
    try {
        return body()
    } finally {
        System.setProperties(saved)
    }
}

class FindingGlobalSettingsSharedTest {
    private fun checkAll(model: Model) {
        val e = withFewSystemProperties { explore(model, invocations = 2_000) { twoRunsAfterParentRead() } }
        println("run1 || run2, outcomes \"run1,run2,parent\": $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exception, see above" }
        check(e.exhausted) { "not exhausted" }
        val leaked = e.distinctValues.filterNot(::ownValues)
        check(leaked.isEmpty()) { "a run read the other run's setting: $leaked (all outcomes: ${e.distinctValues})" }
    }

    /** With all system properties: the classic checker does not cut a loop that runs alone. */
    @Test fun classic() = Lincheck.runConcurrentTest(2_000) {
        val outcome = twoRunsAfterParentRead()
        check(ownValues(outcome)) { "a run read the other run's setting: \"run1,run2,parent\" = $outcome" }
    }
    @Test fun sc() = checkAll(Model.SC)
    @Test fun jmm() = checkAll(Model.JMM)
}
