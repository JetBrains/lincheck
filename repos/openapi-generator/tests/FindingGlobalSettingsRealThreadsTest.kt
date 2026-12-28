// Verifier's real-thread check of F1 (plain JUnit, no Lincheck): GlobalSettings keeps its Properties in an
// InheritableThreadLocal without childValue (GlobalSettings.java:41-50), so a thread created by a thread that already
// holds its Properties gets that same object. Four cases, each on fresh real threads:
//
// 1. online: the shape of the online service. GenApiService's static initializer runs on Spring's main thread and
//    instantiates every generator (GenApiService.java:67-80), so DefaultCodegen's static initializer reads a global
//    setting there (DefaultCodegen.java:165); Tomcat then prestarts its request threads from the same main thread.
//    Here the parent runs DefaultCodegen's static initializer and then prestarts two worker threads. Request 1 runs
//    the two writers of the online path (N4jsClientCodegen.processOpts sets skipFormModel=false,
//    N4jsClientCodegen.java:162; DefaultCodegen.processOpts with generateAliasAsModel=true calls
//    ModelUtils.setGenerateAliasAsModel, DefaultCodegen.java:449 and ModelUtils.java:112) and then resets as
//    DefaultGenerator.generate() does at its end (DefaultGenerator.java:1369). Request 2, on the other worker, reads
//    what DefaultGenerator.java:467 and ModelUtils.java:108 read. Expected: "skipFormModel=null,aliasAsModel=false".
// 2. control: the same, but the parent has no Properties when it creates the workers. Must be clean.
// 3. batch: the parent holds Properties, but every request starts with GlobalSettings.reset(), as
//    GenerateBatch's runner does (GenerateBatch.java:208). Must be clean.
// 4. apis: two threads started by a parent that has read a setting; thread 1 sets apis=Pet, thread 2 then sets
//    apis=Store, thread 1 then reads apis back (CodeGenMojo.java:887 writes it, DefaultGenerator.java:202 reads it).
//    Expected: "Pet".
import org.junit.Test
import org.openapitools.codegen.CodegenConstants
import org.openapitools.codegen.DefaultCodegen
import org.openapitools.codegen.config.GlobalSettings
import org.openapitools.codegen.languages.N4jsClientCodegen
import org.openapitools.codegen.utils.ModelUtils
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class FindingGlobalSettingsRealThreadsTest {
    private val clean = "skipFormModel=null,aliasAsModel=false"

    /** A one-thread pool whose thread is created now, by the calling thread (as Tomcat's executor does). */
    private fun prestartedWorker(name: String): ThreadPoolExecutor =
        ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue()) { r -> Thread(r, name) }
            .also { it.prestartAllCoreThreads() }

    private fun <T> ThreadPoolExecutor.request(body: () -> T): T = submit(Callable { body() }).get(120, TimeUnit.SECONDS)

    /** Request 1 on one worker, then request 2 on the other; returns what request 2 reads. */
    private fun twoRequests(resetFirst: Boolean): String {
        val worker1 = prestartedWorker("worker-1")
        val worker2 = prestartedWorker("worker-2")
        try {
            worker1.request {
                if (resetFirst) GlobalSettings.reset()
                N4jsClientCodegen().processOpts()
                DefaultCodegen().apply { additionalProperties()[CodegenConstants.GENERATE_ALIAS_AS_MODEL] = "true" }
                    .processOpts()
                GlobalSettings.reset()
            }
            return worker2.request {
                if (resetFirst) GlobalSettings.reset()
                "skipFormModel=${GlobalSettings.getProperty(CodegenConstants.SKIP_FORM_MODEL)}," +
                    "aliasAsModel=${ModelUtils.isGenerateAliasAsModel()}"
            }
        } finally {
            worker1.shutdown()
            worker2.shutdown()
        }
    }

    private fun apisCase(): String {
        GlobalSettings.reset()
        GlobalSettings.getProperty("hunt.parent")
        val set1 = CountDownLatch(1)
        val set2 = CountDownLatch(1)
        var seen1: String? = "unset"
        val run1 = thread(name = "run-1") {
            GlobalSettings.setProperty(CodegenConstants.APIS, "Pet")
            set1.countDown()
            set2.await()
            seen1 = GlobalSettings.getProperty(CodegenConstants.APIS)
        }
        val run2 = thread(name = "run-2") {
            set1.await()
            GlobalSettings.setProperty(CodegenConstants.APIS, "Store")
            set2.countDown()
        }
        run1.join()
        run2.join()
        GlobalSettings.reset()
        return seen1.toString()
    }

    @Test fun realThreads() {
        // 1. online. Must run first: DefaultCodegen's static initializer runs here, on the parent.
        GlobalSettings.reset()
        DefaultCodegen()
        val online = twoRequests(resetFirst = false)
        val onlineParent = "skipFormModel=${GlobalSettings.getProperty(CodegenConstants.SKIP_FORM_MODEL)}," +
            "aliasAsModel=${ModelUtils.isGenerateAliasAsModel()}"
        // 2. control: the parent has no Properties when it creates the workers.
        GlobalSettings.reset()
        val control = twoRequests(resetFirst = false)
        // 3. batch: the parent has Properties, every request resets first.
        GlobalSettings.reset()
        GlobalSettings.getProperty("hunt.parent")
        val batch = twoRequests(resetFirst = true)
        GlobalSettings.reset()
        // 4. apis.
        val apis = apisCase()

        println("REALTHREADS case=online request2=$online parentAfterwards=$onlineParent expected=$clean")
        println("REALTHREADS case=control request2=$control expected=$clean")
        println("REALTHREADS case=batch request2=$batch expected=$clean")
        println("REALTHREADS case=apis run1ReadBack=$apis expected=Pet")
        check(control == clean && batch == clean) { "the controls are not clean: the test is wrong" }
        check(online == clean && apis == "Pet") {
            "settings leaked between threads: online request 2 read $online, run 1 read back apis=$apis"
        }
    }
}
