// Tool gap (found with vhr): the classic checker treats every call of a java.security.Principal method as a
// java.nio.file operation and throws "File operations are not supported in Lincheck"
// (DeterministicFileMethodDescriptor.kt: `receiver is Principal && methodSignature in Java.Nio.File.Principal.methods`,
// where the method set is that of java.security.Principal). Spring Security's Authentication extends Principal,
// so every Authentication.getName() in analysed code crashes the run.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A principal that has nothing to do with files. */
class NamedUser(private val user: String) : java.security.Principal {
    override fun getName(): String = user
}

/** The same class without `java.security.Principal` (control). */
class NamedThing(private val user: String) {
    fun getName(): String = user
}

class ToolGapPrincipalGetNameTest {
    private val principal = NamedUser("admin")

    // Expected "admin" from both threads; the classic checker reports "Wow! You've caught a bug in Lincheck"
    // with "IllegalStateException: File operations are not supported in Lincheck".
    @Operation fun name(): String = principal.name

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapPrincipalGetNameTest::name) }
                    thread { actor(ToolGapPrincipalGetNameTest::name) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)

    // Verifier: which calls the descriptor fakes. Each case is a separate classic run of a one-line block;
    // the method fails (the gap is present) when a call on a Principal crashes and the control passes.
    @Test fun classicMembers() {
        val cases = LinkedHashMap<String, Runnable>()
        cases["NamedUser(Principal).getName()"] = Runnable { check(NamedUser("admin").name == "admin") }
        cases["NamedUser(Principal).hashCode()"] = Runnable { NamedUser("admin").hashCode() }
        cases["NamedUser(Principal).toString()"] = Runnable { NamedUser("admin").toString() }
        cases["NamedUser(Principal).equals(null)"] = Runnable { check(!NamedUser("admin").equals(null)) }
        cases["JDK javax.management.remote.JMXPrincipal.getName()"] =
            Runnable { check(javax.management.remote.JMXPrincipal("admin").name == "admin") }
        cases["control NamedThing(no Principal).getName()"] = Runnable { check(NamedThing("admin").getName() == "admin") }
        val outcome = LinkedHashMap<String, String>()
        for ((name, block) in cases) {
            outcome[name] = try {
                Lincheck.runConcurrentTest(5, block)
                "PASS"
            } catch (t: Throwable) {
                val text = t.toString() + " " + (t.message ?: "")
                if (text.contains("File operations are not supported in Lincheck")) "CRASH (File operations are not supported in Lincheck)"
                else "FAIL " + t.javaClass.name
            }
            println("CASE " + name + ": " + outcome[name])
        }
        check(outcome["control NamedThing(no Principal).getName()"] == "PASS") { "control failed" }
        check(outcome.values.none { it.startsWith("CRASH") }) { "gap present: " + outcome }
    }
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
