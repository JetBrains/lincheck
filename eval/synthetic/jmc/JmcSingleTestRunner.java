import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

import java.io.PrintWriter;

/** Runs exactly one JUnit 5 test method of the JMC integration tests and prints a result marker. */
public final class JmcSingleTestRunner {
    public static void main(String[] args) {
        if (args.length != 2) throw new IllegalArgumentException("Expected <test class> <method>");
        var request = LauncherDiscoveryRequestBuilder.request()
                .selectors(DiscoverySelectors.selectMethod(args[0], args[1])).build();
        var listener = new SummaryGeneratingListener();
        long start = System.nanoTime();
        LauncherFactory.create().execute(request, listener);
        var summary = listener.getSummary();
        double seconds = (System.nanoTime() - start) / 1e9;
        System.out.printf("EVAL_JUNIT started=%d succeeded=%d failed=%d aborted=%d seconds=%.6f%n",
                summary.getTestsStartedCount(), summary.getTestsSucceededCount(),
                summary.getTestsFailedCount(), summary.getTestsAbortedCount(), seconds);
        summary.printFailuresTo(new PrintWriter(System.err, true));
        System.exit(summary.getTestsStartedCount() == 1 && summary.getTestsSucceededCount() == 1 ? 0 : 1);
    }
}
