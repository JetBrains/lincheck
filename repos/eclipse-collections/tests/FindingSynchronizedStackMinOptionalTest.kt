// Eclipse Collections 13.0.0 — SynchronizedStack does not override minOptional(), maxOptional(),
// minByOptional() and maxByOptional(), so it inherits the default of RichIterable (RichIterable.java:753-760):
//     if (this.isEmpty()) return Optional.empty();
//     return Optional.of(this.min());
// isEmpty() and min() take the lock one after the other; a pop() in between empties the stack and min() throws
// NoSuchElementException, although minOptional() is documented to return Optional.empty() for an empty container.
//
// One element; minOptional() races with the pop() that removes it. Sequentially the answers are
// Optional[1] (before the pop) or Optional.empty (after it); the test maps Optional.empty to null.
import org.eclipse.collections.impl.stack.mutable.ArrayStack
import org.eclipse.collections.impl.stack.mutable.SynchronizedStack
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.EmptyStackException

class FindingSynchronizedStackMinOptionalTest {
    private val stack = SynchronizedStack<Int>(ArrayStack.newStack<Int>())

    @Operation fun push(x: Int) = stack.push(x)
    @Operation fun pop(): Int? = try { stack.pop() } catch (e: EmptyStackException) { -1 }
    @Operation fun minOptional(): Int? = stack.minOptional().orElse(null)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingSynchronizedStackMinOptionalTest::push, 1) }
                parallel {
                    thread { actor(FindingSynchronizedStackMinOptionalTest::minOptional) }
                    thread { actor(FindingSynchronizedStackMinOptionalTest::pop) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
