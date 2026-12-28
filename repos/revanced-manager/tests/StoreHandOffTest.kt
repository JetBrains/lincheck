// ReVanced Manager @2a88257b — programs P3 and P4 of StoreTest (StoreTest.kt) in a class of their own: StoreTest's
// classic run reached only P1 and P2 within 120 s (out/logs/StoreTest.classic.log); the programs are the same functions.
import org.jetbrains.lincheck.jmmhunt.Model
import org.junit.Test

class StoreHandOffTest {
    private val programs = arrayOf(
        "P3 two senders to the waiting runner" to ::storeTwoSendersToWaitingRunner,
        "P4 dispatch while the runner is busy" to ::storeDispatchWhileRunnerBusy,
    )

    @Test fun classic() {
        printCoroutinesJar()
        classicAll(150, *programs)
    }

    @Test fun sc() {
        printCoroutinesJar()
        exploreAll(Model.SC, 1000, *programs)
    }

    @Test fun jmm() {
        printCoroutinesJar()
        exploreAll(Model.JMM, 1000, *programs)
    }
}
