// Tomcat 11.0.29 — org.apache.tomcat.util.modeler.BaseModelMBean (tomcat-coyote): registration of
// notification listeners.
//
// Suspicion (from the source): the two broadcasters are plain fields that addNotificationListener creates
// lazily without any synchronization (BaseModelMBean.java:117, 122, 632-634, 641-643):
//     if (generalBroadcaster == null) { generalBroadcaster = new BaseNotificationBroadcaster(); }
//     generalBroadcaster.addNotificationListener(listener, filter, handback);
// Two threads that register the first listeners of an MBean can each create a broadcaster; the listener
// that went into the overwritten one is never notified.
//
// Scenario: two threads add one listener each, then one notification is sent.
// `send` returns 10 * (deliveries to listener 1) + (deliveries to listener 2): 11 in every sequential order.
import org.apache.tomcat.util.modeler.BaseModelMBean
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import javax.management.Notification
import javax.management.NotificationListener

class CountingListener : NotificationListener {
    @JvmField var deliveries = 0
    override fun handleNotification(notification: Notification?, handback: Any?) {
        deliveries++
    }
}

class BaseModelMBeanListenersTest {
    private val mbean = BaseModelMBean()
    private val listener1 = CountingListener()
    private val listener2 = CountingListener()
    // Created once per test instance, outside the scenario: its fields are never read by the code under test.
    private val notification = Notification("hunt.test", "source", 1L, 0L)

    @Operation fun add1() { mbean.addNotificationListener(listener1, null, null) }
    @Operation fun add2() { mbean.addNotificationListener(listener2, null, null) }

    @Operation fun send(): Int {
        mbean.sendNotification(notification)
        return 10 * listener1.deliveries + listener2.deliveries
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(BaseModelMBeanListenersTest::add1) }
                    thread { actor(BaseModelMBeanListenersTest::add2) }
                }
                post { actor(BaseModelMBeanListenersTest::send) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
