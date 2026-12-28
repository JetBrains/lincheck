# google-ai-edge/gallery — github:google-ai-edge/gallery@ec4f562d81d586a415494a9da2aa770b6899df39 (app sources, not published)

JDK 17. The app is not published as a library; the two tested files are compiled from the pinned commit
(equal to the `main` head on 2026-12-12) with `hunt-javac`. No Maven dependencies.
6 of the 18 `hunt-*` calls used (list under Notes). Two structures, no candidate, no tool gap.

## Scope
The repository is one Android app (Kotlin 2.2.21, AGP 9.1.1): 581 Kotlin files under
`Android/src/app/src/main/java` (`upstream-files.txt`; no JVM unit tests upstream, only four instrumented tests).
The survey grep of `GUIDE-RUN3.md` §2, widened by `@Synchronized|withLock`, matched 106 production files:
179 `Mutex`, 152 `withLock`, 149 `@Volatile`, 95 `synchronized`, 19 `@Synchronized`, 85 `ConcurrentHashMap`,
112 `Atomic*`, 15 `CopyOnWrite`.
Almost all of it sits in view models, Android services and wrappers of native engines (LiteRT-LM, MediaPipe,
ML Kit, Android TextToSpeech/AudioTrack/WorkManager), and much of it is `kotlinx.coroutines.sync.Mutex` used as
is. Files were then ranked by the number of Android/native imports, and every file with own coordination was read;
the classes with their own logic are in the inventory.

