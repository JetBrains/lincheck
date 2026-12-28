// Apache Dubbo 3.3.7 (dubbo-common) — org.apache.dubbo.common.reference.ReferenceCountedResource
// ("inspired by Netty"; no subclass in Dubbo 3.3.7 itself): the owner drops the last reference while two
// other threads try to take one.
//
// Suspicion (plain interleavings; the counter is volatile and only touched through an AtomicLongFieldUpdater):
// retain() is `getAndIncrement`, then, when the old count was <= 0, `getAndDecrement` and
// `throw new AssertionError("This instance has been destroyed")` (ReferenceCountedResource.java:40-47).
// Between the increment and the decrement of a failing retain() the counter of a destroyed resource is 1,
// so a second retain() sees an old count > 0 and succeeds; its release() then runs destroy() a second time.
import org.apache.dubbo.common.reference.ReferenceCountedResource
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class CountingResource : ReferenceCountedResource() {
    val destroyCalls = AtomicInteger()
    override fun destroy() { destroyCalls.incrementAndGet() }
}

// Class loading and static initialisers (Dubbo's LoggerFactory) happen here, before a checker is attached.
private fun warmUpResource() {
    val resource = CountingResource()
    resource.retain()
    resource.release()
    resource.release()
    try { resource.retain() } catch (e: AssertionError) { }
    resource.destroyCalls.get()
}

class FindingRefCountResurrectionTest {
    private val resource = CountingResource()      // reference count 1, held by the "owner"

    // true = a reference was taken; false = "This instance has been destroyed"
    @Operation fun retain(): Boolean = try { resource.retain(); true } catch (e: AssertionError) { false }

    // true = this call dropped the last reference and ran destroy()
    @Operation fun release(): Boolean = resource.release()

    @Operation fun destroyCalls(): Int = resource.destroyCalls.get()

    // The owner releases its reference while two other threads try to retain the resource.
    // Either a retain comes first (then release() returns false and nothing is destroyed),
    // or release() returns true and both retains must fail.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingRefCountResurrectionTest::release) }
                    thread { actor(FindingRefCountResurrectionTest::retain) }
                    thread { actor(FindingRefCountResurrectionTest::retain) }
                }
                post { actor(FindingRefCountResurrectionTest::destroyCalls) }
            }
        }
    }

    @Test fun classic() { warmUpResource(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUpResource(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUpResource(); options().model(Model.JMM).checkOrFail(this::class.java) }
}
