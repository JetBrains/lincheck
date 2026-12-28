// Diagnostics, not a structure test: why FindingProgressiveDownloaderLostCancelTest times out under sc/jmm
// (30 executions did not finish in 120 s). Explores the same program with tiny budgets and prints the time of each.
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ProbeTest {
    @Test fun downloaderSc() {
        for (budget in intArrayOf(1, 3, 10)) {
            val start = System.nanoTime()
            val e = explore(Model.SC, invocations = budget) { downloadWhileCanceling().toString() }
            println("sc budget=$budget: ${(System.nanoTime() - start) / 1_000_000} ms; $e")
            println(e.stats)
            System.out.flush()
        }
    }
}
