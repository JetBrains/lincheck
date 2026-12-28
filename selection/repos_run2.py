"""The 50 repositories of the second run: what to fetch and where to start looking.

Picked from the candidates the first run left out (`site/content/selection_notes.py`): the repositories marked
"below the cut of group B" and those "below the 2,000-star line" that ship their own heap-resident concurrent
structures, plus three that were not in the pool (apache/groovy, bucket4j/bucket4j, aws/aws-sdk-java-v2's `utils`).
Star counts: GitHub API, 2026-12-08. Versions: the newest release on Maven Central on 2026-12-08.

`hints` are starting points recalled from general knowledge of the projects, NOT verified facts:
the agent testing a repository must confirm every class name against the fetched sources.
"""

REPOS = [
    # ---- Group C: caches, data grids, embedded storage engines ---------------------------------------------------
    dict(slug="hazelcast", repo="hazelcast/hazelcast", group="C", stars=6641,
         coords=["com.hazelcast:hazelcast:5.7.0"],
         hints="com.hazelcast.internal.util.concurrent: MPSCQueue (single consumer; offer/poll, blocked-consumer "
               "wakeup via a putStack + takeStack), ManyToOneConcurrentArrayQueue / OneToOneConcurrentArrayQueue "
               "(Agrona copies: compare with the first run's agrona findings F13), ConcurrentConveyor (drainers, "
               "submitter/drainer roles), com.hazelcast.internal.util.counters.SwCounter (single writer, lazySet / "
               "putOrdered) and MwCounter; com.hazelcast.internal.util.ConcurrentReferenceHashMap; "
               "com.hazelcast.spi.impl.AbstractInvocationFuture (state CAS + waiter stack: complete/whenComplete/"
               "getNow). The first run's GUIDE-ADDENDUM mentions SbRfiReleaseVolatile litmus files from a partial "
               "hazelcast scout: they are not published; start fresh."),
    dict(slug="ehcache", repo="ehcache/ehcache3", group="C", stars=2087,
         coords=["org.ehcache:ehcache:3.12.0"],
         hints="org.ehcache.impl.internal.concurrent.ConcurrentHashMap (fork of the JSR166 v8 map with extra "
               "methods: getEvictionCandidate, removeAllWithHash, ...); a heap-only cache built with "
               "CacheManagerBuilder / CacheConfigurationBuilder (ResourcePoolsBuilder.heap(n)) and a fixed "
               "TimeSource: put/get/remove/putIfAbsent/replace on one key range; OnHeapStore eviction is "
               "documented as best-effort; org.ehcache.core.StatusTransitioner (init/close state machine)."),
    dict(slug="cache2k", repo="cache2k/cache2k", group="C", stars=746,
         coords=["org.cache2k:cache2k-core:2.6.1.Final"],
         hints="org.cache2k.core: HeapCache via Cache2kBuilder (entryCapacity small, a fixed time reference, "
               "executor(Runnable::run)): put/peek/remove/containsAndRemove/putIfAbsent/computeIfAbsent/invoke; "
               "Hash2 (own hash table: lock-free reads of a plain entry array, segment locks for writes), "
               "Entry (processing state machine), eviction.ClockProPlusEviction / SegmentedEviction."),
    dict(slug="ignite", repo="apache/ignite", group="C", stars=5094,
         coords=["org.apache.ignite:ignite-core:2.18.0"],
         hints="Ignite 2.x (ignite-core 3.x is a different product). org.apache.ignite.internal.util: "
               "GridCircularBuffer (add with an atomic index into a plain array of items), GridSpinReadWriteLock, "
               "GridSpinBusyLock / GridBusyLock, GridAtomicLong (setIfGreater/setIfLess), "
               "GridBoundedConcurrentLinkedHashMap, GridConcurrentHashSet, StripedCompositeReadWriteLock, "
               "future.GridFutureAdapter (state CAS + listener chain: onDone/listen/isDone/result); "
               "org.jsr166.ConcurrentLinkedHashMap (Ignite's fork). Ignite needs --add-opens flags on JDK 17 "
               "(java.base/jdk.internal.misc, java.base/sun.nio.ch, java.base/java.nio, java.base/java.lang ...)."),
    dict(slug="h2", repo="h2database/h2database", group="C", stars=4647,
         coords=["com.h2database:h2:2.5.252"],
         hints="org.h2.mvstore.cache.CacheLongKeyLIRS (segments: synchronized writes, unsynchronized reads of "
               "plain fields), org.h2.mvstore.MVMap on an in-memory store (new MVStore.Builder().open() without a "
               "file name): put/get/remove/putIfAbsent/replace — CAS on the RootReference, lock-free reads; "
               "org.h2.mvstore.RootReference (lock/unlock counters), org.h2.util.SoftValuesHashMap is not "
               "thread-safe (skip)."),
    dict(slug="orientdb", repo="orientechnologies/orientdb", group="C", stars=5003,
         coords=["com.orientechnologies:orientdb-core:3.2.58"],
         hints="Many lazySet calls. com.orientechnologies.common.concur.lock: OReadersWriterSpinLock (distributed "
               "reader counters + lazySet), OOneEntryPerKeyLockManager, OPartitionedLockManager, OSimpleRWLockManager; "
               "com.orientechnologies.orient.core.storage.cache.chm: AsyncReadCache's read buffers, LRUList, "
               "WTinyLFUPolicy, ConcurrentLongIntHashMap; com.orientechnologies.common.concur.collection "
               "(lock-free collections if present). Off-heap directmemory: skip."),
    dict(slug="clhm", repo="ben-manes/concurrentlinkedhashmap", group="C", stars=478,
         coords=["com.googlecode.concurrentlinkedhashmap:concurrentlinkedhashmap-lru:1.4.2"],
         hints="com.googlecode.concurrentlinkedhashmap.ConcurrentLinkedHashMap built with "
               "Builder().maximumWeightedCapacity(n): put/get/remove/putIfAbsent/replace/size; reads and writes "
               "are recorded in buffers drained under a tryLock (eviction is amortised: weightedSize vs capacity "
               "is promised only after the drain); WeightedValue state (alive / retired / dead). The ancestor of "
               "Caffeine (first run: F05) and of the copies in micronaut-core, groovy and jackson-databind."),
    dict(slug="xodus", repo="JetBrains/xodus", group="C", stars=1260,
         coords=["org.jetbrains.xodus:xodus-utils:2.0.1"],
         hints="jetbrains.exodus.core.dataStructures: ConcurrentObjectCache, ConcurrentLongObjectCache, "
               "ConcurrentIntObjectCache (lock-free hash caches over plain arrays of entries), "
               "persistent.PersistentHashMap / PersistentLong23TreeMap / Persistent23TreeMap (beginWrite/endWrite: "
               "a CAS of the root publishes a mutable copy), persistent.PersistentLinkedHashMap. Xodus is partly "
               "Kotlin: compile with HUNT_KOTLINC_ARGS=-Xskip-metadata-version-check if needed."),
    # ---- Group D: servers, networking, reactive and RPC frameworks -----------------------------------------------
    dict(slug="jetty", repo="jetty/jetty.project", group="D", stars=4108,
         coords=["org.eclipse.jetty:jetty-util:12.1.16"],
         hints="org.eclipse.jetty.util: BlockingArrayQueue (offer/poll/peek/size with separate head and tail "
               "locks), ConcurrentPool (acquire/release/remove/reserve, entries' state in an AtomicBiInteger), "
               "AtomicBiInteger, thread.SerializedInvoker (run/offer: tasks of several threads run one at a time "
               "and in order), IteratingCallback (iterate/succeeded/failed/abort state machine), CountingCallback, "
               "Callback.Completable, thread.AutoLock. ReservedThreadExecutor/QueuedThreadPool start threads: skip."),
    dict(slug="undertow", repo="undertow-io/undertow", group="D", stars=3760,
         coords=["io.undertow:undertow-core:2.4.4.Final"],
         hints="io.undertow.util: FastConcurrentDirectDeque / PortableConcurrentDirectDeque (copies of the "
               "JSR166 ConcurrentLinkedDeque with offerFirstAndReturnToken/removeToken), ConcurrentDirectDeque "
               "factory; io.undertow.server.handlers.cache.LRUCache (access queue on a direct deque + "
               "ConcurrentHashMap), io.undertow.server.handlers.RequestLimit (state via a field updater + a queue "
               "of waiting exchanges: needs exchanges; maybe skip), io.undertow.util.SubstringMap (copy-on-write?)."),
    dict(slug="armeria", repo="line/armeria", group="D", stars=5153,
         coords=["com.linecorp.armeria:armeria:1.43.1"],
         hints="com.linecorp.armeria.common.stream: DefaultStreamMessage / StreamMessageAndWriter (write/close/"
               "abort vs subscribe, with an event loop: pass an executor that runs inline if the API allows), "
               "com.linecorp.armeria.client.circuitbreaker: NonBlockingCircuitBreaker + SlidingWindowCounter "
               "(lock-free bucket rotation; a ticker can be injected through CircuitBreakerBuilder.ticker), "
               "com.linecorp.armeria.common.util.ReentrantShortLock, client.endpoint selection strategies "
               "(WeightedRoundRobinStrategy), common.util.AsyncCloseableSupport (close once, whenClosed)."),
    dict(slug="servicetalk", repo="apple/servicetalk", group="D", stars=1056,
         coords=["io.servicetalk:servicetalk-concurrent-api:0.42.68"],
         hints="io.servicetalk.concurrent.internal (artifact servicetalk-concurrent-internal, pulled "
               "transitively): ConcurrentUtils (acquirePendingLock/releasePendingLock: a drain lock with a "
               "'pending' re-entry flag), DelayedCancellable, DelayedSubscription, SequentialCancellable, "
               "FlowControlUtils (addWithOverflowProtection...). io.servicetalk.concurrent.api: "
               "Processors.newPublisherProcessor / newSingleProcessor / newCompletableProcessor (onNext/onComplete "
               "vs subscribe/cancel), CompositeCancellable, AsyncCloseables. Executors: use Executors.immediate()."),
    dict(slug="mutiny", repo="smallrye/smallrye-mutiny", group="D", stars=937,
         coords=["io.smallrye.reactive:mutiny:3.3.2"],
         hints="io.smallrye.mutiny.helpers.queues: SpscArrayQueue, SpscLinkedArrayQueue, MpscLinkedQueue, "
               "Queues.get(n) (copies of JCTools / RxJava queues: respect the producer/consumer roles; compare "
               "with the first run's rxjava and jctools results), io.smallrye.mutiny.helpers.Subscriptions "
               "(add/produced/setIfEmpty/terminate on AtomicLong / AtomicReference), "
               "io.smallrye.mutiny.operators.multi.processors: UnicastProcessor, BroadcastProcessor (subscriber "
               "arrays), io.smallrye.mutiny.helpers.spies are test helpers (skip)."),
    dict(slug="rsocket", repo="rsocket/rsocket-java", group="D", stars=2380,
         coords=["io.rsocket:rsocket-core:1.1.5"],
         hints="io.rsocket.internal.UnboundedProcessor (lazySet-based queues + a WIP/state long drain loop: "
               "onNext/tryEmitNormal vs poll/cancel/dispose), io.rsocket.internal.jctools.queues "
               "(an embedded, possibly older copy of JCTools MpscUnboundedArrayQueue: compare with the first "
               "run's jctools results), io.rsocket.core.ResolvingOperator (connection resolution: CAS state + "
               "subscriber array), io.rsocket.core.StateUtils (flags in a long). Inactive since 2025."),
    dict(slug="micronaut", repo="micronaut-projects/micronaut-core", group="D", stars=6436,
         coords=["io.micronaut:micronaut-core:5.3.0"],
         hints="io.micronaut.core.util.clhm.ConcurrentLinkedHashMap (a copy of ConcurrentLinkedHashMap 1.4: "
               "read/write buffers drained under a tryLock), io.micronaut.core.util.CopyOnWriteMap (own "
               "copy-on-write map with bounded size and random eviction: put/get/remove/computeIfAbsent), "
               "io.micronaut.core.util.SupplierUtil.memoized / memoizedNonEmpty (lazy initialisation), "
               "io.micronaut.core.async publishers (skip). Micronaut 5 may need JDK 21; fall back to the newest "
               "4.x if 5.x does not load."),
    dict(slug="okio", repo="square/okio", group="D", stars=9052,
         coords=["com.squareup.okio:okio-jvm:3.18.2"],
         hints="The repository now redirects to lysine-dev/okio. okio.SegmentPool (a lock-free sharded stack of "
               "recycled segments with a LOCK sentinel: take/recycle, byteCount), okio.Pipe (lock + condition), "
               "okio.AsyncTimeout (a watchdog thread: skip), okio.Throttler (synchronized). Kotlin library: "
               "compile with HUNT_KOTLINC_ARGS=-Xskip-metadata-version-check if needed."),
    dict(slug="httpcore5", repo="apache/httpcomponents-core", group="D", stars=367,
         coords=["org.apache.httpcomponents.core5:httpcore5:5.5"],
         hints="org.apache.hc.core5.pool: StrictConnPool (lease/release with max per route and total, lock-based), "
               "LaxConnPool (per-route pools on ConcurrentLinkedDeque + atomic counters: lease/release/closeIdle), "
               "PoolEntry; use a trivial ModalCloseable connection and leases that complete immediately. "
               "org.apache.hc.core5.concurrent: BasicFuture (completed/failed/cancel vs get), ComplexFuture, "
               "ComplexCancellable, CallbackContribution."),
    dict(slug="artemis", repo="apache/activemq-artemis", group="D", stars=1077,
         coords=["org.apache.activemq:artemis-commons:2.57.0"],
         hints="The repository is now apache/artemis. org.apache.activemq.artemis.utils.collections: "
               "ConcurrentAppendOnlyChunkedList (lock-free append + get(index), lazySet of chunk slots), "
               "ConcurrentLongHashMap / ConcurrentLongHashSet (the BookKeeper/Pulsar family; first run: F17, F60, "
               "F61 in Pulsar's ConcurrentBitSet), ConcurrentHashSet; org.apache.activemq.artemis.utils.actors: "
               "ProcessorBase / OrderedExecutor / ThresholdActor (state via field updaters; use a direct "
               "executor), org.apache.activemq.artemis.utils.ReusableLatch, SizeAwareMetric (CAS size limits with "
               "over/under callbacks)."),
    # ---- Group E: observability and logging ----------------------------------------------------------------------
    dict(slug="micrometer", repo="micrometer-metrics/micrometer", group="E", stars=4910,
         coords=["io.micrometer:micrometer-core:1.18.0"],
         hints="io.micrometer.core.instrument.step: StepValue / StepLong / StepDouble (rollover driven by a Clock: "
               "use MockClock; poll vs record at a step boundary), io.micrometer.core.instrument.distribution: "
               "TimeWindowMax (ring of AtomicLongs, rotation by CAS on the last rotation time), "
               "AbstractTimeWindowHistogram / TimeWindowPercentileHistogram (rotate vs record vs takeSnapshot), "
               "io.micrometer.core.instrument.MeterRegistry (getOrCreateMeter / remove under concurrency; compare "
               "with the first run's Dropwizard findings F67, F86), CompositeMeterRegistry (add/remove registries "
               "while meters are created)."),
    dict(slug="prometheus", repo="prometheus/client_java", group="E", stars=2290,
         coords=["io.prometheus:prometheus-metrics-core:1.10.0"],
         hints="io.prometheus.metrics.core.metrics.Buffer (observations racing with a collect: an AtomicLong "
               "observation count with a 'buffering' bit, appendToBuffer under a lock, run(): the collector waits "
               "for in-flight observations), Histogram (classic + native buckets: observe vs collect / reset), "
               "Summary (SlidingWindow of CKMS quantiles), Counter (DoubleAdder + exemplars), "
               "exemplars.ExemplarSampler (rate-limited exemplar slots)."),
    dict(slug="opentelemetry", repo="open-telemetry/opentelemetry-java", group="E", stars=2491,
         coords=["io.opentelemetry:opentelemetry-sdk-metrics:1.68.0"],
         hints="io.opentelemetry.sdk.metrics.internal.state.DefaultSynchronousMetricStorage (delta temporality: "
               "the AggregatorHolder is swapped at collection while recording threads count themselves in and out; "
               "record vs collect must not lose or double-count a measurement), aggregator handles "
               "(DoubleSumAggregator / LongSumAggregator handles, DoubleExplicitBucketHistogramAggregator), "
               "exemplar reservoirs (ReservoirCell), io.opentelemetry.sdk.common.CompletableResultCode "
               "(succeed/fail/whenComplete). Drive collection through an InMemoryMetricReader-like reader if the "
               "artifact has one (opentelemetry-sdk-testing), or through the storage classes directly."),
    dict(slug="log4j2", repo="apache/logging-log4j2", group="E", stars=3643,
         coords=["org.apache.logging.log4j:log4j-core:2.26.1"],
         hints="org.apache.logging.log4j.core.config.AppenderControlArraySet (copy-on-write array with CAS: "
               "add/remove/get), org.apache.logging.log4j.core.util.datetime.FixedDateFormat and "
               "pattern.DatePatternConverter (cached formatted time: racy caches by design? check the docs), "
               "org.apache.logging.log4j.core.filter.BurstFilter (token bucket on a DelayQueue: time-based), "
               "org.apache.logging.log4j.core.AbstractLifeCycle state, org.apache.logging.log4j.core.appender."
               "AbstractManager (reference-counted registry: getManager/stop). Status logger and plugins load "
               "static state: create everything inside the test."),
    dict(slug="logback", repo="qos-ch/logback", group="E", stars=3243,
         coords=["ch.qos.logback:logback-core:1.6.8", "ch.qos.logback:logback-classic:1.6.8"],
         hints="ch.qos.logback.core.util.COWArrayList (copy-on-write list with a cached array: add/remove/"
               "asTypedArray), ch.qos.logback.core.spi.AppenderAttachableImpl, ch.qos.logback.core.util."
               "CachingDateFormatter (an AtomicReference cache), ch.qos.logback.classic.Logger (child creation "
               "and effective level propagation: setLevel vs getLogger(child) vs isDebugEnabled), "
               "LoggerContext.getLogger (synchronized creation, cache map), ch.qos.logback.core.AsyncAppenderBase "
               "starts a worker thread (skip)."),
    dict(slug="spectator", repo="Netflix/spectator", group="E", stars=769,
         coords=["com.netflix.spectator:spectator-api:1.10.12"],
         hints="com.netflix.spectator.impl: StepLong / StepDouble / StepValue (ManualClock: poll vs add across a "
               "step boundary), AtomicDouble; com.netflix.spectator.api: AbstractRegistry.getOrCreate "
               "(type conflicts under concurrency; compare F67), DefaultTimer / DefaultDistributionSummary "
               "(count and total updated separately), CompositeRegistry (add/remove registries vs meter use), "
               "patterns.PolledMeter, api.SwapMeter / impl.SwapMeter."),
    dict(slug="skywalking-java", repo="apache/skywalking-java", group="E", stars=928,
         coords=["org.apache.skywalking:apm-agent-core:9.6.0"],
         hints="The agent-side twin of the first run's apache/skywalking, whose DataCarrier had F40 (lost close) "
               "and F41 (Buffer.save over-acceptance): check whether the agent's own DataCarrier "
               "(org.apache.skywalking.apm.commons.datacarrier: buffer.Buffer, buffer.Channels, common.AtomicRangeInteger, "
               "consumer.ConsumerThread / MultipleChannelsConsumer / ConsumeDriver) has the same defects — it may "
               "live in a separate artifact (org.apache.skywalking:apm-datacarrier, last on Central 8.8.1) or be "
               "bundled/shaded into apm-agent-core. Also org.apache.skywalking.apm.agent.core.sampling.SamplingService "
               "(trySampling vs the periodic reset)."),
    dict(slug="jackson-core", repo="FasterXML/jackson-core", group="E", stars=2378,
         coords=["com.fasterxml.jackson.core:jackson-core:2.23.0"],
         hints="com.fasterxml.jackson.core.util.JsonRecyclerPools / RecyclerPool: LockFreePoolBase (a lock-free "
               "stack of nodes: acquirePooled/releasePooled), ConcurrentDequePoolBase, BoundedPoolBase; "
               "BufferRecycler (AtomicReferenceArray slots: allocByteBuffer/releaseByteBuffer); "
               "com.fasterxml.jackson.core.sym.ByteQuadsCanonicalizer / CharsToNameCanonicalizer (a root table "
               "shared by parsers: makeChild + release merges child tables back through an AtomicReference)."),
    dict(slug="jackson-databind", repo="FasterXML/jackson-databind", group="E", stars=3756,
         coords=["com.fasterxml.jackson.core:jackson-databind:2.23.0"],
         hints="com.fasterxml.jackson.databind.util.LRUMap over util.internal.PrivateMaxEntriesMap (a fork of "
               "ConcurrentLinkedHashMap: put/get/putIfAbsent/remove/clear, eviction after drain), "
               "ser.SerializerCache with ser.impl.ReadOnlyClassToSerializerMap (an AtomicReference to a "
               "read-only snapshot), deser.DeserializerCache (incomplete deserializers under a lock), "
               "util.RootNameLookup."),
    # ---- Group F: clients, drivers, pools ------------------------------------------------------------------------
    dict(slug="commons-pool", repo="apache/commons-pool", group="F", stars=556,
         coords=["org.apache.commons:commons-pool2:2.13.1"],
         hints="org.apache.commons.pool2.impl: GenericObjectPool (borrowObject with maxWait 0 / blockWhenExhausted "
               "false, returnObject, invalidateObject, addObject, getNumIdle/getNumActive with maxTotal: never more "
               "than maxTotal objects; createCount / makeObjectCount), GenericKeyedObjectPool (per-key ObjectDeque, "
               "numInterested, clear(key) vs borrow — races were fixed there before: check the changelog), "
               "LinkedBlockingDeque (own copy of the JSR166 deque; non-blocking methods), DefaultPooledObject "
               "(state transitions). Use a trivial BasePooledObjectFactory."),
    dict(slug="mongodb", repo="mongodb/mongo-java-driver", group="F", stars=2664,
         coords=["org.mongodb:mongodb-driver-core:5.17.0"],
         hints="com.mongodb.internal.connection.ConcurrentLinkedDeque (the driver's own fork of the JSR166 deque "
               "with a removal-reporting iterator), com.mongodb.internal.connection.ConcurrentPool (permits + "
               "available items: get with a zero timeout / release / close / prune; StateAndPermits with a "
               "lock and condition), com.mongodb.internal.connection.ExponentiallyWeightedMovingAverage / "
               "RoundTripTimeSampler, com.mongodb.internal.Locks."),
    dict(slug="lettuce", repo="redis/lettuce", group="F", stars=5792,
         coords=["io.lettuce:lettuce-core:7.9.0.RELEASE"],
         hints="io.lettuce.core.support."
               "BoundedAsyncPool (objectCount/idleCount via CAS + queues: acquire/release with maxTotal, maxIdle, "
               "minIdle; never more than maxTotal objects), io.lettuce.core.protocol.SharedLock (shared/exclusive "
               "lock built on an AtomicLong + ReentrantLock), io.lettuce.core.internal.AsyncCloseable, "
               "io.lettuce.core.RedisPublisher (reactive state machine: heavy, maybe skip)."),
    dict(slug="aws-sdk", repo="aws/aws-sdk-java-v2", group="F", stars=2636,
         coords=["software.amazon.awssdk:utils:2.60.1"],
         hints="software.amazon.awssdk.utils.cache.CachedSupplier (stale/prefetch times with a ReentrantLock and a "
               "volatile cached value; a Clock can be injected; NonBlocking prefetch starts threads: use "
               "OneCallerBlocks), software.amazon.awssdk.utils.async: SimplePublisher (send/complete/error vs "
               "request/cancel: a queue of entries + demand), StoringSubscriber, ByteBufferStoringSubscriber, "
               "AddingTrailingDataSubscriber, DemandIgnoringSubscription; software.amazon.awssdk.utils.Lazy."),
    # ---- Group G: general-purpose libraries ----------------------------------------------------------------------
    dict(slug="commons-lang", repo="apache/commons-lang", group="G", stars=3019,
         coords=["org.apache.commons:commons-lang3:3.22.0"],
         hints="org.apache.commons.lang3.concurrent: AtomicSafeInitializer (the object is created only once), "
               "AtomicInitializer (documented: may be created several times), LazyInitializer (double-checked "
               "locking), Memoizer (ConcurrentHashMap of futures; recalculate flag), EventCountCircuitBreaker "
               "and ThresholdCircuitBreaker (incrementAndCheckState/checkState/open/close; time from "
               "System.nanoTime: look for an overridable clock), BackgroundInitializer (use a direct executor), "
               "TimedSemaphore (scheduler: skip), locks.LockingVisitors (StampedLock: jmm is a false positive on "
               "JDK 17, see GUIDE-ADDENDUM B1.5)."),
    dict(slug="vavr", repo="vavr-io/vavr", group="G", stars=6181,
         coords=["io.vavr:vavr:1.1.0"],
         hints="io.vavr.Lazy (get(): double-checked initialisation), io.vavr.concurrent.FutureImpl / Promise "
               "(complete/tryComplete/onComplete/isCompleted/getValue with a direct executor) if the 1.x line still "
               "has io.vavr.concurrent; otherwise use the newest 0.10.x for it and say so."),
    dict(slug="conversant", repo="conversant/disruptor", group="G", stars=322,
         coords=["com.conversantmedia:disruptor:1.2.21"],
         hints="com.conversantmedia.util.concurrent: PushPullBlockingQueue / PushPullConcurrentQueue (single "
               "producer, single consumer: offer/poll/peek/size; plain + lazySet cursors), MultithreadConcurrentQueue "
               "/ MPMCConcurrentQueue (offer/poll/peek/size/isEmpty with head/tail cursors and a sequence array), "
               "DisruptorBlockingQueue (offer/poll/remove(Object)/drainTo, non-blocking ops only), ConcurrentStack, "
               "ContendedAtomicLong / ContendedAtomicInteger. Prime relaxed-memory candidates."),
    dict(slug="concurrent-trees", repo="npgall/concurrent-trees", group="G", stars=517,
         coords=["com.googlecode.concurrent-trees:concurrent-trees:2.6.1"],
         hints="com.googlecode.concurrenttrees.radix.ConcurrentRadixTree (writes under a lock, lock-free reads of "
               "nodes published with volatile writes: put/putIfAbsent/getValueForExactKey/remove/"
               "getKeysStartingWith/size), radixinverted.ConcurrentInvertedRadixTree, suffix.ConcurrentSuffixTree; "
               "read the class Javadoc for what readers are promised while a write is in progress."),
    dict(slug="ctrie", repo="romix/java-concurrent-hash-trie-map", group="G", stars=155,
         coords=["com.github.romix:java-concurrent-hash-trie-map:0.2.23"],
         hints="com.romix.scala.collection.concurrent.TrieMap (a Java port of Scala's Ctrie: put/get/remove/"
               "putIfAbsent/replace/snapshot/readOnlySnapshot/size; INode with GCAS and RDCSS on field updaters). "
               "The first run tested Scala's own TrieMap (no finding): differences of the port are the target."),
    dict(slug="high-scale-lib", repo="stephenc/high-scale-lib", group="G", stars=165,
         coords=["com.github.stephenc.high-scale-lib:high-scale-lib:1.1.4"],
         hints="org.cliffc.high_scale_lib (Cliff Click's original): NonBlockingHashMap (put/get/remove/putIfAbsent/"
               "replace, resize with a cooperative copy), NonBlockingHashMapLong, NonBlockingIdentityHashMap, "
               "NonBlockingSetInt, ConcurrentAutoTable / Counter (add/get; estimate_get is approximate). JCTools "
               "carries a maintained fork with later fixes: a difference in behaviour is a candidate (and an "
               "upstream check against JCTools' history is welcome). Unsafe-based."),
    dict(slug="airlift", repo="airlift/airlift", group="G", stars=646,
         coords=["io.airlift:concurrent:464", "io.airlift:stats:464"],
         hints="Recent airlift releases need a very new JDK: use the newest release whose class files load on "
               "JDK 21 (record the version). io.airlift.concurrent: AsyncSemaphore (permits + queue of tasks), "
               "BoundedExecutor (use a direct executor), ExtendedSettableFuture; io.airlift.stats: DecayCounter, "
               "CounterStat, TimeDistribution, DistributionStat (thread-safety per the Javadoc)."),
    dict(slug="parseq", repo="linkedin/parseq", group="G", stars=1174,
         coords=["com.linkedin.parseq:parseq:4.0.1"],
         hints="com.linkedin.parseq.promise.SettablePromiseImpl (done/fail vs addListener/isDone/get), "
               "com.linkedin.parseq.internal.SerialExecutor (an execution queue drained by one thread at a time: "
               "execute from several threads, every task runs exactly once and serially; use a direct executor), "
               "com.linkedin.parseq.BaseTask state machine (contextRun/cancel), internal.FIFOPriorityQueue, "
               "internal.CachedLoggerFactory."),
    # ---- Group H: language and UI runtimes -----------------------------------------------------------------------
    dict(slug="groovy", repo="apache/groovy", group="H", stars=5501,
         coords=["org.apache.groovy:groovy:5.1.4"],
         hints="Not in the first run's pool; the Groovy runtime's own concurrent structures back its metaclass and "
               "call-site caches. org.codehaus.groovy.util: AbstractConcurrentMap / AbstractConcurrentMapBase "
               "(segments: writes under the segment lock, reads of a plain table array), ManagedConcurrentMap, "
               "ManagedConcurrentLinkedQueue, LazyReference / LockableObject; org.codehaus.groovy.runtime.memoize: "
               "ConcurrentCommonCache (read-write lock around CommonCache: getAndPut double-checked), "
               "UnlimitedConcurrentCache, LRUCache; org.apache.groovy.util.concurrent.concurrentlinkedhashmap "
               "(another ConcurrentLinkedHashMap copy). Use 6.0.x if it loads on JDK 17/21."),
    # ---- Group I: Scala ecosystem --------------------------------------------------------------------------------
    dict(slug="pekko", repo="apache/pekko", group="I", stars=1679,
         coords=["org.apache.pekko:pekko-actor_2.13:1.7.1"],
         hints="The Apache fork of Akka 2.6 (the first run tested akka-actor 2.8.8 and confirmed no finding there). "
               "Use the newest 1.x for Scala 2.13 (2.0.0 if its 2.13 artifact loads). org.apache.pekko.dispatch: "
               "AbstractNodeQueue (MPSC, single consumer), AbstractBoundedNodeQueue (Unsafe putOrdered), "
               "Mailbox status bits; org.apache.pekko.util: Index / ConcurrentMultiMap, Switch, "
               "org.apache.pekko.pattern.CircuitBreaker (state transitions; scheduler: avoid), "
               "org.apache.pekko.dispatch.affinity.AffinityPool's queues. Look for code that differs from Akka."),
    dict(slug="twitter-util", repo="twitter/util", group="I", stars=2717,
         coords=["com.twitter:util-core_2.13:24.2.0"],
         hints="com.twitter.concurrent: AsyncQueue (offer/poll/fail; state in an AtomicReference), AsyncSemaphore "
               "(acquire/release: waiters queue + permits), AsyncMutex; com.twitter.util.Promise (setValue/"
               "updateIfEmpty/respond/poll/isDefined; interrupt handlers; become/link), com.twitter.util.Var "
               "(update/sample/observe), com.twitter.util.Memoize. Scala classes callable from Kotlin; Futures are "
               "built on Promise, keep to the non-blocking API."),
    # ---- Group J: big-data and distributed-systems infrastructure ------------------------------------------------
    dict(slug="hbase", repo="apache/hbase", group="J", stars=5571,
         coords=["org.apache.hbase:hbase-common:2.6.7"],
         hints="org.apache.hadoop.hbase.types.CopyOnWriteArrayMap (a copy-on-write sorted map: put/get/remove/"
               "putIfAbsent/firstKey/ceilingKey), org.apache.hadoop.hbase.util: ObjectPool / WeakObjectPool / "
               "SoftObjectPool (getLock-style pools: GC-dependent parts must be avoided), KeyLocker, AtomicUtils "
               "(updateMax/updateMin), Counter (deprecated striped counter), RollingStatCalculator. hbase-server "
               "(IdLock, LruBlockCache, ChunkCreator) is a heavy closure: only if hbase-common is exhausted."),
    dict(slug="bookkeeper", repo="apache/bookkeeper", group="J", stars=2022,
         coords=["org.apache.bookkeeper:bookkeeper-common:4.18.2"],
         hints="org.apache.bookkeeper.common.collections: GrowableMpScArrayConsumerBlockingQueue (multi-producer, "
               "single consumer; plain fields + lazySet; non-blocking offer/poll/peek/size), "
               "BatchedArrayBlockingQueue (offer/poll/drainTo), BlockingMpscQueue, RecyclableArrayList; "
               "bookkeeper-server's util.collections ConcurrentLongHashMap / ConcurrentOpenHashMap use StampedLock "
               "optimistic reads (jmm is a false positive on JDK 17: use sc/classic) and are the family of Pulsar's "
               "maps (first run: Pulsar F17, F60, F61)."),
    dict(slug="ratis", repo="apache/ratis", group="J", stars=1494,
         coords=["org.apache.ratis:ratis-common:3.3.1"],
         hints="org.apache.ratis.util: LifeCycle (state machine with allowed transitions: transition/"
               "compareAndTransition/checkStateAndClose), ReferenceCountedObject (retain/release, released once), "
               "ResourceSemaphore and ResourceSemaphore.Group (tryAcquire of several permits / release), "
               "DataBlockingQueue (offer/poll with element and byte limits), MemoizedSupplier / "
               "MemoizedCheckedSupplier, OpenCloseState, SlidingWindow (client/server: synchronized?)."),
    dict(slug="lucene", repo="apache/lucene", group="J", stars=3622, jdk=21,
         coords=["org.apache.lucene:lucene-core:10.6.1"],
         hints="Needs JDK 21. org.apache.lucene.util.SetOnce (set once, get), "
               "org.apache.lucene.index.ConcurrentApproximatePriorityQueue (per-slot locks: add/poll), "
               "org.apache.lucene.search.LRUQueryCache (lock + tryLock on reads; documented best-effort?), "
               "org.apache.lucene.util.hnsw.OnHeapHnswGraph with concurrent insertion (HnswConcurrentMergeBuilder / "
               "HnswLock), org.apache.lucene.index.IndexReader refcounting (tryIncRef/decRef on a reader over a "
               "ByteBuffersDirectory index), search.ReferenceManager / SearcherManager (acquire/release vs "
               "maybeRefresh)."),
    dict(slug="jgroups", repo="belaban/JGroups", group="J", stars=1079,
         coords=["org.jgroups:jgroups:5.5.8.Final"],
         hints="org.jgroups.util: Table (matrix of rows: add/get/removeMany/purge, low/hd/hr marks; lock + plain "
               "arrays), RingBufferSeqno / RingBufferSeqnoLockless (add/remove/removeMany with low/high), RingBuffer "
               "(put/take blocking: use the non-blocking variants), Credit (decrementIfEnoughCredits, increment), "
               "SizeBoundedQueue, AckCollector, FastArray, ProcessingQueue. Thread pools and transports: skip."),
    # ---- Group K: resilience, rate limiting, scheduling, security ------------------------------------------------
    dict(slug="failsafe", repo="failsafe-lib/failsafe", group="K", stars=4315,
         coords=["dev.failsafe:failsafe:3.3.2"],
         hints="dev.failsafe.CircuitBreaker (CircuitBreaker.builder()...build(): tryAcquirePermit/recordSuccess/"
               "recordFailure/open/close/halfOpen/getState; internal CircuitBreakerImpl + ClosedState / OpenState "
               "/ HalfOpenState, CountingCircuitStats / TimedCircuitStats), dev.failsafe.RateLimiter "
               "(RateLimiterImpl + SmoothRateLimiterStats / BurstyRateLimiterStats: tryAcquirePermit; the internal "
               "Stopwatch may be replaceable for a manual clock), dev.failsafe.Bulkhead (BulkheadImpl: "
               "tryAcquirePermit/releasePermit, never more than maxConcurrency)."),
    dict(slug="concurrency-limits", repo="Netflix/concurrency-limits", group="K", stars=3629,
         coords=["com.netflix.concurrency-limits:concurrency-limits-core:0.5.4"],
         hints="com.netflix.concurrency.limits.limiter: SimpleLimiter (acquire -> Listener.onSuccess/onIgnore/"
               "onDropped; never more than limit in flight), AbstractPartitionedLimiter (partitions with their own "
               "busy counts + a shared in-flight count), AbstractLimiter (bypass resolver, limit updates), "
               "LifoBlockingLimiter / BlockingLimiter (blocking: careful); limit: WindowedLimit (sample windows "
               "swapped by CAS), AIMDLimit, VegasLimit, Gradient2Limit, SettableLimit. Builders accept a clock "
               "(nanoTime supplier): inject a constant or manual one."),
    dict(slug="bucket4j", repo="bucket4j/bucket4j", group="K", stars=2827,
         coords=["com.bucket4j:bucket4j_jdk17-core:8.23.0"],
         hints="Not in the first run's pool. io.github.bucket4j.local: LockFreeBucket (CAS on an AtomicReference "
               "to an immutable-by-discipline BucketState: tryConsume/addTokens/forceAddTokens/reset/"
               "replaceConfiguration/getAvailableTokens/estimateAbilityToConsume), SynchronizedBucket, "
               "LocalBucketBuilder with a custom TimeMeter (manual time) and ConcurrencyStrategy (LOCK_FREE, "
               "SYNCHRONIZED, REENTRANT_LOCK_PROTECTED); BucketState64BitsInteger / BucketStateIEEE754. Check that "
               "a state published by CAS is never mutated afterwards and that tokens are never over-consumed."),
]
