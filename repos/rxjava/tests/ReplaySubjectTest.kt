// RxJava 3.1.12 — ReplaySubject with the unbounded buffer (ArrayList + volatile size).
// Contract (class Javadoc): "Calling onNext(Object), onError(Throwable) and onComplete() is required to be
// serialized", and the subject offers "means to read the retained/cached items in a non-blocking and
// thread-safe manner via hasValue(), getValue(), getValues() or getValues(Object[])".
import io.reactivex.rxjava3.subjects.ReplaySubject
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "x", gen = IntGen::class, conf = "1:3")
class ReplaySubjectUnboundedTest {
    // capacityHint 1: the backing ArrayList grows on the 2nd, 3rd, 4th onNext.
    private val subject = ReplaySubject.create<Int>(1)

    @Operation(nonParallelGroup = "emitter") fun onNext(@Param(name = "x") x: Int) = subject.onNext(x)
    @Operation fun getValue(): Int? = subject.value
    @Operation fun hasValue(): Boolean = subject.hasValue()
    @Operation fun getValues(): List<Any?> = subject.values.toList()

    // The two custom scenarios are the suspected race: the subject holds one value, one thread emits the
    // second one (the ArrayList of capacity 1 reallocates its array) while another thread reads a getter.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                initial { actor(ReplaySubjectUnboundedTest::onNext, 1) }
                parallel {
                    thread { actor(ReplaySubjectUnboundedTest::onNext, 2) }
                    thread { actor(ReplaySubjectUnboundedTest::getValue) }
                }
            }
            addCustomScenario {
                initial { actor(ReplaySubjectUnboundedTest::onNext, 1) }
                parallel {
                    thread { actor(ReplaySubjectUnboundedTest::onNext, 2) }
                    thread { actor(ReplaySubjectUnboundedTest::getValues) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
