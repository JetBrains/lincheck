// alibaba/Sentinel 1.8.10 — com.alibaba.csp.sentinel.slots.block.RuleManager (since 1.8.7), the rule store behind
// FlowRuleManager, DegradeRuleManager and AuthorityRuleManager.
//
// One RuleManager instance is updated in place by the rule managers' property listeners
// (FlowRuleManager.FlowPropertyListener.configUpdate -> flowRules.updateRules(rules), a synchronized method,
// hence the "updater" group) while request threads read it on every entry
// (FlowSlot -> FlowRuleManager.getFlowRules(resource) -> flowRules.getRules(resource)).
//
// Its maps are plain fields (RuleManager.java:32-35):
//   private Map<String, List<R>> originalRules = new HashMap<>();
//   private Map<Pattern, List<R>> regexRules = new HashMap<>();
//   private Map<String, List<R>> regexCacheRules = new HashMap<>();
//   private Map<String, List<R>> simpleRules = new HashMap<>();
// setRules() writes them under synchronized(this) (:173-185); getRules(String) reads them without it (:89-94).
//
// The rules and the rule maps handed to updateRules() are built in the test constructor, i.e. they are safely
// visible to every thread: the only racy publication left is the one inside RuleManager.
import com.alibaba.csp.sentinel.slots.block.RuleManager
import com.alibaba.csp.sentinel.slots.block.flow.FlowRule
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

private fun flowRule(resource: String, count: Double, regex: Boolean): FlowRule {
    val rule = FlowRule(resource)
    rule.setCount(count)
    rule.setRegex(regex)
    return rule
}

/** A rule map as FlowRuleUtil.buildFlowRuleMap produces it: resource name (or pattern) -> rules. */
private fun ruleConfig(resource: String, rule: FlowRule): HashMap<String, List<FlowRule>> {
    val rules = ArrayList<FlowRule>()
    rules.add(rule)
    val config = HashMap<String, List<FlowRule>>()
    config.put(resource, rules)
    return config
}

/** Two regex rules whose patterns are the literals "ra" and "rb". */
private fun twoRegexRules(): HashMap<String, List<FlowRule>> {
    val config = ruleConfig("ra", flowRule("ra", 1.0, true))
    val rules = ArrayList<FlowRule>()
    rules.add(flowRule("rb", 1.0, true))
    config.put("rb", rules)
    return config
}

/**
 * Simple (non-regex) rules only: a rule push replaces the rule of "res" (threshold 1) by another one
 * (threshold 2) while a request reads the rules of "res". The request must see one of the two.
 */
class RuleManagerPublicationTest {
    private val configA = ruleConfig("res", flowRule("res", 1.0, false))
    private val configB = ruleConfig("res", flowRule("res", 2.0, false))
    private val manager = RuleManager<FlowRule>()

    @Operation(nonParallelGroup = "updater")
    fun load(config: Int) { manager.updateRules(if (config == 1) configA else configB) }

    /** The thresholds of the rules of "res" (-1 for a null element). */
    @Operation
    fun thresholds(): List<Int> {
        val result = ArrayList<Int>()
        for (rule in manager.getRules("res")) result.add(if (rule == null) -1 else rule.getCount().toInt())
        return result
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(RuleManagerPublicationTest::load, 1) }
                parallel {
                    thread { actor(RuleManagerPublicationTest::load, 2) }
                    thread { actor(RuleManagerPublicationTest::thresholds) }
                }
            }
        }
    }

    private fun warmUp() { load(1); thresholds(); load(2); thresholds() }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

/**
 * A regex rule whose pattern "res" matches the resource "res" is loaded and its match is cached
 * (regexCacheRules). Then a rule push removes all rules while a request reads the rules of "res".
 * The request must get the rule (1) or no rule (0).
 *
 *   if (regexCacheRules.containsKey(resource)) {              // RuleManager.java:93
 *       result.addAll(regexCacheRules.get(resource));         // :94
 *   ...
 *   synchronized (this) {
 *       ...
 *       regexCacheRules.put(resource, compilers);             // :103
 * against setRules():
 *   if (regexRules.isEmpty()) { this.regexCacheRules = Collections.emptyMap(); return; }   // :176-177
 */
