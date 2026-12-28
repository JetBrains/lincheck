// Shared helpers of the Guava tests.
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future

/** A comparable description of a future's state: "pending", "value=…", "failed" or "cancelled". */
fun <T> stateOf(f: Future<T>): String =
    if (!f.isDone) "pending"
    else try {
        "value=" + f.get()
    } catch (e: ExecutionException) {
        "failed"
    } catch (e: CancellationException) {
        "cancelled"
    }
