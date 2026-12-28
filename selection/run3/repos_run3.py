"""Per-repository starting points of the third run (slug, artifacts to look at, hints).

The repositories themselves, their stars and pinned commits come from `top100.json` (`select.py`).
`artifacts` are group:artifact names WITHOUT versions (the agent takes the newest release), or `upstream` when the
code is not published. `hints` are recalled from general knowledge of the projects, NOT verified facts:
the agent must confirm every class name against the sources.
"""

H = {
 "NationalSecurityAgency/ghidra": ("ghidra", "upstream",
   "Not on Maven Central. Framework/Generic (package generic.concurrent: ConcurrentQ, GThreadPool, QResult, "
   "ConcurrentListenerSet?; ghidra.util.datastruct: WeakValueHashMap, LRUMap, CopyOnWrite*; generic.cache), "
   "Framework/Utility, Framework/DB (ghidra.framework.data locks, ghidra.util.Lock), SoftwareModeling caches. "
   "Framework/Generic needs only a few published jars (guava, commons-lang3, log4j-api)."),
 "macrozheng/mall": ("mall", "upstream",
   "Spring Boot + MyBatis e-commerce system. Look for own coordination around orders, stock, caches, id "
   "generation (Redis-based code needs a server: out of scope); likely little own concurrency."),
 "spring-projects/spring-boot": ("spring-boot", "org.springframework.boot:spring-boot, spring-boot-loader, spring-boot-actuator",
   "org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup (bounded buffer of steps), "
   "org.springframework.boot.logging.DeferredLog / DeferredLogs, "
   "org.springframework.boot.context.properties.source.SoftReferenceConfigurationPropertyCache, "
   "spring-boot-loader jar caches (org.springframework.boot.loader.net.protocol.jar.UrlJarFiles / Cache, "
   "UrlNestedJarFile), actuator in-memory repositories (InMemoryHttpExchangeRepository, InMemoryAuditEventRepository: "
   "synchronized ring buffers), org.springframework.boot.web.server.GracefulShutdown. Spring Framework itself was "
   "tested in the first run (repos/spring): do not repeat it."),
 "twitter/the-algorithm": ("the-algorithm", "upstream",
   "Scala/Java services that depend on unpublished internal Twitter libraries; find self-contained classes with own "
   "concurrency (caches, counters, batchers, rate limiters). Twitter's util/finagle were tested in run 2 (twitter-util)."),
 "2dust/v2rayNG": ("v2rayng", "upstream", "Android app (Kotlin); the proxy core is Go. Look for pure-JVM helper classes with own concurrency."),
 "termux/termux-app": ("termux", "upstream",
   "terminal-emulator module (pure Java): com.termux.terminal.ByteQueue (synchronized circular byte buffer with "
   "wait/notify between the process reader and the emulator: write/read(block)/close), TerminalSession, "
   "TerminalBuffer. Check ByteQueue's documented semantics first."),
 "topjohnwu/Magisk": ("magisk", "upstream", "Android app (Kotlin, Java) plus native code; look for pure-JVM classes with own concurrency."),
 "penpot/penpot": ("penpot", "upstream",
   "Clojure backend (backend/src/app: worker, msgbus, redis, util, rpc) and common/ (.cljc). Own concurrency in "
   "Clojure is usually atoms/agents/core.async; test only if a namespace loads with published dependencies."),
 "JetBrains/kotlin": ("kotlin", "org.jetbrains.kotlin:kotlin-stdlib, kotlin-reflect",
   "kotlin-stdlib: kotlin.SynchronizedLazyImpl, SafePublicationLazyImpl (lazy(LazyThreadSafetyMode.*)), "
   "kotlin.concurrent atomics; kotlin-reflect: kotlin.reflect.jvm.internal.impl.storage.LockBasedStorageManager "
   "(createLazyValue, createMemoizedFunction, recursion detection), kotlin.reflect.jvm.internal.ReflectProperties, "
   "CacheByClass. Lincheck itself runs on kotlin-stdlib 2.2.0: put the newest stdlib/reflect into lib-first/ and "
   "check which jar was loaded."),
 "dbeaver/dbeaver": ("dbeaver", "upstream",
   "Eclipse RCP application: plugins/org.jkiss.dbeaver.model (runtime jobs, connection/metadata caches, "
   "org.jkiss.dbeaver.model.impl.* caches with synchronized), org.jkiss.utils (pure Java utilities). Eclipse platform "
   "jars are on Maven Central under org.eclipse.platform."),
 "skylot/jadx": ("jadx", "io.github.skylot:jadx-core",
   "jadx.api.JadxDecompiler (parallel decompilation), jadx.core.dex.nodes.ClassNode (lazy load/decompile with "
   "synchronized, unload), jadx.api.impl.InMemoryCodeCache, jadx.core.utils.* caches, jadx.core.utils.tasks."),
 "team-spotube/spotube": ("spotube", "upstream", "Music app now mostly Kotlin; look for own concurrency (players, download queues, caches)."),
 "metabase/metabase": ("metabase", "upstream",
   "Clojure backend (src/metabase: query processor, sync, task scheduling, caches) plus some Java under java/. "
   "Test only what loads with published dependencies; Java helper classes first."),
 "jeecgboot/JeecgBoot": ("jeecgboot", "upstream", "Spring Boot low-code platform; look for own caches, id generators, rate limiters, locks in jeecg-boot-base-core."),
 "gedoor/legado": ("legado", "upstream", "Android book reader (Kotlin). The default branch may be nearly empty: check the other branches and record which one was read."),
 "lysine-dev/okhttp": ("okhttp", "com.squareup.okhttp3:okhttp-jvm (5.x) or okhttp",
   "okhttp3.internal.concurrent.TaskRunner / TaskQueue (lock + condition; schedule/cancel/idle), "
   "okhttp3.internal.connection.RealConnectionPool (connection reuse, cleanup), okhttp3.Dispatcher (ready/running "
   "deques, maxRequests, idle callback), okhttp3.internal.connection.RealCall (executed flag, cancel), "
   "okhttp3.internal.cache.DiskLruCache (use okio's FakeFileSystem from com.squareup.okio:okio-fakefilesystem), "
   "okhttp3.internal.http2 flow-control windows. Okio was tested in run 2."),
 "gkd-kit/gkd": ("gkd", "upstream", "Android accessibility app (Kotlin); look for pure-JVM classes with own concurrency (selector caches, rule engines)."),
 "logseq/logseq": ("logseq", "upstream", "Mostly ClojureScript (runs on JavaScript): first establish which code runs on the JVM at all (.clj/.kt/.java outside build scripts)."),
 "apache/spark": ("spark", "org.apache.spark:spark-core_2.13, spark-network-common_2.13",
   "org.apache.spark.storage.BlockInfoManager (per-block read/write locks with wait/notify: lockForReading, "
   "lockForWriting, unlock, downgradeLock), org.apache.spark.memory.ExecutionMemoryPool / UnifiedMemoryManager "
   "(acquire/release with wait/notifyAll), org.apache.spark.util.EventLoop, org.apache.spark.scheduler.AsyncEventQueue, "
   "spark-network-common (Java): TransportResponseHandler, client factories. Huge closure: HUNT_INTRANSITIVE=1."),
 "lysine-dev/retrofit": ("retrofit", "com.squareup.retrofit2:retrofit",
   "retrofit2.OkHttpCall (executed flag, lazily created raw call under synchronized, volatile canceled: "
   "execute/enqueue/cancel/isCanceled/clone), Retrofit's service method cache (loadServiceMethod). Use a fake "
   "okhttp3.Call.Factory."),
 "TeamNewPipe/NewPipe": ("newpipe", "upstream", "Android app (Java); look for pure-JVM classes with own concurrency (download manager: us.shandian.giga, caches)."),
 "YunaiV/ruoyi-vue-pro": ("ruoyi-vue-pro", "upstream", "Spring Boot platform; look for own coordination in yudao-framework (caches, tenant context, id generation, rate limiting, idempotency, locks)."),
 "halo-dev/halo": ("halo", "upstream or run.halo.app:api",
   "run.halo.app.extension.controller: DefaultQueue / DefaultDelayQueue, DefaultController, RequestSynchronizer "
   "(Kubernetes-style reconcile queue: add/take/done/dispose); run.halo.app.extension.index (indexers with "
   "read/write locks); caches."),
 "keycloak/keycloak": ("keycloak", "org.keycloak:keycloak-common, keycloak-core, keycloak-services, keycloak-model-infinispan",
   "org.keycloak.common.util.ConcurrentMultivaluedHashMap, org.keycloak.common.util.Time (static offset), "
   "public key caches with futures (org.keycloak.keys.infinispan.InfinispanPublicKeyStorageProvider, "
   "org.keycloak.keys.PublicKeyStorageUtils), org.keycloak.services.scheduled, "
   "org.keycloak.models.cache.infinispan revisions/locks, org.keycloak.utils.LockObjectsForModification."),
 "PhilJay/MPAndroidChart": ("mpandroidchart", "upstream (JitPack)", "com.github.mikephil.charting.utils.ObjectPool (synchronized object pool, pure Java?)."),
 "alibaba/arthas": ("arthas", "com.taobao.arthas:arthas-core, arthas-common",
   "com.taobao.arthas.core.distribution.impl.SharingResultDistributorImpl / PackingResultDistributorImpl "
   "(result queues with consumers), com.taobao.arthas.core.advisor.AdviceListenerManager, "
   "com.taobao.arthas.core.shell.session, com.taobao.arthas.core.shell.term.impl.http.session.LocalSessionManager, "
   "com.taobao.arthas.core.util.LogUtil."),
 "yuliskov/SmartTube": ("smarttube", "upstream", "Android TV app (Java); look for pure-JVM classes with own concurrency."),
 "shadowsocks/shadowsocks-android": ("shadowsocks", "upstream", "Android app (Kotlin); look for pure-JVM classes with own concurrency."),
 "RikkaApps/Shizuku": ("shizuku", "upstream", "Android app/service (Kotlin, Java); look for pure-JVM classes with own concurrency."),
 "airbnb/lottie-android": ("lottie", "com.airbnb.android:lottie (AAR)",
   "com.airbnb.lottie.LottieTask (result + listener sets, synchronized add/remove, executor), "
   "LottieCompositionFactory task cache, com.airbnb.lottie.network.NetworkCache. Main-thread handlers are Android."),
 "bumptech/glide": ("glide", "com.github.bumptech.glide:glide (AAR), com.github.bumptech.glide:disklrucache (jar)",
   "com.bumptech.glide.load.engine.cache.DiskCacheWriteLocker (per-key ReentrantLock with pooled entries), "
   "com.bumptech.glide.disklrucache.DiskLruCache (pure Java), com.bumptech.glide.util.LruCache, "
   "com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool, ActiveResources, "
   "com.bumptech.glide.request.RequestFutureTarget (synchronized wait/notify future)."),
 "SeleniumHQ/selenium": ("selenium", "org.seleniumhq.selenium:selenium-grid, selenium-remote-driver",
   "Grid: org.openqa.selenium.grid.sessionqueue.local.LocalNewSessionQueue (lock + conditions), "
   "org.openqa.selenium.grid.distributor.local.LocalGridModel (read/write lock over node statuses, reserve/release "
   "of slots), org.openqa.selenium.grid.node.local.SessionSlot (reserve/release), LocalSessionMap, "
   "org.openqa.selenium.events.local.GuavaEventBus."),
 "zxing/zxing": ("zxing", "com.google.zxing:core", "Readers and writers are documented as not thread-safe; establish whether anything is meant for concurrent use (static tables, caches)."),
 "Blankj/AndroidUtilCode": ("androidutilcode", "upstream", "Android utilities: ThreadUtils (task pools, cancel), CacheMemoryUtils, CacheDiskUtils, BusUtils; most touch Android classes."),
 "alibaba/nacos": ("nacos", "com.alibaba.nacos:nacos-common, nacos-client",
   "com.alibaba.nacos.common.task.engine.NacosDelayTaskExecuteEngine (lock + task map, addTask merges tasks), "
   "com.alibaba.nacos.common.notify.DefaultPublisher / NotifyCenter (event queue, subscribers), "
   "com.alibaba.nacos.common.cache.impl (SimpleCache, LruCache, SynchronizedCache, AutoExpireCache), "
   "com.alibaba.nacos.client.config.impl.CacheData (listeners, md5, sync flags)."),
 "alibaba/easyexcel": ("easyexcel", "com.alibaba:easyexcel", "Mostly single-threaded; look for shared caches (field/class metadata caches, ThreadLocal holders) used across threads."),
 "binarywang/WxJava": ("wxjava", "com.github.binarywang:weixin-java-common, weixin-java-mp",
   "me.chanjar.weixin.common.api.WxMessageInMemoryDuplicateChecker (ConcurrentHashMap + cleaner), access-token "
   "refresh with locks (me.chanjar.weixin.mp.config.impl.WxMpDefaultConfigImpl: volatile token + Lock, "
   "isAccessTokenExpired / updateAccessToken; BaseWxMpServiceImpl.getAccessToken(forceRefresh))."),
 "conductor-oss/conductor": ("conductor", "org.conductoross:conductor-core (or com.netflix.conductor:conductor-core)",
   "com.netflix.conductor.core.sync.local.LocalOnlyLock (semaphore per lock id in a cache, lease expiry), "
   "com.netflix.conductor.core.utils.SemaphoreUtil, in-memory queue / DAO implementations if any."),
 "floci-io/floci": ("floci", "upstream", "Local AWS emulator: in-memory service implementations (queues with visibility timeouts, key-value stores, locks) are prime candidates."),
 "JunkFood02/Seal": ("seal", "upstream", "Android app (Kotlin); look for pure-JVM classes with own concurrency (download queue)."),
 "librepods-org/librepods": ("librepods", "upstream", "Android app (Kotlin) with native code; look for pure-JVM classes with own concurrency."),
 "alibaba/p3c": ("p3c", "upstream", "PMD rules and IDE plugins; probably no concurrent primitives of its own: confirm."),
 "xuxueli/xxl-job": ("xxl-job", "com.xuxueli:xxl-job-core (+ upstream xxl-job-admin)",
   "com.xxl.job.core.thread.JobThread (trigger queue + dedup set: pushTriggerQueue), XxlJobExecutor job-thread "
   "registry (registJobThread/removeJobThread), TriggerCallbackThread; admin (upstream only): JobScheduleHelper "
   "time ring (ringData get-or-create list then add), JobTriggerPoolHelper (timeout counters)."),
 "TelegramMessenger/Telegram-Android": ("telegram", "upstream", "Android app (Java): org.telegram.messenger / org.telegram.tgnet; most concurrency uses Android handlers; look for pure-JVM classes (pools, caches, queues)."),
 "kestra-io/kestra": ("kestra", "io.kestra:core",
   "Runner and queue implementations (in-memory/local queues if any), io.kestra.core.utils caches, executor state "
   "maps. Check which modules are published."),
 "opendataloader-project/opendataloader-pdf": ("opendataloader-pdf", "upstream or Maven", "PDF parser; probably little own concurrency: confirm."),
 "ReVanced/revanced-manager": ("revanced-manager", "upstream", "Android app (Kotlin); look for pure-JVM classes with own concurrency."),
 "chinabugotech/hutool": ("hutool", "cn.hutool:hutool-all (5.8.x)",
   "cn.hutool.cache.impl: LRUCache, LFUCache, FIFOCache, TimedCache (ReentrantCache vs StampedCache: optimistic "
   "reads; get(key, supplier) with per-key locks), cn.hutool.core.lang.SimpleCache (read/write lock + key locks), "
   "cn.hutool.core.lang.loader.LazyLoader / AtomicLoader (lazy init), cn.hutool.core.lang.Snowflake, "
   "cn.hutool.core.map.WeakConcurrentMap / SafeConcurrentHashMap, cn.hutool.core.thread.lock.SegmentLock."),
 "Anuken/Mindustry": ("mindustry", "upstream", "Java game on the Arc framework; look for own concurrency in core/server (async logic, net)."),
 "square/leakcanary": ("leakcanary", "com.squareup.leakcanary:leakcanary-object-watcher (JVM)",
   "leakcanary.ObjectWatcher (synchronized expectWeaklyReachable / moveToRetained / clearObjectsWatchedBefore, "
   "listeners; inject the clock and a direct checkRetainedExecutor; keep watched objects strongly reachable)."),
 "apolloconfig/apollo": ("apollo", "com.ctrip.framework.apollo:apollo-client, apollo-core",
   "com.ctrip.framework.apollo.internals.DefaultConfigManager (double-checked creation of configs), AbstractConfig "
   "(listeners, cache + version counter), DefaultConfig (AtomicReference of properties), RemoteConfigRepository, "
   "RemoteConfigLongPollService (notification maps), com.ctrip.framework.apollo.core.dto.ApolloNotificationMessages."),
 "signalapp/Signal-Android": ("signal", "upstream",
   "Pure-JVM modules first (core-util-jvm or similar): org.signal.core.util.concurrent (SerialExecutor, "
   "LatestPrioritizedSerialExecutor, SettableFuture, FilteredExecutor), org.signal.core.util caches; app-side "
   "org.thoughtcrime.securesms.util.concurrent."),
 "alibaba/canal": ("canal", "com.alibaba.otter:canal.store, canal.common, canal.parse",
   "com.alibaba.otter.canal.store.memory.MemoryEventStoreWithBuffer (ring buffer: put/tryPut/get/ack/rollback with "
   "put/get/ack sequences and lock + conditions), com.alibaba.otter.canal.common.utils.BooleanMutex (AQS: set/get), "
   "com.alibaba.otter.canal.parse.index.MemoryLogPositionManager."),
 "pppscn/SmsForwarder": ("smsforwarder", "upstream", "Android app (Kotlin); look for pure-JVM classes with own concurrency."),
 "alibaba/spring-cloud-alibaba": ("spring-cloud-alibaba", "com.alibaba.cloud:spring-cloud-starter-alibaba-nacos-config, -nacos-discovery",
   "com.alibaba.cloud.nacos.refresh.NacosRefreshHistory (bounded history list), NacosContextRefresher "
   "(listener map, refresh counter), com.alibaba.cloud.nacos.discovery.NacosWatch (running flag, index), "
   "Sentinel adapters. Nacos and Sentinel themselves are separate repositories."),
 "OtterMind/Chat2DB": ("chat2db", "upstream", "Spring Boot app; look for own connection caches, context holders, AI streaming buffers."),
 "alibaba/druid": ("alibaba-druid", "com.alibaba:druid",
   "com.alibaba.druid.pool.DruidDataSource (pool: lock + notEmpty/empty conditions, getConnection/recycle/shrink; "
   "build it with com.alibaba.druid.mock.MockDriver and without its background threads if possible), "
   "com.alibaba.druid.stat.JdbcSqlStat (field-updater counters), com.alibaba.druid.util.Histogram, "
   "wall/SQL caches (LRU). apache/druid (a different project) was tested in run 1."),
 "lenve/vhr": ("vhr", "upstream", "Spring Boot HR app; probably little own concurrency: confirm."),
 "iBotPeaches/Apktool": ("apktool", "org.apktool:apktool-lib", "brut.util.BackgroundWorker / parallel decoding; resource tables are not thread-safe."),
 "OpenAPITools/openapi-generator": ("openapi-generator", "org.openapitools:openapi-generator", "Generation is single-threaded; look for static caches and memoizers used across threads (e.g. string conversion caches)."),
 "jenkinsci/jenkins": ("jenkins", "org.jenkins-ci.main:jenkins-core (HUNT_REPOS=https://repo.jenkins-ci.org/public/)",
   "jenkins.util.AtmostOneTaskExecutor (coalesces submissions), hudson.util.OneShotEvent (signal/block), "
   "hudson.util.CopyOnWriteList / CopyOnWriteMap, hudson.util.RingBufferLogHandler, "
   "jenkins.model.lazy.AbstractLazyLoadRunMap (copy-on-write index of lazily loaded builds), hudson.model.Queue."),
 "apache/flink": ("flink", "org.apache.flink:flink-streaming-java, flink-runtime, flink-core",
   "org.apache.flink.streaming.runtime.tasks.mailbox.TaskMailboxImpl (lock + condition: put/tryTake/take/quiesce/"
   "close), org.apache.flink.runtime.io.AvailabilityProvider.AvailabilityHelper (future swapping), "
   "org.apache.flink.runtime.io.network.buffer.LocalBufferPool (request/recycle, availability), "
   "org.apache.flink.core.fs.CloseableRegistry / AbstractAutoCloseableRegistry, "
   "org.apache.flink.runtime.state.heap.CopyOnWriteStateMap (snapshots). Huge closure: HUNT_INTRANSITIVE=1."),
 "bazelbuild/bazel": ("bazel", "upstream",
   "src/main/java/com/google/devtools/build/lib/concurrent: lock-free and Unsafe-based queues of the tiered "
   "executor (ConcurrentFifo, PriorityWorkerPool, TieredPriorityExecutor), MultisetSemaphore, "
   "StripedKeyedLocker / RefCountedKeyedLocker, AbstractQueueVisitor; skyframe InMemoryNodeEntry. Dependencies: "
   "guava, flogger, jsr305 from Maven Central."),
 "mihonapp/mihon": ("mihon", "upstream", "Android manga reader (Kotlin); look for pure-JVM classes with own concurrency (download cache/queue)."),
 "apache/incubator-seata": ("seata", "org.apache.seata:seata-core, seata-common, seata-server (if published)",
   "org.apache.seata.common.util.IdWorker (snowflake with CAS on a packed timestamp+sequence), server row locks "
   "(org.apache.seata.server.storage.file.lock.FileLocker: bucket maps + synchronized), "
   "org.apache.seata.core.protocol.MessageFuture, RPC channel managers (nested concurrent maps)."),
 "LSPosed/LSPosed": ("lsposed", "upstream", "Android framework (Java, native); look for pure-JVM classes with own concurrency."),
 "google-ai-edge/gallery": ("ai-edge-gallery", "upstream", "Android app (Kotlin); look for pure-JVM classes with own concurrency (model download manager)."),
 "libgdx/libgdx": ("libgdx", "com.badlogicgames.gdx:gdx",
   "com.badlogic.gdx.utils.async.AsyncExecutor / AsyncResult, com.badlogic.gdx.utils.Timer (synchronized "
   "threadLock, tasks, cancel), com.badlogic.gdx.assets.AssetManager (synchronized). Pools and collections are not "
   "thread-safe by design."),
 "alibaba/fastjson": ("fastjson", "com.alibaba:fastjson (1.2.x)",
   "com.alibaba.fastjson.util.IdentityHashMap (cache with unsynchronized put into a plain bucket array), "
   "ParserConfig / SerializeConfig deserializer caches, com.alibaba.fastjson.parser.SymbolTable, "
   "ParserConfig.addAccept/checkAutoType (accept-hash arrays updated without locks?)."),
 "JakeWharton/butterknife": ("butterknife", "com.jakewharton:butterknife-runtime (AAR)", "Deprecated; the binding cache is main-thread only: confirm and record."),
 "scwang90/SmartRefreshLayout": ("smartrefreshlayout", "upstream", "Android UI library; probably no concurrent primitives: confirm."),
 "dataease/dataease": ("dataease", "upstream", "Spring Boot BI platform; look for own caches, schedulers, data-source pools."),
 "greenrobot/EventBus": ("eventbus", "org.greenrobot:eventbus-java",
   "org.greenrobot.eventbus.EventBus (register/unregister/post/postSticky/removeStickyEvent), PendingPostQueue "
   "(synchronized, wait/notify poll), BackgroundPoster (executorRunning flag + queue), AsyncPoster, PendingPost pool "
   "(static: beware addendum B3), SubscriberMethodFinder caches. Build instances with EventBus.builder() and a "
   "direct executor; avoid getDefault()."),
 "proxyee-down-org/proxyee-down": ("proxyee-down", "upstream", "HTTP download tool on Netty: chunked download progress, connection counters, task state."),
 "CymChad/BaseRecyclerViewAdapterHelper": ("brvah", "upstream", "Android UI library; probably no concurrent primitives: confirm."),
 "komi-store/komi-store": ("komi-store", "upstream", "App store app (Kotlin); look for pure-JVM classes with own concurrency."),
 "Droid-Deck/DroidDeck": ("droiddeck", "upstream", "Android app (Kotlin) with native code; look for pure-JVM classes with own concurrency."),
 "google/gson": ("gson", "com.google.code.gson:gson",
   "com.google.gson.Gson.getAdapter (typeTokenCache + thread-local in-progress adapters, FutureTypeAdapter for "
   "recursive types: concurrent getAdapter of a self-referencing type), ConstructorConstructor, ReflectiveTypeAdapterFactory."),
 "MatsuriDayo/NekoBoxForAndroid": ("nekobox", "upstream", "Android proxy app (Kotlin, Java, Go core); look for pure-JVM classes with own concurrency."),
 "comet-ml/opik": ("opik", "upstream", "Java backend (apps/opik-backend, Dropwizard): rate limiting, caches, batching/buffering of traces, locks."),
 "thingsboard/thingsboard": ("thingsboard", "upstream",
   "common/actor: org.thingsboard.server.actors.TbActorMailbox (two ConcurrentLinkedQueues + busy/ready flags: "
   "tell/tryProcessQueue — lost-wakeup suspicion), DefaultTbActorSystem; common/queue in-memory queue "
   "(InMemoryStorage); common/cache transactional caches (CaffeineTbTransactionalCache); TbRateLimits."),
 "open-ani/animeko": ("animeko", "upstream", "Kotlin Multiplatform app; look for JVM classes with own concurrency (torrent/cache managers, utils)."),
 "google/ExoPlayer": ("exoplayer", "com.google.android.exoplayer:exoplayer-core, exoplayer-common (AAR)",
   "com.google.android.exoplayer2.util.ConditionVariable (block/open/close with a Clock), "
   "com.google.android.exoplayer2.decoder.SimpleDecoder (lock + wait/notify with a decode thread), "
   "com.google.android.exoplayer2.upstream.DefaultAllocator (synchronized), TimedValueQueue, "
   "upstream.cache.SimpleCache (span locks). The project moved to androidx/media; test the last ExoPlayer release."),
 "elunez/eladmin": ("eladmin", "upstream", "Spring Boot admin; look for own caches, online-user registries, rate limiting."),
 "tiann/KernelSU": ("kernelsu", "upstream", "Kernel root solution; the manager app is Kotlin; look for pure-JVM classes with own concurrency."),
 "oracle/graal": ("graal", "org.graalvm.sdk:collections (or graal-sdk), org.graalvm.truffle:truffle-api",
   "org.graalvm.collections.LockFreePrefixTree (lock-free trie with field updaters), LockFreePool if present; "
   "Truffle: com.oracle.truffle.api.utilities.CyclicAssumption, assumptions, ContextLocal/ThreadLocal machinery."),
 "google/iosched": ("iosched", "upstream", "Google I/O app (Kotlin); look for pure-JVM classes with own concurrency."),
}
