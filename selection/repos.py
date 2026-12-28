"""The 40 selected repositories: what to fetch and where to start looking.

`hints` are starting points recalled from general knowledge of the projects, NOT verified facts:
the agent testing a repository must confirm every class name against the fetched sources.
"""

REPOS = [
    # ---- Group A: concurrency-centric libraries and language runtimes -------------------------------------
    dict(slug="guava", repo="google/guava", group="A", coords=["com.google.guava:guava:33.8.0-jre"],
         hints="com.google.common.util.concurrent: Striped (lazy/weak variants), AtomicLongMap, AtomicDouble, "
               "AtomicDoubleArray, ExecutionSequencer, SequentialExecutor, AbstractFuture (lazySet on waiters), "
               "Monitor, RateLimiter; com.google.common.collect: ConcurrentHashMultiset, Interners, MapMaker; "
               "com.google.common.cache.LocalCache (via CacheBuilder; segments with lock-free reads); "
               "com.google.common.base.Suppliers.memoize / memoizeWithExpiration (racy lazy init)."),
    dict(slug="rxjava", repo="ReactiveX/RxJava", group="A", coords=["io.reactivex.rxjava3:rxjava:3.1.12"],
         hints="io.reactivex.rxjava3.internal.queue: SpscArrayQueue, SpscLinkedArrayQueue, MpscLinkedQueue "
               "(lazySet-based); io.reactivex.rxjava3.internal.util: AtomicThrowable, HalfSerializer, "
               "BackpressureHelper, QueueDrainHelper, AppendOnlyLinkedArrayList; operators.SpscLinkedArrayQueue; "
               "disposables: CompositeDisposable, SequentialDisposable, DisposableHelper; subjects/processors "
               "(PublishSubject subscriber arrays, ReplaySubject buffers, UnicastSubject)."),
    dict(slug="jdk", repo="openjdk/jdk", group="A", coords=[],
         hints="java.util.concurrent of the running JDK 17 (sources: unzip the needed files from "
               "/usr/lib/jvm/java-17-openjdk-amd64/lib/src.zip, module java.base). The classes use VarHandle "
               "access modes deliberately: ConcurrentLinkedQueue, ConcurrentLinkedDeque, ConcurrentSkipListMap, "
               "ConcurrentHashMap, LinkedTransferQueue (non-blocking ops only), CopyOnWriteArrayList, "
               "ConcurrentSkipListSet, Exchanger-free; atomic: LongAdder, AtomicReferenceArray; "
               "CompletableFuture (complete/getNow), FutureTask-free. Keep scenarios small: these are large "
               "structures and the checker may time out; a TIMEOUT is a valid result."),
    dict(slug="disruptor", repo="LMAX-Exchange/disruptor", group="A", coords=["com.lmax:disruptor:4.0.0"],
         hints="com.lmax.disruptor: Sequence (set = release write, setVolatile, compareAndSet), "
               "SingleProducerSequencer / MultiProducerSequencer (next/tryNext/publish/isAvailable/"
               "getHighestPublishedSequence, gating sequences), RingBuffer (tryPublishEvent + a manual consumer "
               "that reads through a SequenceBarrier or directly via cursor/isAvailable), SequenceGroup, "
               "util.Util.getMinimumSequence. Model a producer and a consumer as non-parallel groups."),
    dict(slug="caffeine", repo="ben-manes/caffeine", group="A",
         coords=["com.github.ben-manes.caffeine:caffeine:3.3.1"],
         hints="com.github.benmanes.caffeine.cache: BoundedLocalCache via Caffeine.newBuilder() with "
               "executor(Runnable::run) and a fake Ticker (put/getIfPresent/invalidate/asMap ops; maximumSize "
               "eviction is asynchronous by design — test only what is promised), UnboundedLocalCache, "
               "MpscGrowableArrayQueue (package-private: put the test in the same package), BoundedBuffer / "
               "StripedBuffer (lossy by design), ConcurrentStatsCounter, async cache getIfPresent/put."),
    dict(slug="scala", repo="scala/scala", group="A", coords=["org.scala-lang:scala-library:2.13.16"],
         hints="scala.collection.concurrent.TrieMap (put/get/remove/putIfAbsent/replace, readOnlySnapshot/"
               "snapshot), scala.concurrent.impl.Promise (DefaultPromise: tryComplete/isCompleted/value, "
               "linking), scala.collection.immutable.LazyList state / Vector are immutable (skip), "
               "scala.concurrent.SyncVar, scala.collection.mutable are not thread-safe (skip). Scala 2.13 "
               "classes are callable from Kotlin; Option values need unwrapping to comparable results. "
               "Use the newest 2.13.x release available on Maven Central if 2.13.16 is not it."),
    dict(slug="coroutines", repo="Kotlin/kotlinx.coroutines", group="A",
         coords=["org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.11.0"],
         hints="Lincheck itself ships kotlinx-coroutines-core 1.7.3 first on the classpath, and hunt-fetch skips "
               "that artifact: copy the 1.11.0 jar from ~/.cache/coursier/v1/https/repo1.maven.org/maven2/org/"
               "jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.11.0/ into repos/coroutines/lib-first/ so that "
               "it wins (verify with a test that prints the loaded jar of kotlinx.coroutines.Job). Structures: "
               "kotlinx.coroutines.internal: LockFreeLinkedListHead/Node, LockFreeTaskQueue, ThreadSafeHeap, "
               "ConcurrentLinkedList segments, ResizableAtomicArray, OnDemandAllocatingPool; scheduling.WorkQueue; "
               "channels.Channel (trySend/tryReceive/close, non-suspending ops first), sync.Mutex "
               "(tryLock/unlock/holdsLock), sync.Semaphore (tryAcquire/release), MutableStateFlow "
               "(value/compareAndSet/update), CompletableDeferred, Job state machine (complete/cancel/isActive). "
               "Internal classes are public in bytecode; use @Suppress(\"INVISIBLE_MEMBER\", "
               "\"INVISIBLE_REFERENCE\") or reflection-free wrappers. Suspend operations are supported by "
               "Lincheck (suspend fun as @Operation) but keep to non-suspending ones unless needed."),
    dict(slug="akka", repo="akka/akka-core", group="A", coords=["com.typesafe.akka:akka-actor_2.13:2.8.8"],
         hints="2.8.8 is the last non-milestone release on Maven Central (newer ones live in Akka's own "
               "token-protected repository). akka.dispatch.AbstractNodeQueue (MPSC, Vyukov: add/poll/peek/"
               "isEmpty/count; single consumer), akka.dispatch.AbstractBoundedNodeQueue (bounded MPMC-ish: "
               "add/poll/peek/isEmpty/size; uses Unsafe putOrdered), akka.util.ConcurrentMultiMap / Index, "
               "akka.util.Switch, akka.dispatch.Mailbox status bits, akka.actor.LightArrayRevolverScheduler "
               "TaskHolder, akka.util.SerializedSuspendableExecutionContext, akka.pattern.CircuitBreaker state. "
               "The queue classes are abstract Java classes: subclass them trivially in the test."),
    dict(slug="clojure", repo="clojure/clojure", group="A", coords=["org.clojure:clojure:1.12.6"],
         hints="clojure.lang: Atom (swap/reset/compareAndSet with IFn), Delay (deref/isRealized; plain val "
               "behind a volatile lock field), LazySeq (seq/first; plain fields behind a lock), Volatile, "
               "Ref + LockingTransaction (STM; likely too heavy: try one tiny scenario), Agent-free, "
               "PersistentHashMap / PersistentVector with transients are thread-confined (skip), "
               "Var root binding (bindRoot/alter/deref), MultiFn caches, Keyword/Symbol interning "
               "(Keyword.intern concurrently), Namespace.intern/reference maps. Loading clojure.lang.RT runs "
               "clojure/core init: touch it once in the test class' companion/static init."),
    dict(slug="reactor", repo="reactor/reactor-core", group="A",
         coords=["io.projectreactor:reactor-core:3.8.8"],
         hints="reactor.util.concurrent: Queues.small()/one()/unbounded()/get(n) -> SpscArrayQueue, "
               "SpscLinkedArrayQueue, MpscLinkedQueue, OneQueue (package-private: test in package "
               "reactor.util.concurrent); reactor.core.Disposables (composite, swap, single), "
               "reactor.core.publisher.Operators (addCap/produced/terminate/set/replace helpers on "
               "AtomicFieldUpdaters), Sinks.many()/one() tryEmit* (documented serialization rules), "
               "reactor.core.publisher.SinkManyBestEffort / EmitterProcessor subscriber arrays, "
               "reactor.util.context is immutable (skip), reactor.core.scheduler.* (skip, thread pools)."),
    dict(slug="quasar", repo="puniverse/quasar", group="A", coords=["co.paralleluniverse:quasar-core:0.8.0"],
         hints="co.paralleluniverse.strands.queues: SingleConsumerArrayObjectQueue, SingleConsumerLinkedObjectQueue,"
               " SingleConsumerLinkedArrayObjectQueue, SingleConsumerArrayIntQueue, CircularObjectBuffer "
               "(single producer / multi consumer broadcast), BoxQueue; co.paralleluniverse.concurrent.util: "
               "ConcurrentSkipListPriorityQueue-free, SingleConsumerNonblockingProducerDelayQueue, "
               "ScheduledSingleThreadExecutor-free; co.paralleluniverse.strands.concurrent / channels need "
               "fiber instrumentation (skip unless they work with plain threads); "
               "co.paralleluniverse.common.util: ConcurrentSet, Objects. Heavy use of sun.misc.Unsafe "
               "putOrderedObject. The project is dormant; 0.8.0 is its last release."),
    dict(slug="zio", repo="zio/zio", group="A", coords=["dev.zio:zio_2.13:2.1.27"],
         hints="zio.internal: MutableConcurrentQueue.bounded/unbounded -> RingBufferPow2, RingBufferArb, "
               "OneElementConcurrentQueue, LinkedQueue (offer/poll/size/isEmpty/isFull); zio.internal.Hub "
               "(Hub.bounded/unbounded: BoundedHubArb, BoundedHubPow2, BoundedHubSingle, UnboundedHub with "
               "publish/subscribe + Subscription.poll/unsubscribe; uses lazySet + plain arrays), "
               "zio.internal.PartitionedRingBuffer / PartitionedLinkedQueue, zio.internal.WeakConcurrentBag "
               "(GC-dependent: skip), zio.internal.Sync, zio.internal.UpdateOrderLinkedMap. These are Scala "
               "classes callable from Kotlin (private[zio] is public in bytecode); poll takes a default value."),
    dict(slug="agrona", repo="aeron-io/agrona", group="A", coords=["org.agrona:agrona:2.7.1"],
         hints="org.agrona.concurrent: OneToOneConcurrentArrayQueue, ManyToOneConcurrentArrayQueue, "
               "ManyToManyConcurrentArrayQueue, ManyToOneConcurrentLinkedQueue (offer/poll/peek/size, drain), "
               "status.AtomicCounter over an UnsafeBuffer wrapping a heap byte[] (may hit the off-heap/byte[] "
               "tool gap: check sc first), CachedEpochClock / CachedNanoClock, SnowflakeIdGenerator, "
               "ringbuffer.OneToOneRingBuffer / ManyToOneRingBuffer and broadcast.* over AtomicBuffer "
               "(byte[]-backed: probably a tool gap), collections are not thread-safe (skip), "
               "org.agrona.concurrent.AtomicBuffer-based CountersManager (skip if gap)."),
    dict(slug="eclipse-collections", repo="eclipse-collections/eclipse-collections", group="A",
         coords=["org.eclipse.collections:eclipse-collections:13.0.0"],
         hints="org.eclipse.collections.impl.map.mutable.ConcurrentHashMap (own lock-free map with incremental "
               "resize: put/get/remove/putIfAbsent/replace/getIfAbsentPut/updateValue/size) and "
               "ConcurrentHashMapUnsafe (same over sun.misc.Unsafe), ConcurrentMutableHashMap (JDK wrapper), "
               "impl.list.mutable.MultiReaderFastList, impl.set.mutable.MultiReaderUnifiedSet, "
               "impl.bag.mutable.MultiReaderHashBag (RW-lock based), SynchronizedMutable* (skip), "
               "impl.map.mutable.ConcurrentHashMap parallel ops (skip)."),
    dict(slug="hdrhistogram", repo="HdrHistogram/HdrHistogram", group="A",
         coords=["org.hdrhistogram:HdrHistogram:2.2.2"],
         hints="org.HdrHistogram: WriterReaderPhaser (writerCriticalSectionEnter/Exit, readerLock, flipPhase — "
               "uses lazySet; build a tiny double-buffer on top and check that the reader never sees a writer "
               "inside the buffer it swapped out), Recorder / SingleWriterRecorder (recordValue + "
               "getIntervalHistogram: every recorded value appears in exactly one interval histogram), "
               "ConcurrentHistogram (recordValue concurrent with getTotalCount/copy; auto-resize off and on), "
               "AtomicHistogram, DoubleRecorder. Use small value ranges, e.g. new ConcurrentHistogram(2) with "
               "highestTrackableValue small, to keep arrays tiny."),
    dict(slug="cats-effect", repo="typelevel/cats-effect", group="A",
         coords=["org.typelevel:cats-effect_2.13:3.7.1"],
         hints="cats.effect.std (cats-effect-std artifact, pulled transitively): the unsafe queues "
               "UnsafeBounded / UnsafeUnbounded (put/take with FailureSignal on empty/full; MPMC), "
               "cats.effect.unsafe: LocalQueue (work-stealing queue: enqueue/dequeue by the owner, "
               "stealInto by others; plain buffer + lazySet tail publisher), ScalQueue (offer/poll/remove), "
               "TimerHeap / TimerSkipList, WeakBag (GC: skip), IORuntime-free. cats.effect.kernel.Ref / "
               "Deferred need an IO runtime (skip or call .unsafeRunSync-free variants only). Scala classes: "
               "private[effect] members are public in bytecode; constructors may need explicit arguments."),
    # ---- Group B: most-starred projects that embed their own concurrent structures ---------------------------
    dict(slug="elasticsearch", repo="elastic/elasticsearch", group="B", jdk=21,
         coords=["org.elasticsearch:elasticsearch:9.5.6"],
         hints="Needs JDK 21 (prefix commands with HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64); if the "
               "server jar pulls too much or fails to load, fall back to the last 8.x. "
               "org.elasticsearch.common.cache.Cache (CacheBuilder: get/put/invalidate/computeIfAbsent/count), "
               "org.elasticsearch.common.util.concurrent: CountDown, KeyedLock, AbstractRefCounted / "
               "org.elasticsearch.core.AbstractRefCounted (tryIncRef/decRef/hasReferences), "
               "ConcurrentDequeRecycler-free, SizeBlockingQueue, AdjustableSemaphore, ReleasableLock, "
               "RunOnce, ThrottledTaskRunner-free; org.elasticsearch.action.support: SubscribableListener "
               "(addListener/onResponse/isDone), RefCountingRunnable, CountDownActionListener, "
               "GroupedActionListener, PlainActionFuture; org.elasticsearch.common.util.SingleObjectCache "
               "(plain lastRefreshTimestamp), org.elasticsearch.common.util.concurrent.ConcurrentCollections."),
    dict(slug="spring", repo="spring-projects/spring-framework", group="B",
         coords=["org.springframework:spring-core:7.0.10"],
         hints="org.springframework.util.ConcurrentReferenceHashMap (strong refs are not available: use "
               "ReferenceType.SOFT with a tiny map; put/get/remove/putIfAbsent/replace/size; lock-free reads "
               "of plain array slots), org.springframework.util.ConcurrentLruCache (get(key) with a generator, "
               "contains/remove/size; read/write buffers with lazySet), "
               "org.springframework.util.function.SingletonSupplier, "
               "org.springframework.util.ConcurrentLinkedMultiValueMap-free, "
               "org.springframework.core.io.buffer.*-free, org.springframework.util.concurrent.* futures "
               "(SettableListenableFuture if still present), org.springframework.cache.concurrent."
               "ConcurrentMapCache (spring-context; optional), org.springframework.util.backoff-free."),
    dict(slug="dubbo", repo="apache/dubbo", group="B", coords=["org.apache.dubbo:dubbo-common:3.3.7"],
         hints="org.apache.dubbo.common.utils: ConcurrentHashSet, LFUCache, LRUCache, LRU2Cache, "
               "AtomicPositiveInteger, ConcurrentHashMapUtils, Holder/DCL helpers; "
               "org.apache.dubbo.common.threadpool: MemorySafeLinkedBlockingQueue, serial.SerializingExecutor, "
               "ThreadlessExecutor; org.apache.dubbo.common.timer.HashedWheelTimer (needs threads: skip or "
               "minimal), org.apache.dubbo.common.threadlocal.InternalThreadLocal-free, "
               "org.apache.dubbo.common.resource.GlobalResourcesRepository, org.apache.dubbo.common.cache."
               "FileCacheStore-free, org.apache.dubbo.common.extension.ExtensionLoader holders (double-checked "
               "locking over Holder with a volatile value), org.apache.dubbo.rpc.filter.tps.StatItem "
               "(dubbo-rpc-api; plain fields, check-then-act), org.apache.dubbo.common.utils.Stack-free. "
               "Look for lazy initialisation without volatile."),
    dict(slug="netty", repo="netty/netty", group="B",
         coords=["io.netty:netty-common:4.2.21.Final", "io.netty:netty-buffer:4.2.21.Final"],
         hints="io.netty.util.Recycler (get/recycle of handles across threads; state via field updater with "
               "lazySet in the unguarded path), io.netty.util.internal: PlatformDependent.newMpscQueue / "
               "newFixedMpscQueue / newSpscQueue (shaded JCTools: the reference repo already covers the "
               "algorithms; one test that the shaded copy behaves the same is enough), MpscIntQueue (new in "
               "4.2: offer/poll/drain/fill), ReferenceCountUpdater via AbstractReferenceCounted "
               "(retain/release/refCnt), io.netty.util.concurrent.DefaultPromise (trySuccess/tryFailure/"
               "isDone/getNow/cancel, addListener with ImmediateEventExecutor), "
               "io.netty.util.DefaultAttributeMap (attr/hasAttr, getAndSet/compareAndSet/remove), "
               "io.netty.util.internal.ConcurrentSet-free, io.netty.util.HashedWheelTimer (thread: skip), "
               "io.netty.buffer.AbstractReferenceCountedByteBuf refCnt via UnpooledByteBufAllocator heap bufs."),
    dict(slug="kafka", repo="apache/kafka", group="B",
         coords=["org.apache.kafka:kafka-clients:4.4.0", "org.apache.kafka:kafka-server-common:4.4.0"],
         hints="org.apache.kafka.common.utils.CopyOnWriteMap (put/get/remove/putIfAbsent/replace), "
               "org.apache.kafka.common.internals.KafkaFutureImpl (complete/completeExceptionally/isDone/"
               "getNow), org.apache.kafka.server.util.timer: TimingWheel / TimerTaskList / TimerTaskEntry "
               "(add/cancel/advanceClock with a mock time; server-common), org.apache.kafka.common.cache."
               "SynchronizedCache + LRUCache, org.apache.kafka.common.metrics.Sensor.record with a fixed "
               "MockTime vs. metric value reads, org.apache.kafka.clients.producer.internals.BufferPool "
               "(tryAllocate-free: blocking; skip), org.apache.kafka.common.utils.internals/-free, "
               "org.apache.kafka.server.util.ShutdownableThread-free, "
               "org.apache.kafka.common.requests/-free. Look for plain fields read outside locks."),
    dict(slug="skywalking", repo="apache/skywalking", group="B",
         coords=["org.apache.skywalking:library-datacarrier-queue:10.1.0"],
         hints="If 10.1.0 does not resolve with its parent POM, fetch the jar directly or try the newest "
               "version listed in maven-metadata.xml; the agent-side twin is "
               "org.apache.skywalking:apm-datacarrier:8.8.1. "
               "org.apache.skywalking.oap.server.library.datacarrier: buffer.Buffer (save from producers, "
               "obtain from one consumer; plain Object[] slots + AtomicRangeInteger index, BufferStrategy "
               "IF_POSSIBLE vs BLOCKING), buffer.ArrayBlockingQueueBuffer, buffer.Channels, "
               "common.AtomicRangeInteger (getAndIncrement wraps in range), DataCarrier.produce + a manual "
               "consumer calling Buffer.obtain (avoid ConsumerThread: it spins in its own thread), "
               "partition.* . Check that every saved element is obtained exactly once and fully initialised."),
    dict(slug="hystrix", repo="Netflix/Hystrix", group="B", coords=["com.netflix.hystrix:hystrix-core:1.5.18"],
         hints="com.netflix.hystrix.util: HystrixRollingNumber (increment/add/updateRollingMax + "
               "getRollingSum/getCumulativeSum with a fake Time: the constructor taking Time is package-"
               "private -> test in package com.netflix.hystrix.util; BucketCircularArray with "
               "AtomicReference<ListState>, bucket roll under tryLock), HystrixRollingPercentile "
               "(addValue/getPercentile with fake Time), LongAdder / LongMaxUpdater / Striped64 (jsr166e "
               "copies: add/sum, update/max), HystrixTimer-free; com.netflix.hystrix.HystrixCircuitBreaker "
               "(Factory instances need properties: heavy), "
               "com.netflix.hystrix.collapser.RequestBatch-free. The library is in maintenance mode."),
    dict(slug="redisson", repo="redisson/redisson", group="B", coords=["org.redisson:redisson:4.8.0"],
         hints="Only the in-JVM parts (no Redis server): org.redisson.misc.AsyncSemaphore (acquire returns a "
               "CompletableFuture, release; counter + ConcurrentLinkedQueue of listeners: check that no "
               "permit is lost and no waiter is stranded), org.redisson.pubsub.AsyncSemaphore-free, "
               "org.redisson.cache: LRUCacheMap, LFUCacheMap, ReferenceCacheMap, NoneCacheMap, "
               "AbstractCacheMap (put/get/remove with size limit, no TTL), FastRemovalQueue "
               "(add/remove/poll/moveToTail; node locks), org.redisson.misc.CountableListener / "
               "CompletableFutureWrapper-free, org.redisson.misc.WrappedLock, "
               "org.redisson.client.handler.StateLevel-free, org.redisson.misc.RedissonPromise-free. "
               "If 4.8.0 needs a JDK newer than 17, use JDK 21 via HUNT_JAVA_HOME."),
    dict(slug="sentinel", repo="alibaba/Sentinel", group="B", coords=["com.alibaba.csp:sentinel-core:1.8.10"],
         hints="com.alibaba.csp.sentinel.slots.statistic.base: LeapArray (currentWindow(timeMillis) with "
               "explicit times, values(timeMillis); AtomicReferenceArray + tryLock reset; WindowWrap has plain "
               "fields), LongAdder / Striped64 copies, UnaryLeapArray; slots.statistic.metric: ArrayMetric, "
               "BucketLeapArray, occupy.OccupiableBucketLeapArray; slots.block.flow.controller: "
               "RateLimiterController / WarmUpController (canPass with explicit time is not exposed: uses "
               "TimeUtil — a background thread; check whether time can be fixed), "
               "slots.block.flow.param.ConcurrentLinkedHashMapWrapper / CacheMap (sentinel-parameter-flow-"
               "control), com.alibaba.csp.sentinel.concurrent.NamedThreadFactory-free, "
               "com.alibaba.csp.sentinel.util.function, node.StatisticNode curThreadNum (LongAdder). "
               "Statistics are documented as approximate in places: quote what is promised."),
    dict(slug="rocketmq", repo="apache/rocketmq", group="B",
         coords=["org.apache.rocketmq:rocketmq-common:5.5.1", "org.apache.rocketmq:rocketmq-store:5.5.1"],
         hints="org.apache.rocketmq.common: CountDownLatch2 (reset/countDown/getCount/await with zero "
               "timeout), ServiceThread wakeup protocol (hasNotified AtomicBoolean + waitPoint: a wakeup() "
               "concurrent with waitForRunning must not be lost — model with explore(): one thread calls "
               "wakeup(), the other runs one waitForRunning(Long.MAX-ish) round), "
               "common.utils.ConcurrentHashMapUtils, common.concurrent.*, common.stats.StatsItem, "
               "common.ThreadLocalIndex-free; org.apache.rocketmq.store: PutMessageSpinLock / "
               "PutMessageReentrantLock, ReferenceResource (hold/release/shutdown/isAvailable), "
               "store.queue.*-free, store.timer.TimerWheel-free (mmap), "
               "org.apache.rocketmq.remoting.common.SemaphoreReleaseOnlyOnce (rocketmq-remoting). "
               "rocketmq-store pulls many dependencies; if it is too heavy keep to rocketmq-common."),
    dict(slug="hikaricp", repo="brettwooldridge/HikariCP", group="B", coords=["com.zaxxer:HikariCP:7.1.0"],
         hints="com.zaxxer.hikari.util.ConcurrentBag (add/borrow with zero or tiny timeout/requite/remove/"
               "reserve/unreserve/getCount/values(state); entries implement IConcurrentBagEntry with a CAS'd "
               "state; a borrow must never return an entry that another borrower holds; the listener's "
               "addBagItem can be a no-op), com.zaxxer.hikari.util.FastList (not thread-safe: skip), "
               "com.zaxxer.hikari.util.SuspendResumeLock, com.zaxxer.hikari.pool.PoolEntry state transitions "
               "(package-private: test in package), com.zaxxer.hikari.util.ClockSource-free. ConcurrentBag "
               "uses a ThreadLocal list and a SynchronousQueue hand-off: borrow with timeout 0 may still "
               "poll the hand-off queue — check that the checker handles SynchronousQueue (sc first)."),
    dict(slug="intellij", repo="JetBrains/intellij-community", group="B", coords=[],
         hints="The platform artifacts are not on Maven Central and the JetBrains repository is unreachable "
               "from this machine: download the needed Java source files from GitHub instead "
               "(find paths with: cd /work && gh api -X GET search/code -f "
               "q='filename:ConcurrentIntObjectHashMap.java repo:JetBrains/intellij-community' --jq "
               "'.items[].path', then curl https://raw.githubusercontent.com/JetBrains/intellij-community/"
               "master/<path>) into repos/intellij/java-src/<package dirs>/ and build them with "
               "$H/bin/hunt-javac repos/intellij (stub the few annotations/helpers they need, keep the "
               "structure code unmodified, record the commit SHA of master you downloaded from). "
               "Targets in com.intellij.util.containers / com.intellij.util.concurrency: "
               "ConcurrentIntObjectHashMap, ConcurrentLongObjectHashMap, ConcurrentBitSetImpl, "
               "LockFreeCopyOnWriteArrayList, ConcurrentFactoryMap, ConcurrentThreeStateBitSet / "
               "ConcurrentPackedBitsArray, AtomicFieldUpdater helpers, ConcurrentList."),
    dict(slug="questdb", repo="questdb/questdb", group="B", jdk=21, coords=["org.questdb:questdb:10.2.0"],
         hints="Use JDK 21 if the class files need it. io.questdb.mp: RingQueue + sequences (MPSequence, "
               "SPSequence, MCSequence, SCSequence: next()/done(cursor), -1 = empty/full, -2 = contention), "
               "ConcurrentQueue (unbounded MPMC), SOCountDownLatch, SimpleSpinLock, SimpleWaitingLock, "
               "WorkerPool-free; io.questdb.std: ConcurrentHashMap / ConcurrentIntHashMap / "
               "ConcurrentLongHashMap (jsr166 ports), AtomicIntList, ConcurrentAssociativeCache, "
               "WeakClosableObjectPool-free, io.questdb.std.Rnd-free; io.questdb.cairo.pool-free (files). "
               "questdb loads a native library in io.questdb.std.Os / Unsafe static init: check that the "
               "classes load on Linux x86-64; if a class touches native memory it is out of scope."),
    dict(slug="neo4j", repo="neo4j/neo4j", group="B", jdk=21,
         coords=["org.neo4j:neo4j-concurrent:2026.10.2", "org.neo4j:neo4j-common:2026.10.2",
                 "org.neo4j:neo4j-id-generator:2026.10.2", "org.neo4j:neo4j-collections:2026.10.2"],
         hints="Needs JDK 21 (HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64); verify each coordinate "
               "exists and drop the ones that do not. org.neo4j.util.concurrent: WorkSync (apply(work): every "
               "submitted Work is applied exactly once; combining queue), BinaryLatch (release/await), "
               "ArrayQueueOutOfOrderSequence / OutOfOrderSequence (offer(number, meta)/get/"
               "highestEverSeen), DecayingFlags-free, Futures-free; org.neo4j.internal.id.indexed: "
               "ConcurrentSparseLongBitSet, MpmcLongQueue / SpmcLongQueue / DynamicConcurrentLongQueue "
               "(offer/takeOrDefault/size); org.neo4j.collection: -free; org.neo4j.kernel.impl.locking "
               "(forseti) is in neo4j-kernel (heavy: optional)."),
    dict(slug="pulsar", repo="apache/pulsar", group="B", jdk=21, coords=["org.apache.pulsar:pulsar-common:5.0.1"],
         hints="Use JDK 21 if needed; if 5.0.1 no longer ships these classes, also try 4.0.x / 3.3.x and say "
               "which version has what. org.apache.pulsar.common.util.collections: ConcurrentLongHashMap, "
               "ConcurrentLongLongHashMap, ConcurrentLongLongPairHashMap, ConcurrentLongPairSet, "
               "ConcurrentOpenHashMap, ConcurrentOpenHashSet (StampedLock sections with optimistic reads of "
               "plain arrays: get/put/remove/putIfAbsent/computeIfAbsent/size, with tiny capacity and "
               "concurrencyLevel 1 to force rehash and shrink), ConcurrentBitSet, GrowableArrayBlockingQueue "
               "(offer/poll/peek/size non-blocking), ConcurrentOpenLongPairRangeSet, "
               "ConcurrentBitmapSortedLongPairSet, org.apache.pulsar.common.util.RateLimiter-free, "
               "org.apache.pulsar.common.util.Backoff-free, common.util.FutureUtil-free."),
    dict(slug="vertx", repo="eclipse-vertx/vert.x", group="B", coords=["io.vertx:vertx-core:5.2.3"],
         hints="io.vertx.core.internal.concurrent / io.vertx.core.impl: InboundMessageQueue / "
               "OutboundMessageQueue / MessageChannel (single consumer + producers, WIP counters), "
               "io.vertx.core.internal.pool.CombinerExecutor (submit(action): actions run serially, none "
               "lost), SimpleConnectionPool via its Executor, io.vertx.core.impl.utils."
               "ConcurrentCyclicSequence (add/remove/next/first/size; copy-on-write + AtomicInteger), "
               "io.vertx.core.internal.TaskQueue-free (needs executor), io.vertx.core.shareddata.impl."
               "LocalMapImpl / AsynchronousLock-free, io.vertx.core.impl.future.FutureImpl / PromiseImpl "
               "(tryComplete/tryFail/isComplete/result without a context), io.vertx.core.net.impl.pool-free, "
               "io.vertx.core.impl.ConcurrentHashSet. Verify names against 5.2.3 sources (packages moved "
               "between 4.x and 5.x)."),
    dict(slug="ktor", repo="ktorio/ktor", group="B",
         coords=["io.ktor:ktor-utils-jvm:3.6.1", "io.ktor:ktor-io-jvm:3.6.1"],
         hints="io.ktor.utils.io.pool.DefaultPool (borrow/recycle; lock-free stack with a plain IntArray of "
               "next links and a versioned top), ByteArrayPool-free, io.ktor.util.collections: "
               "ConcurrentMap / ConcurrentSet (wrappers), CopyOnWriteHashMap (computeIfAbsent/put/get/"
               "remove), io.ktor.util.AttributesJvm ConcurrentSafeAttributes, io.ktor.util.pipeline-free, "
               "io.ktor.utils.io.ByteChannel (suspending; flush/close state machine: heavy, optional), "
               "io.ktor.util.internal.LockFreeLinkedList* (older versions), io.ktor.util.date-free, "
               "io.ktor.events.Events (subscribe/unsubscribe/raise with CopyOnWriteHashMap + "
               "LockFreeLinkedList). Ktor 3.6 may need a newer kotlin-stdlib than Lincheck's 2.2.0: if "
               "loading fails, put the needed kotlin-stdlib jar into repos/ktor/lib-first/."),
    dict(slug="druid", repo="apache/druid", group="B", jdk=21, coords=["org.apache.druid:druid-processing:39.0.0"],
         hints="Large dependency set: if resolution is too heavy, fetch only the druid-processing jar and "
               "the few dependencies the tested classes need (guava, jackson-annotations, …). "
               "org.apache.druid.collections: StupidPool (take/close of holders; ConcurrentLinkedQueue + "
               "AtomicLong counters; leak detection uses Cleaner: disable/avoid), DefaultBlockingPool "
               "(pollObject/takeBatch non-blocking variants), ReferenceCountingResourceHolder, "
               "CloseableDefaultBlockingPool; org.apache.druid.java.util.emitter.core: Batch "
               "(AbstractQueuedLongSynchronizer bit-packed state: tryAddEvent/seal — package-private: test "
               "in package), ConcurrentTimeCounter (add/getTimeSumAndCountAndReset/getAndResetMaxTime), "
               "EmittedBatchCounter; org.apache.druid.segment.ReferenceCountingCloseableObject "
               "(increment/decrement/close), org.apache.druid.utils.CircularBuffer-free, "
               "org.apache.druid.concurrent.LifecycleLock, org.apache.druid.java.util.common.concurrent."
               "ScheduledExecutors-free, org.apache.druid.common.guava.SettableSupplier."),
    dict(slug="grpc", repo="grpc/grpc-java", group="B",
         coords=["io.grpc:grpc-core:1.85.1", "io.grpc:grpc-api:1.85.1"],
         hints="io.grpc.SynchronizationContext (execute/executeLater/drain: tasks run serially in order, none "
               "lost; ConcurrentLinkedQueue + AtomicReference<Thread>), io.grpc.internal.SerializingExecutor "
               "(execute with a direct or manual executor; run-state via AtomicHelper), "
               "io.grpc.internal.AtomicBackoff (getState/backoff), io.grpc.internal.AtomicLongCounter / "
               "LongCounterFactory, io.grpc.Context (cancellation listeners: CancellableContext.cancel vs "
               "addListener/removeListener/isCancelled), io.grpc.internal.SharedResourceHolder-free, "
               "io.grpc.internal.Rescheduler-free (scheduled executor), io.grpc.internal."
               "ConnectivityStateManager (not thread-safe by contract: skip), io.grpc.internal."
               "DelayedClientCall / DelayedStream pass-through switch (setStream vs calls: needs fakes), "
               "io.grpc.internal.ManagedChannelImpl-free. Several are package-private or @Internal."),
    dict(slug="resilience4j", repo="resilience4j/resilience4j", group="B",
         coords=["io.github.resilience4j:resilience4j-core:2.4.0",
                 "io.github.resilience4j:resilience4j-circularbuffer:2.4.0",
                 "io.github.resilience4j:resilience4j-ratelimiter:2.4.0",
                 "io.github.resilience4j:resilience4j-circuitbreaker:2.4.0",
                 "io.github.resilience4j:resilience4j-bulkhead:2.4.0"],
         hints="io.github.resilience4j.circularbuffer.ConcurrentEvictingQueue (offer/poll/peek/size/clear/"
               "toArray; StampedLock with optimistic reads over plain fields) and ConcurrentCircularFifoBuffer;"
               " io.github.resilience4j.core.metrics: LockFreeFixedSizeSlidingWindowMetrics, "
               "LockFreeSlidingTimeWindowMetrics (with a fixed java.time.Clock), FixedSizeSlidingWindowMetrics,"
               " SlidingTimeWindowMetrics (record/getSnapshot: totals must add up); "
               "io.github.resilience4j.ratelimiter.internal.AtomicRateLimiter (acquirePermission with zero "
               "timeout; uses System.nanoTime — subclass/override currentNanoTime if possible), "
               "SemaphoreBasedRateLimiter-free; io.github.resilience4j.circuitbreaker.internal."
               "CircuitBreakerStateMachine (tryAcquirePermission/onSuccess/onError/transition…; "
               "with a fixed Clock), io.github.resilience4j.bulkhead.internal.SemaphoreBulkhead "
               "(tryAcquirePermission/releasePermission), io.github.resilience4j.core.registry."
               "InMemoryRegistryStore."),
    dict(slug="cassandra", repo="apache/cassandra", group="B",
         coords=["org.apache.cassandra:cassandra-all:5.0.9"],
         hints="Avoid anything that initialises DatabaseDescriptor. org.apache.cassandra.utils.concurrent: "
               "Accumulator (add/snapshot/isEmpty/size; plain array slots published through a counter), "
               "OpOrder (start/close of Groups, newBarrier/issue/isAfter/markBlocking: an issued barrier "
               "separates groups started before and after it), WaitQueue (register/signal: no lost signal), "
               "IntrusiveStack, Ref / RefCounted (ref/tryRef/release; leak detector uses reference queues: "
               "may be heavy), ConcurrentBiMap, LockedDynamicList, WeightedQueue-free, Semaphore / "
               "CountDownLatch / Condition own implementations (async, non-blocking parts), LoadingMap; "
               "org.apache.cassandra.net.ManyToOneConcurrentLinkedQueue (package-private; offer/poll/peek/"
               "drain/relaxedPeekLastAndOffer; lazySet-based MPSC), org.apache.cassandra.utils.memory."
               "MemtablePool SubPool accounting-free, org.apache.cassandra.utils.ExpiringMemoizingSupplier, "
               "org.apache.cassandra.concurrent.SEPExecutor-free (threads)."),
    dict(slug="tomcat", repo="apache/tomcat", group="B",
         coords=["org.apache.tomcat:tomcat-util:11.0.29", "org.apache.tomcat:tomcat-coyote:11.0.29",
                 "org.apache.tomcat:tomcat-jdbc:11.0.29"],
         hints="org.apache.tomcat.util.threads.LimitLatch (countUpOrAwait would block: use countDown/"
               "getCount/setLimit/releaseAll/reset and a countUp only when below the limit), "
               "org.apache.tomcat.util.collections: SynchronizedStack, SynchronizedQueue (push/pop, offer/"
               "poll), ConcurrentCache (put/get: eden ConcurrentHashMap + synchronized WeakHashMap), "
               "ManagedConcurrentWeakHashMap (GC: skip), ConcurrentLruCache (if present); "
               "org.apache.tomcat.util.threads.TaskQueue-free; org.apache.tomcat.jdbc.pool.FairBlockingQueue "
               "/ MultiLockFairBlockingQueue (offer/poll non-blocking; poll with zero timeout), "
               "org.apache.tomcat.util.buf.ByteChunk-free, org.apache.coyote.RequestGroupInfo-free, "
               "org.apache.tomcat.util.net.SocketProperties-free, org.apache.catalina.tribes.util-free. "
               "Verify coordinates (tomcat-jdbc versioning follows Tomcat)."),
    dict(slug="metrics", repo="dropwizard/metrics", group="B", coords=["io.dropwizard.metrics:metrics-core:4.2.40"],
         hints="com.codahale.metrics: LockFreeExponentiallyDecayingReservoir (update/getSnapshot with a manual "
               "Clock; state swap via AtomicReferenceFieldUpdater on rescale), ExponentiallyDecayingReservoir "
               "(RW lock + AtomicLong count), UniformReservoir (AtomicLongArray), SlidingWindowReservoir, "
               "SlidingTimeWindowArrayReservoir + ChunkedAssociativeLongArray, Meter / EWMA (mark + "
               "getCount/tick with a manual Clock: tickIfNecessary CAS), Counter, Histogram, Timer, "
               "CachedGauge (getValue with a manual Clock: the loader must not run twice for one interval? "
               "check what is documented), SharedMetricRegistries / MetricRegistry (register/remove/"
               "getOrAdd via ConcurrentHashMap), InstrumentedExecutorService-free. Snapshots of reservoirs "
               "are documented as statistical: assert only invariants that are promised (e.g. Counter and "
               "Meter counts are exact)."),
]

assert len(REPOS) == 39, len(REPOS)  # + JCTools, tested first as the reference example = 40
