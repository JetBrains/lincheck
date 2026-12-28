// glide 5.0.10 — Engine + EngineResource + ActiveResources + LruResourceCache: the last hold of a resource is dropped
// off the main thread while the main thread loads the same key (bumptech/glide#5782, open).
// EngineResource.release() drops the count to 0 under its own monitor and only then calls
// Engine.onResourceReleased, which deactivates the resource and puts it into the memory cache
// (EngineResource.java:123-136, Engine.java:468-476). Engine.load, in between, finds the resource in the active
// resources and acquires it (Engine.java:389-405): an acquired resource ends up in the memory cache, and
// recycling it when the cache evicts it throws "Cannot recycle a resource while it is still acquired"
// (EngineResource.java:65-68). GlideBuilder.experimentalSetEnableActiveResourceReleaseRaceFix (default off) makes
// load use acquireIfInUse instead (Engine.java:393-398, EngineResource.java:105-111).
//
// The engine is built with its package-private test constructor: a real LruResourceCache, real ActiveResources whose
// reference-queue cleaner is never started, and GlideExecutors that drop the decode jobs (a miss only starts a job).
// Results are deliberately coarse: a load may hit or miss (both are allowed); only exceptions are compared.
//
// Not a result: every checker stops with a StackOverflowError inside Lincheck (ToolGapSuperHashCodeTest) as soon as
// Engine.load hashes the EngineKey, whose Options hash through CachedHashCodeArrayMap.hashCode -> super.hashCode().
// The run budget did not allow a run with a workaround (a non-empty Options hashed before the run, so the cached
// hash is non-zero and super.hashCode() is not called again).
package com.bumptech.glide.load.engine

import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.Transformation
import com.bumptech.glide.load.engine.cache.DiskCache
import com.bumptech.glide.load.engine.cache.DiskCacheAdapter
import com.bumptech.glide.load.engine.cache.LruResourceCache
import com.bumptech.glide.load.engine.executor.testGlideExecutor
import com.bumptech.glide.request.ResourceCallback
import com.bumptech.glide.signature.ObjectKey
import com.bumptech.glide.testGlideContext
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.Executor

/** A decoded image as the memory cache holds it. */
class FakeResource : Resource<Any> {
    override fun getResourceClass(): Class<Any> = Any::class.java
    override fun get(): Any = "image"
    override fun getSize(): Int = 1
    override fun recycle() {}
}

/** A request's callback: keeps the resource Engine.load hands over from memory (Engine.java:239-240). */
class RecordingCallback : ResourceCallback {
    @Volatile var resource: Resource<*>? = null
    override fun onResourceReady(resource: Resource<*>, dataSource: DataSource, isLoadedFromAlternateCacheKey: Boolean) {
        this.resource = resource
    }
    override fun onLoadFailed(e: GlideException?) {}
    override fun getLock(): Any = this
}

abstract class EngineReleaseRaceBase(releaseRaceFix: Boolean) {
    private val memoryCache = LruResourceCache(100)
    private val engine = Engine(
        memoryCache, DiskCache.Factory { DiskCacheAdapter() },
        testGlideExecutor(false), testGlideExecutor(false), testGlideExecutor(false), testGlideExecutor(false),
        null, null, ActiveResources(false, Executor { }), null, null, null, false,
    )
    private val glideContext = testGlideContext(engine, releaseRaceFix)
    private val signature = ObjectKey("signature")
    private val transformations: Map<Class<*>, Transformation<*>> = HashMap()
    private val options = Options()
    private val key = EngineKeyFactory().buildKey(MODEL, signature, SIZE, SIZE, Any::class.java, Any::class.java, transformations, options)
    @Volatile private var held: Resource<*>? = null

    private fun load(): Resource<*>? {
        val cb = RecordingCallback()
        engine.load(
            glideContext, MODEL, signature, SIZE, SIZE, Any::class.java, Any::class.java, Priority.NORMAL,
            DiskCacheStrategy.NONE, transformations, false, false, options,
            /* isMemoryCacheable= */ true, false, false, false, cb, Executor { it.run() },
        )
        return cb.resource
    }

    /** Initial part: the memory cache holds a decoded image; a request loads it from there and keeps it. */
    protected fun doLoadAndHold(): String {
        memoryCache.put(key, FakeResource())
        held = load()
        return if (held != null) "held" else "missed"
    }

    /** Off the main thread, the holder drops the last hold (Engine.release, Engine.java:437-443). */
    protected fun doRelease() = engine.release(held!!)

    /** The main thread loads the same key again. A hit and a miss are both acceptable results. */
    protected fun doLoad() { load() }

    /**
     * Post part: the memory cache evicts the key. LruResourceCache.onItemEvicted -> Engine.onResourceRemoved ->
     * ResourceRecycler posts the resource to the main thread, which calls resource.recycle() (ResourceRecycler.java:37).
     * Here the test takes the entry out of the cache and recycles it itself.
     */
    protected fun doEvict() { memoryCache.remove(key)?.recycle() }

    companion object {
        const val MODEL = "https://example.com/a.png"
        const val SIZE = 100
    }
}

/** Default configuration (the experiment is off). */
class FindingEngineReleaseRaceTest : EngineReleaseRaceBase(releaseRaceFix = false) {
    @Operation fun loadAndHold(): String = doLoadAndHold()
    @Operation fun release() = doRelease()
    @Operation fun load() = doLoad()
    @Operation fun evict() = doEvict()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingEngineReleaseRaceTest::loadAndHold) }
                parallel {
                    thread { actor(FindingEngineReleaseRaceTest::release) }
                    thread { actor(FindingEngineReleaseRaceTest::load) }
                }
                post { actor(FindingEngineReleaseRaceTest::evict) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/** The same scenario with experimentalSetEnableActiveResourceReleaseRaceFix(true). */
class EngineReleaseRaceFixTest : EngineReleaseRaceBase(releaseRaceFix = true) {
    @Operation fun loadAndHold(): String = doLoadAndHold()
    @Operation fun release() = doRelease()
    @Operation fun load() = doLoad()
    @Operation fun evict() = doEvict()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2_000
            addCustomScenario {
                initial { actor(EngineReleaseRaceFixTest::loadAndHold) }
                parallel {
                    thread { actor(EngineReleaseRaceFixTest::release) }
                    thread { actor(EngineReleaseRaceFixTest::load) }
                }
                post { actor(EngineReleaseRaceFixTest::evict) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