Tested: the two pure-JVM primitives of the **model download manager** (the brief's hint), both shared across
threads in the app and both documented as thread-safe:

- **`com.google.ai.edge.gallery.worker.ThroughputReferenceStore`** (`worker/DownloadSlowConnectionDetector.kt:185-243`):
  the best recent window rates of the downloads of the process, one instance for all `DownloadWorker`s
  (`DownloadWorker.kt:588`), the reference throughput of the relative-stall reconnect rule. KDoc, lines 182-183:
  "It is thread-safe, as downloads run in parallel. Times are in milliseconds from any fixed origin, the same for all
  callers." `record` and `bestBytesPerSecond` are `@Synchronized` over a plain `HashMap` and a plain
  `networkGeneration` (a newer generation clears the table, an older one is ignored, `isCurrent`, lines 236-242);
  `newConnectionId` is an `AtomicLong`.
- **`com.google.ai.edge.gallery.worker.NetworkGenerationTracker`** (`worker/DownloadNetworkMonitor.kt:40-95`): counts the
  changes of the default network. KDoc, lines 37-38: "It is thread-safe: the events come from the system's callback
  thread, and the generation is read by the downloads." The handlers are `@Synchronized` and update plain fields
  and the `@Volatile generation` (`generation++` at lines 66, 79, 91); the downloads read `generation` without the
  lock (`DownloadWorker.kt:530`). This volatile read outside the lock is the only shared access of the two classes
  that does not hold their monitor (apart from the store's `AtomicLong`).

Both files are copied unmodified into `kotlin-src/com/google/ai/edge/gallery/worker/`. Compile-only stubs, none of
which runs in the tests:
- `java-src/android/content/Context.java`, `android/net/ConnectivityManager.java` (with `NetworkCallback`),
  `android/net/Network.java`, `android/net/NetworkCapabilities.java` (constants as in AOSP) and
  `android/util/Log.java`, needed by `DefaultNetworkMonitor` in the same file as the tracker;
- `kotlin-src/stubs/HuggingFaceUrlsStub.kt` for `com.google.ai.edge.gallery.data.HuggingFaceUrls` (upstream
  `data/HuggingFaceUrl.kt` needs `androidx.core.net.toUri`); only `buildAuthorizationHeaderValue` calls it, and no
  test does.

Not tested (see the inventory): the per-download detectors (`RelativeStallDetector`, `RelativeStallFileState`,
`SlowConnectionDetector`), single-download by contract ("It is used by one download at a time, so it isn't
thread-safe", `DownloadSlowConnectionDetector.kt:246-247`); every CAS state machine of the app
(`LitertlmInferenceMetricsTracker`, `MediaPipeDecisionLabRunner`, `MediaPipePhotoCheckRunner`, the
`AsrServiceProvider` registry), because each needs generated protobuf classes (the kit has no `protoc`) or a native
MediaPipe engine that cannot be built on the JVM; and the view-model helpers, which are main-thread confined.
There is no vendored copy of a library tested in earlier runs.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.google.ai.edge.gallery.worker.ThroughputReferenceStore` | cache (reference throughputs shared by the downloads) | `@Synchronized` methods over a plain `HashMap` and a plain generation field; `AtomicLong` connection ids | `tests/ThroughputReferenceStoreTest.kt` |
| `com.google.ai.edge.gallery.worker.NetworkGenerationTracker` | counter (network generation) | `@Synchronized` event handlers; `@Volatile generation` read without the lock | `tests/NetworkGenerationTrackerTest.kt` |
| `com.google.ai.edge.gallery.worker.DefaultNetworkMonitor` | lazy init (start once) | `AtomicBoolean` CAS, reset on failure (`DownloadNetworkMonitor.kt:115, 127, 134`) | no: one CAS around an Android `ConnectivityManager` registration |
| `com.google.ai.edge.gallery.worker.RelativeStallDetector`, `RelativeStallFileState`, `SlowConnectionDetector` | other (per-connection stall detection) | plain fields, `ArrayDeque` samples | no: one download at a time by contract (lines 246-247); their shared collaborators are the two tested classes |
| `com.google.ai.edge.gallery.worker.DownloadWorker` (companion) | registry (process-wide policies) | `@Volatile var` references (`DownloadWorker.kt:579-591`), replaced only by tests | no: volatile references only; the files of one download are fetched in sequence (line 187) |
| `com.google.ai.edge.gallery.data.DefaultDownloadRepository` | registry (observed downloads) | `ConcurrentHashMap`s and key sets, `@Volatile` fields of `ObservedDownload` (`DownloadRepository.kt:165-209`) | no: built on WorkManager (`WorkManager.getInstance(context)`, line 147) and LiveData observers |
| `com.google.ai.edge.gallery.data.ModelDownloadInfo.updateDiscoveredSize` | lazy init (set once) | `AtomicLong` CAS 0 → size (`ModelDownloadInfo.kt:134, 149-152`) | no: a single CAS |
| `com.google.ai.edge.gallery.common.metrics.LitertlmInferenceMetricsTracker` | state machine (inference turn) | CAS on `AtomicReference<TurnState>` (line 95; CASes at 139, 185, 489), `AtomicInteger` token count | no: needs the generated classes of `inference_metrics.proto`/`settings.proto` (no `protoc` in the kit) and LiteRT-LM; disabled in the app (`enableInferenceMetrics = false`, `MetricsTracker.kt:154`); see Notes |
| `com.google.ai.edge.gallery.common.metrics.LitertlmMetricsTracker`, `MemoryMonitor`, `PeriodicSampler` | counter (statistics), scheduler | `@Synchronized`, `@Volatile`, `AtomicReference.updateAndGet` (`MemoryMonitor.kt:74`), coroutine sampling loop (`PeriodicSensorMonitor.kt:63-115`) | no: generated protobuf classes, coroutine timers; statistics; unreachable while metrics are disabled |
| `com.google.ai.edge.gallery.customtasks.decisionlab.MediaPipeDecisionLabRunner` (twin: `customtasks.photocheck.MediaPipePhotoCheckRunner`, `PhotoCheckRunner.kt:577-584`) | state machine (deferred close of a native engine) | coroutine `Mutex` + `AtomicInteger` IDLE/ACTIVE/CLOSE_PENDING/CLOSED CAS (`DecisionLabRunner.kt:90, 95-109, 146`) | no: private constructor over MediaPipe's native `DecisionMaker`, built only by `create()` with an Android `Context` and the native library; read: correct (an engine is closed once, never during an evaluation) |
| `com.google.ai.edge.gallery.services.asr.AsrServiceProvider` | registry (lazily created engines) | copy-on-write `Map` in an `AtomicReference`, CAS (`AsrServiceProvider.kt:78-93, 214, 234`), coroutine `Mutex` | no: the constructor takes the concrete `AsrSettingsRepository` (DataStore + generated `AsrSettingsProto`) |
| `com.google.ai.edge.gallery.services.asr.SpeechProcessorAsrService` (+ `PrepareAttempt`, `RecordingSession`, `SpeechProcessorAsrHelper.kt:41-58`) | future (shared in-flight prepare with a waiter count) | `AtomicReference<EngineState>` CAS, `AtomicInteger waiters`, `@Volatile` flags | no: MediaPipe audio transcriber, coroutines launched on the engine's scope |
| `com.google.ai.edge.gallery.services.tts.MediaPipeTtsEngine` | lifecycle (one loaded model) | coroutine `Mutex`, `synchronized(stateLock)` job sets (line 189), `@Volatile prepared`, an `Unconfined` teardown scope (line 198) | no: MediaPipe `TextToSpeech`, coroutines launched from plain code |
| `com.google.ai.edge.gallery.services.tts.MlKitTtsEngine` | lazy init | `@Volatile` double-checked locking in `acquireSynthesizer` (lines 131, 169-182), `ConcurrentHashMap`s, `Mutex`es | no: ML Kit; the DCL publishes through a volatile field (correct by construction) |
| `com.google.ai.edge.gallery.services.tts.PlatformTtsEngine` | lifecycle | `synchronized` bind handshake, `ConcurrentHashMap` callbacks (lines 291-293), `Mutex`es | no: `android.speech.tts.TextToSpeech` |
| `com.google.ai.edge.gallery.tools.SensitiveDataGuard` | other (consent gate) | coroutine `Mutex` around every decision (line 55), `ConcurrentHashMap` sets, `AtomicBoolean` ("Thread-safe.", line 38) | no: every decision runs inside the one `Mutex`, so there is nothing to interleave; suspend round trip over a `SendChannel` |
| `com.google.ai.edge.gallery.agent.DefaultAgentRuntimeExecutor` | state machine (agent session) | `AtomicReference<ActiveSession>`, `synchronized` tool-attach and stream locks ("This implementation is thread-safe", line 51) | no: LiteRT-LM `Contents`, Android `Context`, model runtime helpers, `callbackFlow` |
| `com.google.ai.edge.gallery.agent.sessions.DefaultLlmSessionManager` (and `SummarizationContextCompactor`) | lock registry (per-session mutex) | `ConcurrentHashMap<String, Mutex>.getOrPut` (`DefaultLlmSessionManager.kt:86-90`), removed by `deleteSession` (229) and `clearAllSessions` (251) | no: Android `Context`, DataStore repository, LiteRT-LM; see Notes |
| `com.google.ai.edge.gallery.skills.ConversationSkillsProvider` | other (session snapshot with rollback) | `synchronized(stateLock)` + `MutableStateFlow`, retry loop (lines 38, 71-116) | no: needs the generated proto `Skill`; the critical section re-reads the snapshot under the lock |
| `com.google.ai.edge.gallery.customtasks.xrlanguageteacher.viewmodels.XrLanguageTeacherHudController` | flags (greeting latch) | two `AtomicBoolean`s, check-then-act (lines 25-89) | no: main-thread confined (callers run in `viewModelScope` or Compose `LaunchedEffect`) |
| `…xrlanguageteacher.viewmodels.XrLanguageTeacherTeacherModelSuspension` | state machine (release/reload) | `@Volatile` flags + coroutine `Mutex` + `scope.launch` (lines 57-110) | no: main-thread confined (`viewModelScope`) |
| `…xrlanguageteacher.models.XrLanguageTeacherOrderedWriter` | work queue (ordered writes) | `Channel(UNLIMITED)` drained by one coroutine (lines 50-128) | no: the ordering is kotlinx.coroutines' `Channel`; coroutines launched from plain code break `sc`/`jmm` replay (known gap) |
| `…xrlanguageteacher.models.PresynthesizedFillerCache`, `PresynthesizedGamePromptsCache` | cache | one `@Volatile` entry / `AtomicReference.updateAndGet` (`XrLanguageTeacherThinkingFillers.kt:98-167`) | no: one atomic reference each, linearizable by construction |
| `…xrlanguageteacher.models.XrLanguageTeacherVocabImageCache` | cache (LRU) | `synchronized(lock)` around `android.util.LruCache` + `IdentityHashMap` (lines 54-95) | no: Android `LruCache`/`Bitmap`; static object |
| `…xrlanguageteacher.services.PreparedTtsKeys` | cache | `ConcurrentHashMap.newKeySet()` (lines 30-56) | no: delegates to `ConcurrentHashMap`; used from the view model |
| `com.google.ai.edge.gallery.huggingface.DeviceMemoryCache` | lazy init | `@Volatile` double-checked locking (`HfModelUtils.kt:73-99`) | no: static, `ActivityManager`; correct by construction |
| `com.google.ai.edge.gallery.services.tts.TtsModelRegistry`, `services.asr.AsrModelRegistry` | registry | `synchronized(lock)` over a list (static objects) | no: static state; a lock-guarded field |
| `…agentchat.AgentChatSamplingParamsManager`, `…xrlanguageteacher.models.XrLanguageTeacherSamplingParamsManager` | registry | `ConcurrentHashMap`s + `@Synchronized` top-level functions (static monitor; `AgentChatSamplingParamsManager.kt:107, 144`) | no: static objects over `Model.configValues` |
| `ModelManagerViewModel`, `XrLanguageTeacherViewModel`, `PhotoCheckViewModel`, `LlmChatViewModel`, … | other | `AndroidViewModel` state with atomics, `ConcurrentHashMap`s and `Mutex`es | no: view models (Android runtime) |

## Results
Random scenarios: 8 × 1000 invocations, 2 threads × 2 operations (3 for the tracker), 1 before, 1 after, plus one
custom scenario each (in the logs as "Scenario 1"). `hunt-run-class` ran `jmm` first; it passed, so `sc` was not run.
`classic` was run explicitly afterwards (`hunt-run … classic`) as the mature reference.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ThroughputReferenceStoreTest | com.google.ai.edge.gallery.worker.ThroughputReferenceStore | newConnectionId, record(conn 1-2, rate 0/100/200, now 0/10/20 ms, gen 0-1), best(excluded, now, gen); TTL 15 ms | PASS (8722 invocations, 64.8 s) | not run | PASS (9 scenarios, 41 executions, all 9 exhausted, 61.6 s) | NO-FINDING |
| NetworkGenerationTrackerTest | com.google.ai.edge.gallery.worker.NetworkGenerationTracker | onAvailable(2-3), onLost, onCapabilitiesChanged(net, Wi-Fi/cellular, metered), generation | PASS (9000 invocations, 18.2 s) | not run | PASS (9 scenarios, 129 executions, all 9 exhausted, 22.2 s) | NO-FINDING |

The `jmm` execution counts are small but complete: every shared access of both classes is inside their monitor or
is an atomic/volatile access, so the event-structure checker only enumerates the orders of the critical sections
(at most C(4,2) = 6 for two threads with two synchronized operations each; the fewest, 3, is the scenario
`record, newConnectionId ‖ best, best`, whose id counter does not conflict with the lock). No log contains
`VerifyError` or `Failed to retransform`.

## Findings
None.

Reading the code agrees. Both classes take their monitor for every read and write of their plain state, so their
operations are atomic; `newConnectionId` is an `AtomicLong` increment. The tracker's unlocked reader reads only the
`@Volatile generation`, which every handler writes inside the monitor (a single writer at a time), so no relaxed
read exists in either class (`GUIDE.md` §3a, item 4). The composition in `RelativeStallDetector.onBytesRead` reads
the generation once (line 371) and passes that value to the store, which ignores a caller on an older generation and
clears the table for a newer one; a rate measured on the old network therefore never becomes the reference of a
connection on the new network.

## Tool gaps and limitations met
None in the tested code. The limitation that shaped the scope: the app's CAS state machines and settings
repositories depend on classes generated from `Android/src/app/src/main/proto/*.proto` at build time, and the kit
has no `protoc`; hand-writing the generated message classes and their Kotlin DSL would replace code the tested
classes run, so they were left out rather than stubbed.

## Notes
- **Calls (6):** (1) `hunt-javac`; (2) `hunt-compile`; (3) `hunt-run-class ThroughputReferenceStoreTest 120`;
  (4) `hunt-run-class NetworkGenerationTrackerTest 120`; (5) `hunt-run … ThroughputReferenceStoreTest classic 120`;
  (6) `hunt-run … NetworkGenerationTrackerTest classic 120`. No `hunt-fetch` (no dependencies).
- `upstream/` (sparse clone of the pinned commit) was deleted after use; `upstream-files.txt` lists its 585 source files.
- Observations from reading, outside the tested scope. **Not candidates and not run**:
  - `LitertlmInferenceMetricsTracker.endTurn` (lines 472-491) returns `null` and leaves the turn active when the
    first token's `onNewToken` (lines 167-190) moves the state from `Prefilling` to `Decoding` between `endTurn`'s
    `get` (473) and its CAS (489); the next `startTurn` then refuses ("previous turn is still in progress",
    lines 117-120) until the session is reset. `LitertlmMetricsTracker.onNewToken` (`MetricsTracker.kt:321-327`) is
    not synchronized, unlike `endTurnInternal` (422-446). Not a candidate: the whole tracker is disabled
    (`MetricsTracker.create` always returns `NoOpMetricsTracker`, line 154), and in the app `onNewToken`, `endTurn`
    and the usual `cancelTurn` all run in the LiteRT-LM callbacks of one engine thread (`LlmChatModelHelper.kt:611,
    622, 637`); the cross-thread calls (`:474`, `:663`) happen only when `cancelProcess()` or `sendMessageAsync`
    throws.
  - `DefaultLlmSessionManager.deleteSession` removes the session's `Mutex` from `sessionMutexes` (line 229) without
    taking it, so an operation that is still running under the old mutex and a later `resetSession` of the same id,
    which creates a new mutex (line 90), would not exclude each other. It needs an operation on a session that is
    being deleted.