class RuleManagerRegexCacheTest {
    private val regexConfig = ruleConfig("res", flowRule("res", 1.0, true))
    private val emptyConfig = HashMap<String, List<FlowRule>>()
    private val manager = RuleManager<FlowRule>()

    @Operation(nonParallelGroup = "updater")
    fun loadRegexRule() { manager.updateRules(regexConfig) }

    @Operation(nonParallelGroup = "updater")
    fun removeAllRules() { manager.updateRules(emptyConfig) }

    /** The number of rules that apply to "res". */
    @Operation
    fun ruleCount(): Int = manager.getRules("res").size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(RuleManagerRegexCacheTest::loadRegexRule)
                    actor(RuleManagerRegexCacheTest::ruleCount)
                }
                parallel {
                    thread { actor(RuleManagerRegexCacheTest::ruleCount) }
                    thread { actor(RuleManagerRegexCacheTest::removeAllRules) }
                }
            }
        }
    }

    // Initializes java.util.regex, SentinelConfig and RecordLog (with the no-op logger) before the checker starts.
    private fun warmUp() { loadRegexRule(); ruleCount(); removeAllRules(); ruleCount() }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

/**
 * No rule update at all: regex rules are loaded once, then two requests ask for the rules of two resources.
 * "ra" is already in the regex cache; "rb" is resolved for the first time, which puts it into the cache
 * (a plain HashMap) under synchronized(this) — and makes that HashMap grow — while the other request reads
 * the same HashMap without the lock (RuleManager.java:93-94). Each request must get its one rule.
 */
class RuleManagerRegexCacheResizeTest {
    private val regexConfig = twoRegexRules()
    private val manager = RuleManager<FlowRule>()

    @Operation(nonParallelGroup = "updater")
    fun loadRegexRules() { manager.updateRules(regexConfig) }

    @Operation
    fun ruleCountA(): Int = manager.getRules("ra").size

    @Operation
    fun ruleCountB(): Int = manager.getRules("rb").size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            addCustomScenario {
                initial {
                    actor(RuleManagerRegexCacheResizeTest::loadRegexRules)
                    actor(RuleManagerRegexCacheResizeTest::ruleCountA)
                }
                parallel {
                    thread { actor(RuleManagerRegexCacheResizeTest::ruleCountA) }
                    thread { actor(RuleManagerRegexCacheResizeTest::ruleCountB) }
                }
            }
        }
    }

    // Initializes java.util.regex, SentinelConfig and RecordLog (with the no-op logger) before the checker starts.
    private fun warmUp() { loadRegexRules(); ruleCountA(); ruleCountB() }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

/**
 * The scenario of RuleManagerRegexCacheTest with its initial part moved into the constructor:
 * a regex rule whose pattern "res" matches the resource "res" is loaded and the match is cached
 * before the test starts; then a rule push removes all rules while a request reads the rules of "res".
 * The request must get the rule (1) or no rule (0).
 *
 * Why a second class: the initial part of RuleManagerRegexCacheTest runs loops of ten and more iterations
 * (HashMap iteration, java.util.regex), after which the classic checker stopped after a single invocation
 * (see RESULT.md, "Tool gaps and limitations met"). Here the same state is built outside the checked code
 * and the scenario has no initial part.
 */
class FindingRuleManagerRegexCacheNpeTest {
    private val regexConfig = ruleConfig("res", flowRule("res", 1.0, true))
    private val emptyConfig = HashMap<String, List<FlowRule>>()
    private val manager = RuleManager<FlowRule>()

    init {
        manager.updateRules(regexConfig)
        manager.getRules("res")
    }

    @Operation(nonParallelGroup = "updater")
    fun removeAllRules() { manager.updateRules(emptyConfig) }

    /** The number of rules that apply to "res". */
    @Operation
    fun ruleCount(): Int = manager.getRules("res").size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingRuleManagerRegexCacheNpeTest::ruleCount) }
                    thread { actor(FindingRuleManagerRegexCacheNpeTest::removeAllRules) }
                }
            }
        }
    }

    // No warm-up call: JUnit's own instance of this class has already run the constructor above,
    // which initializes java.util.regex, SentinelConfig and RecordLog (with the no-op logger).
    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
