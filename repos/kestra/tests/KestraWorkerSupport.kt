// Support for the tests of io.kestra.worker.processors.internals.AbstractWorkerCallable (Kestra develop@a7e1237,
// compiled against io.kestra:core:1.3.50, see RESULT.md). Same package as the class under test, whose constructor
// is package-private.
package io.kestra.worker.processors.internals

import io.kestra.core.models.Plugin
import io.kestra.core.models.executions.AbstractMetricEntry
import io.kestra.core.models.flows.State
import io.kestra.core.models.property.Property
import io.kestra.core.runners.AclChecker
import io.kestra.core.runners.AssetEmitter
import io.kestra.core.runners.InputAndOutput
import io.kestra.core.runners.LocalPath
import io.kestra.core.runners.RunContext
import io.kestra.core.runners.RunContextProperty
import io.kestra.core.runners.SDK
import io.kestra.core.runners.WorkerTaskResult
import io.kestra.core.runners.WorkingDir
import io.kestra.core.storages.Storage
import io.kestra.core.storages.kv.KVStore
import org.slf4j.Logger
import org.slf4j.helpers.NOPLogger
import java.net.URI
import java.util.Optional

/**
 * The only member of RunContext that AbstractWorkerCallable uses on the tested paths is logger()
 * (constructor, AbstractWorkerCallable.java:57). Everything else throws.
 */
class FakeRunContext : RunContext() {
    private fun no(): Nothing = throw UnsupportedOperationException("not used by the test")

    override fun logger(): Logger = NOPLogger.NOP_LOGGER

    override fun getTriggerExecutionId(): String? = no()
    override fun getVariables(): Map<String, Any>? = no()
    override fun getSecretInputs(): List<String>? = no()
    override fun getTraceParent(): String? = no()
    override fun setTraceParent(traceParent: String?): Unit = no()
    override fun render(inline: String?): String? = no()
    override fun renderTyped(inline: String?): Any? = no()
    override fun renderTyped(inline: String?, variables: Map<String, Any>?): Any? = no()
    override fun render(inline: String?, variables: Map<String, Any>?): String? = no()
    override fun <T> render(inline: Property<T>?): RunContextProperty<T>? = no()
    override fun render(inline: List<String>?): List<String>? = no()
    override fun render(inline: List<String>?, variables: Map<String, Any>?): List<String>? = no()
    override fun render(inline: Set<String>?): Set<String>? = no()
    override fun render(inline: Set<String>?, variables: Map<String, Any>?): Set<String>? = no()
    override fun render(inline: Map<String, Any>?): Map<String, Any>? = no()
    override fun render(inline: Map<String, Any>?, variables: Map<String, Any>?): Map<String, Any>? = no()
    override fun renderMap(inline: Map<String, String>?): Map<String, String>? = no()
    override fun renderMap(inline: Map<String, String>?, variables: Map<String, Any>?): Map<String, String>? = no()
    override fun <T> validate(bean: T): Unit = no()
    override fun decrypt(encrypted: String?): String? = no()
    override fun encrypt(plaintext: String?): String? = no()
    override fun logFileURI(): URI? = no()
    override fun getStorageOutputPrefix(): URI? = no()
    override fun storage(): Storage? = no()
    override fun metrics(): List<AbstractMetricEntry<*>>? = no()
    override fun <T> metric(metricEntry: AbstractMetricEntry<T>?): RunContext? = no()
    override fun dynamicWorkerResult(workerTaskResults: List<WorkerTaskResult>?): Unit = no()
    override fun dynamicWorkerResults(): List<WorkerTaskResult>? = no()
    override fun workingDir(): WorkingDir? = no()
    override fun cleanup(): Unit = no()
    override fun tenantId(): String? = no()
    override fun taskRunInfo(): RunContext.TaskRunInfo? = no()
    override fun flowInfo(): RunContext.FlowInfo? = no()
    override fun <T> pluginConfiguration(name: String?): Optional<T>? = no()
    override fun pluginConfigurations(): Map<String, Any>? = no()
    override fun version(): String? = no()
    override fun namespaceKv(namespace: String?): KVStore? = no()
    override fun localPath(): LocalPath? = no()
    override fun isInitialized(): Boolean = no()
    override fun acl(): AclChecker? = no()
    override fun assets(): AssetEmitter? = no()
    override fun cloneForPlugin(plugin: Plugin?): RunContext? = no()
    override fun inputAndOutput(): InputAndOutput? = no()
    override fun sdk(): SDK? = no()
}

/**
 * A job whose evaluation (doCall) succeeds at once.
 * interrupt() is the one environment hook replaced: kill() calls it to interrupt the job's thread
 * (AbstractWorkerCallable.java:133, 198-202); here that thread is a Lincheck worker, and a job that finishes
 * immediately ignores the interrupt anyway, so the override records nothing and returns.
 */
class InstantJob : AbstractWorkerCallable(FakeRunContext(), "test.Task", "job-1", InstantJob::class.java.classLoader) {
    override fun doCall(): State.Type = State.Type.SUCCESS
    override fun signalStop() {}
    override fun interrupt() {}
}
