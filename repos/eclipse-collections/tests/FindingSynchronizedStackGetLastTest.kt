// Eclipse Collections 13.0.0 — SynchronizedStack.getLast() calls the delegate without holding the lock
// (SynchronizedStack.java:683-686), unlike every other accessor of the class, so it reads the ArrayStack
// (a FastList: plain `size` and `items`) while a synchronized push()/pop() is modifying it.
//
// getLast() of a non-empty stack returns its bottom element and of an empty stack throws EmptyStackException;
// the test maps the exception to -1 so that a returned null stays distinguishable.
import org.eclipse.collections.impl.stack.mutable.ArrayStack
import org.eclipse.collections.impl.stack.mutable.SynchronizedStack
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.EmptyStackException

class FindingSynchronizedStackGetLastTest {
    private val stack = SynchronizedStack<Int>(ArrayStack.newStack<Int>())

    @Operation fun push(x: Int) = stack.push(x)
    @Operation fun pop(): Int? = try { stack.pop() } catch (e: EmptyStackException) { -1 }
    @Operation fun getLast(): Int? = try { stack.getLast() } catch (e: EmptyStackException) { -1 }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
        }
    }
        // One element; getLast() races with the pop() that removes it: 1 or -1 are the sequential answers.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(FindingSynchronizedStackGetLastTest::push, 1) }
                    parallel {
                        thread { actor(FindingSynchronizedStackGetLastTest::getLast) }
                        thread { actor(FindingSynchronizedStackGetLastTest::pop) }
                    }
                }
            }
        }
        // Empty stack; getLast() races with the first push(): -1 or 1 are the sequential answers.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(FindingSynchronizedStackGetLastTest::getLast) }
                        thread { actor(FindingSynchronizedStackGetLastTest::push, 1) }
                    }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
