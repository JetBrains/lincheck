// alibaba/Sentinel 1.8.10 — com.alibaba.csp.sentinel.property.DynamicSentinelProperty: a listener is added
// (XxxRuleManager.register2Property -> property.addListener) while a data source pushes a new value
// (property.updateValue).
//
//   protected Set<PropertyListener<T>> listeners = new CopyOnWriteArraySet<>();   // DynamicSentinelProperty.java:25
//   private T value = null;                                                       // :26, plain
//
//   public void addListener(PropertyListener<T> listener) {
//       listeners.add(listener);                                                  // :38
//       listener.configLoad(value);                                               // :39, plain read of value
//   }
//   public boolean updateValue(T newValue) {
//       if (isEqual(value, newValue)) { return false; }
//       ...
//       value = newValue;                                                         // :54, plain write
//       for (PropertyListener<T> listener : listeners) {                          // :55
//           listener.configUpdate(newValue);                                      // :56
//       }
//       return true;
//   }
//
// SentinelProperty Javadoc: "This class holds current value of the config, and is responsible for informing all
// PropertyListeners added on this when the config is updated." and, for addListener, "After the listener is
// added, updateValue(Object) will inform the listener if needed."
import com.alibaba.csp.sentinel.property.DynamicSentinelProperty
import com.alibaba.csp.sentinel.property.PropertyListener
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * A listener shaped like the rule managers' listeners (e.g. FlowRuleManager.FlowPropertyListener):
 * both callbacks are synchronized and install the value they are given.
 */
class InstallingListener : PropertyListener<Int> {
    private var current = 0          // the config the listener holds now; 0 stands for "none" (null)
    private var gotOne = false       // whether the value 1 was ever delivered, by either callback

    @Synchronized override fun configUpdate(value: Int?) { install(value) }
    @Synchronized override fun configLoad(value: Int?) { install(value) }

    private fun install(value: Int?) {
        current = if (value == null) 0 else value
        if (value == 1) gotOne = true
    }

    @Synchronized fun installed(): Int = current
    @Synchronized fun everGotOne(): Boolean = gotOne
}

/**
 * Was the listener told the new value at all? Under sequential consistency always: either updateValue
 * iterates after the listener was added and calls configUpdate(1), or addListener reads `value` after
 * updateValue wrote it and calls configLoad(1).
 */
class PropertyListenerMissedUpdateTest {
    private val property = DynamicSentinelProperty<Int>()
    private val listener = InstallingListener()

    @Operation fun update(): Boolean = property.updateValue(1)
    @Operation fun register() { property.addListener(listener) }
    @Operation fun everGotOne(): Boolean = listener.everGotOne()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(PropertyListenerMissedUpdateTest::update) }
                    thread { actor(PropertyListenerMissedUpdateTest::register) }
                }
                post { actor(PropertyListenerMissedUpdateTest::everGotOne) }
            }
        }
    }

    // Initializes RecordLog (with the no-op logger) before the checker starts.
    private fun warmUp() { update(); register(); everGotOne() }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

/**
 * Which value does the listener hold when both calls have returned? In either sequential order it is 1,
 * the property's value.
 */
class PropertyListenerStaleLoadTest {
    private val property = DynamicSentinelProperty<Int>()
    private val listener = InstallingListener()

    @Operation fun update(): Boolean = property.updateValue(1)
    @Operation fun register() { property.addListener(listener) }
    @Operation fun installed(): Int = listener.installed()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(PropertyListenerStaleLoadTest::update) }
                    thread { actor(PropertyListenerStaleLoadTest::register) }
                }
                post { actor(PropertyListenerStaleLoadTest::installed) }
            }
        }
    }

    private fun warmUp() { update(); register(); installed() }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}
