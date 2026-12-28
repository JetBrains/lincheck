// Telegram-Android @4a0740dc — org.telegram.messenger.AccountInstance (TMessagesProj/src/main/java/org/telegram/
// messenger/AccountInstance.java). getInstance(num) is double-checked locking over a plain slot of a static array
// (lines 11-23): the first check reads `Instance[num]` with a plain array load outside the lock, and the creator
// stores the new object into the slot with a plain array store. The `volatile` on the array field only orders the
// read of the array reference, not of its elements. The object's only field, `currentAccount` (line 10), is not
// final; it is set in the constructor (line 26). A thread that finds the slot non-null without taking the lock has
// no happens-before edge to the creator and may read `currentAccount` = 0, i.e. account 0 instead of account 1.
// The same getInstance shape is used by 32 more singletons of the app (see RESULT.md).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.telegram.messenger.AccountInstance

class FindingAccountInstanceDclTest {
    // The singleton array is static: every invocation starts with no instance for the account.
    init { slots[ACCOUNT] = null }

    /** Any thread asks for the second account's AccountInstance and the account it belongs to. */
    @Operation fun account(): Int = AccountInstance.getInstance(ACCOUNT).currentAccount

    // Two threads ask for the instance at the same time; both must get one that belongs to account 1.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingAccountInstanceDclTest::account) }
                    thread { actor(FindingAccountInstanceDclTest::account) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val ACCOUNT = 1

        /** `AccountInstance.Instance`, read once by reflection outside the scenarios. */
        @Suppress("UNCHECKED_CAST")
        val slots = AccountInstance::class.java.getDeclaredField("Instance")
            .apply { isAccessible = true }.get(null) as Array<AccountInstance?>
    }
}
