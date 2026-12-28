// dataease/dataease @ 22b2fe0 — fakes for io.dataease.ai.engine.runtime.AiAdmission in its local
// (single-node, `spring.cache.type` other than redis, no `distributed` profile) mode.
import io.dataease.ai.dao.entity.CoreAiSetting
import io.dataease.ai.dao.repository.CoreAiSettingRepository
import io.dataease.ai.engine.runtime.AiAdmission
import org.springframework.beans.factory.ObjectProvider
import org.springframework.data.redis.connection.RedisConnectionFactory
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.lang.reflect.Proxy
import java.util.Optional

/** No Redis connection factory: the constructor leaves `redis` null and the local queue is used. */
object NoRedis : ObjectProvider<RedisConnectionFactory> {
    override fun getIfAvailable(): RedisConnectionFactory? = null
}

private val UNSUPPORTED_REPOSITORY = Proxy.newProxyInstance(
    CoreAiSettingRepository::class.java.classLoader, arrayOf(CoreAiSettingRepository::class.java)
) { _, method, _ -> throw UnsupportedOperationException(method.name) } as CoreAiSettingRepository

/** The configuration row: `admissionPolicy(rowVersion)` (the locking read of `enter`) returns it. */
class OnePolicyRepository(private val policy: CoreAiSetting) : CoreAiSettingRepository by UNSUPPORTED_REPOSITORY {
    override fun admissionPolicy(expectedVersion: Long?): Optional<CoreAiSetting> =
        if (expectedVersion == policy.rowVersion) Optional.of(policy) else Optional.empty()
}

/**
 * A transaction manager without a database: it activates Spring's transaction synchronisation for the
 * transaction (as AbstractPlatformTransactionManager does) and reports the outcome to the registered
 * synchronisations' `afterCompletion`, which is the only callback AiAdmission registers.
 */
class SynchronizingTransactions : PlatformTransactionManager {
    override fun getTransaction(definition: TransactionDefinition?): TransactionStatus {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization()
        TransactionSynchronizationManager.initSynchronization()
        return SimpleTransactionStatus(true)
    }
    override fun commit(status: TransactionStatus) = finish(TransactionSynchronization.STATUS_COMMITTED)
    override fun rollback(status: TransactionStatus) = finish(TransactionSynchronization.STATUS_ROLLED_BACK)
    private fun finish(outcome: Int) {
        val callbacks = TransactionSynchronizationManager.getSynchronizations()
        TransactionSynchronizationManager.clearSynchronization()
        for (callback in callbacks) callback.afterCompletion(outcome)
    }
}

object AdmissionSupport {
    /** One running attempt at a time, up to 60 s in the queue, 60 s of execution. */
    fun policy(): CoreAiSetting = CoreAiSetting().apply {
        revision = 1L; rowVersion = 0L
        interactiveConcurrency = 1; interactiveMaxWaitSeconds = 60; interactiveTimeoutSeconds = 60
    }

    /** As the Spring context builds it on a single node: `spring.cache.type=ehcache`, profile `standalone`. */
    fun admission(policy: CoreAiSetting): AiAdmission =
        AiAdmission("ehcache", "standalone", NoRedis, OnePolicyRepository(policy), "", SynchronizingTransactions())

    init {
        // Load and initialise everything enter/tryStart/close touch (UUID's SecureRandom, Spring's transaction
        // classes, AiErrors) outside the checked executions.
        val policy = policy()
        val a = admission(policy)
        val first = a.enter(policy)
        val second = a.enter(policy)
        second.tryStart(); first.close(); second.tryStart(); second.close()
        try { second.tryStart() } catch (e: RuntimeException) { /* cancelled */ }
        a.finishUpdate(a.beginUpdate(policy), policy, true)
    }
}
