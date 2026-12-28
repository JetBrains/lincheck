// Shared output helper of the litmus (explore) tests of this directory.
import org.jetbrains.lincheck.jmmhunt.Exploration

/** Prints the outcome histogram, the checker's own failure (if any) and the exploration statistics. */
fun <T> printExploration(title: String, e: Exploration<T>) {
    println("==== $title")
    println(e)
    println("stats: ${e.stats}")
}
