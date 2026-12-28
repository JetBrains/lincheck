# librepods-org/librepods — github:librepods-org/librepods@89356c08cea3db0b6b54792d9329d09a87cc85fa (the Android app's JVM code)

JDK 17. LibrePods publishes no JVM artifact: the app is built from source, so the tested files are copied unmodified
from the pinned commit, which is also the head of `main` on 2026-12-12. They are `bluetooth/AACPManager.kt`,
`bluetooth/ATTManager.kt` (class `ATTManagerv2`), `bluetooth/BluetoothConnectionManager.kt`,
`data/ControlCommandRepository.kt`, and, because `AACPManager` needs them, `data/AirPods.kt` (the `Capability` enum)
and `data/CustomEq.kt`, all under `android/app/src/main/java/me/kavishdevar/librepods/`. They sit in `kotlin-src/`
and were compiled with `hunt-javac` together with the stubs listed under Notes. No Maven artifact was fetched: the files
need only kotlin-stdlib, which comes from the Lincheck classpath (2.2.0; LibrePods builds with Kotlin 2.3.21).
11 `hunt-*` calls were used: `hunt-javac`, three compiles, five `hunt-run-class` and two `hunt-run`.

## Scope
LibrePods is an Android app. Its JVM code is 108 Kotlin files in one module, `android/app` (`upstream-files.txt`);
the rest of the repository is native code, Linux and Rust clients (out of scope). Most files are Compose UI.
The survey grep of `GUIDE-RUN3.md` §2 matched 5 production files (`GestureDetector`, `ATTManager`, `AirPodsService`,
`GestureFeedback`, `KotlinModule`). A second grep looked for threads, executors, `Handler`, coroutines, flows,
`runBlocking`, `by lazy`, `@Synchronized` and singletons. It shows the app's two background readers: the AACP reader
coroutine in `AirPodsService.connectToSocket` and the ATT reader thread of `ATTManagerv2`. Everything they share with
the main thread lives in two classes that can be built without an Android runtime. Both were tested:

- `AACPManager`: the client of Apple's AACP protocol. It keeps the AirPods' current settings ("control commands") in
  a plain `ArrayList` and a plain `LinkedHashMap` of listener lists (AACPManager.kt:179-182). The reader coroutine on
  `Dispatchers.IO` calls `receivePacket` for every packet (AirPodsService.kt:2744, 2792). The main thread changes
  settings, registers listeners and reads values through `ControlCommandRepository` (AirPodsViewModel.kt:373, 402,
  468). Nothing locks the collections. Tested with the real `receivePacket`, `sendControlCommand`,
  `registerControlCommandListener` and `ControlCommandRepository`, and a connected fake socket that discards writes.
- `ATTManagerv2`: the client of the AirPods' ATT server (hearing aid, transparency, loud sound reduction). It writes
  requests under `synchronized(output)`, matches responses by opcode through one `LinkedBlockingQueue` per opcode in a
  `ConcurrentHashMap`, caches values in a plain `LinkedHashMap`, and runs a reader thread guarded by an
  `AtomicBoolean`. The thread takes its socket from the global plain field `BluetoothConnectionManager.attSocket`.
  Tested with its real reader thread over a fake L2CAP socket. Behind the socket sits a fake ATT server that answers
  each request in wire order (`tests/LibrePodsSupport.kt`). Three litmus tests: concurrent reads, concurrent writes,
  and the start order that `AirPodsService.connectToSocket` uses (AirPodsService.kt:2666, 2673).

Left out, with the reasons in the inventory: `AirPodsService` itself (an Android `Service`; its packet log and the
connection guard need `SharedPreferences` and Bluetooth sockets), `GestureDetector` and `GestureFeedback` (need the
service context, `SoundPool` and wall-clock heuristics), `MediaController`, `BLEManager`, `LogCollector`, the billing
providers and the view models (Android APIs). `HeadTracking` turned out to be confined to the reader coroutine
(its `reset()` is never called). The repository holds no vendored copy of a structure from the earlier runs (JCTools,
Agrona, Disruptor, CLHM).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `me.kavishdevar.librepods.bluetooth.AACPManager` (control-command state; `data.ControlCommandRepository` is its UI façade) | registry + listeners | plain `ArrayList` of statuses, plain `LinkedHashMap` of plain `ArrayList`s of listeners; written and iterated by the AACP reader coroutine and the main thread, no lock (AACPManager.kt:179-182, 210-229, 270-280, 1272-1280) | `tests/AACPManagerTest.kt`, `tests/FindingAACPReceiveSendTest.kt`, `tests/FindingAACPReceiveObserveTest.kt` |
| `me.kavishdevar.librepods.bluetooth.ATTManagerv2` (requests and responses) | other (request/response matcher) | `synchronized(output)` around each request write; one `LinkedBlockingQueue` per response opcode in a `ConcurrentHashMap`, filled by the reader thread, drained by a timed `poll` (ATTManager.kt:44, 93-99, 124-130, 176-177, 202-210) | `tests/ATTConcurrentReadsTest.kt` |
| `me.kavishdevar.librepods.bluetooth.ATTManagerv2` (`characteristicList`) | cache | plain public `LinkedHashMap`, written before the request is sent (lines 42, 106, 115) and read by `getCharacteristic` (81-86) | `tests/ATTConcurrentWritesTest.kt` |
| `me.kavishdevar.librepods.bluetooth.ATTManagerv2` (reader thread lifecycle) + `BluetoothConnectionManager` | state machine | `AtomicBoolean readerRunning`, plain `readerThread`; the thread reads the plain static field `BluetoothConnectionManager.attSocket` once at start (ATTManager.kt:46-71, 153-158; BluetoothConnectionManager.kt:27-30) | `tests/ATTReaderStartTest.kt` |
| `me.kavishdevar.librepods.services.AirPodsService` (`logPacket`, `inMemoryLogs`) | buffer | `synchronized(inMemoryLogs)` bounded `LinkedHashSet`, then a write-behind read-modify-write of a `SharedPreferences` string set in a new `Dispatchers.IO` coroutine (AirPodsService.kt:1600-1628) | no: private method of an Android `Service`; the write-behind needs `SharedPreferences` |
| `me.kavishdevar.librepods.services.AirPodsService` (`connectToSocket` guard and AACP reader loop) | other (connection guard) | check-then-act on the static `aacpSocket` (line 2636), `runBlocking` + `withTimeout` connect, reader coroutine on `Dispatchers.IO` (lines 2744-2825) | no: Android service and Bluetooth sockets; the state the loop shares is `AACPManager`'s, tested above |
| `me.kavishdevar.librepods.bluetooth.BluetoothConnectionManager` | registry | Kotlin `object` with two plain `var` socket fields, written on the service's threads and read by both readers and the UI | as part of `tests/ATTReaderStartTest.kt` |
| `me.kavishdevar.librepods.utils.GestureDetector` | state machine | plain `isRunning`/`detectionJob` flags, `Collections.synchronizedList` buffers, `CopyOnWriteArrayList` peak lists, a `Dispatchers.Default` polling coroutine (GestureDetector.kt:60-142) | no: its constructor needs the running service's context and `GestureFeedback` (`SoundPool`); detection is a wall-clock heuristic with no exact contract |
| `me.kavishdevar.librepods.utils.GestureFeedback` | other | `AtomicBoolean soundsLoaded` + plain timing fields (GestureFeedback.kt:37-67) | no: Android `SoundPool`/`AudioManager` |
| `me.kavishdevar.librepods.utils.HeadTracking` | other (calibration) | Kotlin `object`: plain sample list and flags (HeadOrientation.kt:28-100) | no: only the AACP reader calls `processPacket` (AirPodsService.kt:1078); `reset()` has no caller, so the state is confined to one thread |
| `me.kavishdevar.librepods.utils.MediaController` | state machine | Kotlin `object`: plain flags (`iPausedTheMedia`, `pausedWhileTakingOver`, …) changed from `AudioPlaybackCallback` and the service; `Handler(mainLooper)` | no: Android `AudioManager`, `SharedPreferences` |
| `me.kavishdevar.librepods.bluetooth.BLEManager` | registry | plain maps and sets updated from `ScanCallback` and a main-looper cleanup `Runnable` (BLEManager.kt:77-118) | no: Android BLE scanner; callbacks and cleanup run on the main looper |
| `me.kavishdevar.librepods.utils.LogCollector` | other | plain `isCollecting`, `logProcess` around a `logcat`/root process | no: needs a root shell and `logcat` |
| `me.kavishdevar.librepods.presentation.viewmodel.AirPodsViewModel` | other | `MutableStateFlow` updates; one `viewModelScope.launch(Dispatchers.IO)` per ATT write (lines 643-663) | no: AndroidX `ViewModel`; the ATT and AACP calls it makes are covered by the tests above |
| `me.kavishdevar.librepods.billing.PlayBillingProvider` / `FOSSBillingProvider` / `BillingManager` | other | `MutableStateFlow`, Play Billing callbacks, coroutine scope | no: Google Play Billing / Android |
| `me.kavishdevar.librepods.utils.XposedServiceHolder`, `XposedState` | other | Kotlin `object`s with plain fields set at start-up | no: trivial holders |
| `me.kavishdevar.librepods.utils.KotlinModule` (Xposed hooks) | other | hook callbacks inside `com.android.bluetooth`, `Handler(mainLooper)` | no: runs in another process under Xposed |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` only if `jmm` fails, then `classic` only if `sc`
fails as well. Operation tests: 2 threads, custom scenarios with a post part. `AACPManagerTest` also runs 6 random
scenarios (2 × 2 operations, 1 before, 1 after) at 1000 invocations each. The finding tests run 5000 invocations.
Litmus tests: up to 2000 executions (`sc`/`jmm`, stopping at the first wrong outcome) and 1000 invocations
(`classic`). For the last two finding tests only `classic` was run (`hunt-run`), to save the shared CPU:
the same operations had already timed out (AACP) or hung (ATT) under `sc`/`jmm`.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| AACPManagerTest | me.kavishdevar.librepods.bluetooth.AACPManager (through data.ControlCommandRepository) | receive(v) [reader] ‖ send(v), observe(), mode() [ui] | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F1) |
| FindingAACPReceiveSendTest | me.kavishdevar.librepods.bluetooth.AACPManager | receive(3) ‖ send(4); post mode() | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F1) |
| FindingAACPReceiveObserveTest | me.kavishdevar.librepods.bluetooth.AACPManager | init observe(); receive(3) ‖ observe(); post mode() | FAIL | not run | not run | BUG-SC (F1) |
| ATTConcurrentReadsTest | me.kavishdevar.librepods.bluetooth.ATTManagerv2 | litmus: readCharacteristic(TRANSPARENCY) ‖ readCharacteristic(HEARING_AID), real reader thread, fake AirPods | FAIL | FAIL (hung, G2) | FAIL (hung, G2) | BUG-SC (F2) from `classic`; the `sc`/`jmm` failures are TOOL-GAP (G2) |
| ATTConcurrentWritesTest | me.kavishdevar.librepods.bluetooth.ATTManagerv2 | litmus: writeCharacteristic(TRANSPARENCY, 02) ‖ writeCharacteristic(TRANSPARENCY, 03) | FAIL | not run | not run | BUG-SC (F3) |
| ATTReaderStartTest | me.kavishdevar.librepods.bluetooth.ATTManagerv2 + BluetoothConnectionManager | litmus: attSocket = null; startReader(); attSocket = socket (AirPodsService order) | FAIL | FAIL | FAIL | BUG-SC (F4) |
| ToolGapTimedPollTest | probe, no library code: `LinkedBlockingQueue.poll(timeout)` satisfied by another thread | litmus | not run | not run | PASS (exhaustive, 5 executions) | NO-FINDING (probe for G2) |

## Findings

### F1. `AACPManager`: a setting reported by the AirPods while the user changes one throws `ConcurrentModificationException` — BUG-SC
- Tests: `tests/FindingAACPReceiveSendTest.kt` (main-thread side) and `tests/FindingAACPReceiveObserveTest.kt` (reader
  side). Logs: `out/logs/FindingAACPReceiveSendTest.classic.log`, `out/logs/FindingAACPReceiveObserveTest.classic.log`,
  first seen in `out/logs/AACPManagerTest.classic.log`. Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (`FindingAACPReceiveSendTest`, classic; the status list holds `EAR_DETECTION_CONFIG = 01`):

  | Thread 1 (reader) | Thread 2 (main) |
  |---|---|
  | receive(3): void | send(4): ConcurrentModificationException |
  | *after:* mode(): 3 | |

  `FindingAACPReceiveObserveTest` (classic): `init: observe()`; `receive(3): ConcurrentModificationException` ‖
  `observe(): void`; `after: mode(): null`. No sequential order throws.
- Explanation: `setControlCommandStatusValue` (AACPManager.kt:214-229) walks the status list with `find` (line 211,
  called at 217) and the setting's listener list with `forEach` (221-223), and appends with `add` (224). Both
  collections are plain (`mutableListOf()`, `mutableMapOf()`, lines 179-182). The reader runs it from `receivePacket`
  (line 431); the main thread runs it from `sendControlCommand` (line 311) and appends listeners in
  `registerControlCommandListener` (line 273). In the first trace the main thread's `find` iterator is created on
  `[EAR]`. The reader's whole `receive(3)` then appends `LISTENING_MODE=03`, and the iterator's first `next()` sees the
  modification count change and throws. In the second trace the reader's `forEach` over `[listener A]` returns A. The
  main thread's `observe()` then appends B, and the reader's next step throws. No access mode is involved: these are
  interleavings of plain collection code. Consequences: on the main thread the exception is not caught (line 311 is
  outside `sendPacket`'s `try`, lines 1141-1175), so it reaches the tapped switch's handler (e.g.
  AccessibilitySettingsScreen.kt:252) and crashes the app. In the reader, the read loop's `catch`
  (AirPodsService.kt:2807-2815) broadcasts `AIRPODS_DISCONNECTED`, clears the AACP state and ends the loop, and the
  receiver nulls the socket fields (lines 694-702) although the AirPods are still connected.
- Contract: no documentation on thread safety (the class KDoc, AACPManager.kt:30-34, only describes the protocol).
  The evident contract: the class is shared by design between the AACP reader coroutine and the UI, so a packet
  arriving while the user changes a setting must not throw. The author already guards one walk of the list with a
  `try` (lines 441-451).
- Hardware: not needed (plain interleaving).
- Upstream: known, not fixed. PR #453 (opened 2026-02-10, closed unmerged 2026-09-12) lists "Thread safety fixes:
  Convert AACP collections to CopyOnWriteArrayList/ConcurrentHashMap to prevent ConcurrentModificationException".
  `main` (= the pinned commit) still has plain collections.
- Confidence: high that the interleaving is real; it is the textbook `ArrayList` misuse, and the upstream PR names
  the exception. Medium for frequency: the race window is a list walk, but the AirPods send control commands exactly
  when settings change (e.g. echoes of a listening-mode change, or ownership changes in multipoint).

### F2. `ATTManagerv2`: two concurrent reads of different settings can get each other's values — BUG-SC
- Test: `tests/ATTConcurrentReadsTest.kt`, log: `out/logs/ATTConcurrentReadsTest.classic.log`. Write-up:
  `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (litmus; the fake AirPods hold TRANSPARENCY = 11, HEARING_AID = 22 and answer in wire order):

  | Main thread | Thread 2 |
  |---|---|
  | readCharacteristic(TRANSPARENCY): 22 | readCharacteristic(HEARING_AID): 11 |

  Expected `TRANSPARENCY=11 HEARING_AID=22`; observed `TRANSPARENCY=22 HEARING_AID=11`.
- Explanation: a read writes its request under `synchronized(output)` (ATTManager.kt:93-96) and then takes the next
  element of the queue for opcode `0x0B` (`waitForResponse`, lines 99, 202-210). The reader thread puts every
  response into the queue of its opcode (176-177). ATT read responses carry no handle, and nothing ties a response to
  its request. In the trace the main thread writes `0A 18 00` and waits. The reader queues `0B 11`. Thread 2 writes
  `0A 2A 00`, polls first and takes `0B 11`. The main thread then gets `0B 22`. Both wrong values are also cached
  (line 106). On a JVM the same overtaking happens when thread 2's `poll` takes the queue's non-fair lock before the
  woken main thread does. The class serialises only the writes: the output lock shows it expects concurrent callers.
  Not tested: after a 2 s timeout, a late response answers the next request in the same way.
- Contract: none documented. The evident contract of `readCharacteristic(handle)`: it returns that characteristic's
  value. The ATT protocol lets a client have one request outstanding per bearer, and the class does not enforce that.
- Hardware: not needed (plain interleaving).
- Upstream: not found for the Android client. The Rust client has the same matching flaw for stale responses, with an
  open PR #929 ("drop stale ATT responses before each request").
- Confidence: high for the class. Low for the app today: its reads are sequential (`AirPodsViewModel.loadATT` reads
  three characteristics on one thread; the reads in `connectToSocket` return at once, see F4). Two reads overlap only
  if two callers read at the same time.

### F3. `ATTManagerv2`: two overlapping writes of one setting leave the cache and the AirPods with different values — BUG-SC
- Test: `tests/ATTConcurrentWritesTest.kt`, log: `out/logs/ATTConcurrentWritesTest.classic.log`. Write-up:
  `explanations/F3.md`, `stories/F3.json`.
- Scenario and results (litmus; cache and AirPods hold 01):

  | Main thread | Thread 2 |
  |---|---|
  | writeCharacteristic(TRANSPARENCY, 02): void | writeCharacteristic(TRANSPARENCY, 03): void |

  Afterwards `cache=03 device=02`. Any order of the two whole writes leaves both at 02 or both at 03.
- Explanation: `writeCharacteristic(handle, data)` stores the value in the cache (ATTManager.kt:115) and only then
  sends it (lines 116, 124-127); no lock covers both steps. In the trace the main thread stores 02. Thread 2 stores 03
  and sends 03. The main thread then sends 02. `getCharacteristic` answers from the cache whenever it holds a value
  (lines 81-86), and `AirPodsViewModel.loadATT` fills the settings screens from it (lines 665-679). The app starts a
  new `Dispatchers.IO` coroutine for every write (AirPodsViewModel.kt:643-663). The loud-sound-reduction switch writes
  on every tap without a delay (HearingProtectionScreen.kt:91-95, AirPodsSettingsScreen.kt:479-483). The transparency
  and hearing-aid screens debounce by 100 ms first (Transparency.kt:144-147, HearingAid.kt:146-148).
- Contract: none documented. The evident contract of a write-through cache: after the writes finish, it holds what
  the device holds.
- Hardware: not needed (plain interleaving).
- Upstream: not found.
- Confidence: high for the class. Low-to-medium for the app: two writes must overlap inside the few statements
  between line 115 and line 124. Even without the cache, the per-write coroutines do not keep the order of the taps.

### F4. `ATTManagerv2`: the ATT reader thread can start before `AirPodsService` publishes the socket, and then stops for good — BUG-SC
- Test: `tests/ATTReaderStartTest.kt`, logs: `out/logs/ATTReaderStartTest.{classic,sc,jmm}.log`. Write-up:
  `explanations/F4.md`, `stories/F4.json`.
- Scenario and results (litmus, the order of AirPodsService.kt:2666 and 2673 copied into the test):

  | Main thread | Reader thread (started by `startReader`) |
  |---|---|
  | attSocket = null; startReader() | |
  | | runReaderLoop: attSocket → null, stops |
  | attSocket = socket | |

  Outcome `reader stopped before the socket was published` (expected `reader served the socket`). Found under all
  three checkers: `classic`, `sc` and `jmm`. In both graphs the reader's read of `attSocket` has `rf: T0:4`, the main
  thread's `null` write.
- Explanation: the reader thread reads the plain static field `BluetoothConnectionManager.attSocket` once, as its first
  step (ATTManager.kt:154), and returns when it finds `null` (155-157; the `finally` at line 60 clears the flag).
  `AirPodsService.connectToSocket` starts the reader (AirPodsService.kt:2666) before it stores the socket (2673). The
  field is `null` before the first connection and after every disconnect (lines 701, 2882). `Thread.start` orders the
  service's earlier writes before the thread, not its later ones. Nothing restarts the reader. Afterwards every ATT
  request is sent, but no response is read: `readCharacteristic`/`writeCharacteristic` wait 2 s (line 205) and fail.
  Notifications (line 179) are lost. The three reads at AirPodsService.kt:2667-2669 run before line 2673 and return
  `null` at once (ATTManager.kt:89).
- Contract: none documented. The evident intent: the reader started for a connection reads that connection's socket.
- Hardware: not needed (plain interleaving). How often it hits depends on how soon the new thread runs compared
  with the service thread's next few statements (a log call and three reads that return at once).
- Upstream: known, not fixed. PR #787 (opened 2026-09-20, closed unmerged 2026-12-02, base `main`): "Publish the ATT
  socket before starting its reader".
- Confidence: high that the race is real (all three checkers, the code path is short). Its effect is limited to
  users who enable the `vendor_id_hook` (Xposed) setting, the only case in which the ATT socket is opened
  (AirPodsService.kt:2655).

## Tool gaps and limitations met
- **G1 — enum keys put into a `HashMap` in the test constructor are not found inside the run** (all checkers; seen in
  `out/logs/AACPManagerTest.classic.log` and `FindingAACPReceiveSendTest.classic.log`). This is the family that
  easyexcel's G1 found (`repos/easyexcel/tests/ToolGapPreexistingKeyHashTest.kt`). In analysed code `hashCode()` of an
  object without its own `hashCode()` becomes 0 (`Injections.hashCodeDeterministic`), so an enum constant created
  before the run hashes differently inside the run. The test constructor's `registerControlCommandListener` stored
  `LISTENING_MODE` under its real identity hash. Inside the run, `get(LISTENING_MODE)` misses: the trace shows a map of
  size 1 receiving a second `LISTENING_MODE` entry under hash 0. Effect: a silent change of the initial state, not a
  false failure. Here it hid the constructor's listener. `FindingAACPReceiveObserveTest` registers its first listener
  in the scenario's initial part instead. The `ArrayList`-based status list, where F1's main-thread side happens, does
  not depend on hashing. No new reproducer (budget; easyexcel's reproduces the root cause).
- **G2 — the experimental checker cannot explore the app's packet handling** (`sc`/`jmm`). `AACPManagerTest` and
  `FindingAACPReceiveSendTest` reach the 120 s limit on their first scenario (no failure reported). Every
  `receivePacket` and `sendPacket` builds log strings with `String.format`, `HexFormat` and `joinToString`.
  `ATTConcurrentReadsTest` is reported as "Concurrent test has hung" after one execution of about 11,000 events, with
  no thread dump (`out/logs/ATTConcurrentReadsTest.{sc,jmm}.log`). The probe `ToolGapTimedPollTest` shows that the
  request's timed `LinkedBlockingQueue.poll` alone is handled (`jmm` exhaustive, 5 executions, outcomes `got=7` and
  `got=null` for the modelled timeout). So the hang is the size of the execution, the family of L26 (partly fixed).
  Effect: hang / timeout. `classic` handles all of these tests.
- Not a gap but visible in the traces: the classic checker's await-loop heuristic (mall's `ToolGapAwaitLoopTest`)
  forces a switch inside `ControlCommandIdentifiers.fromByte`'s 12-step `entries.find` loop ("active lock detected").
  It did not keep the checker from the failures.

## Notes
- Stubs, none of them in the tested files, which are unmodified. In `java-src/`:
  - `android.util.Log`: does nothing.
  - `android.bluetooth.BluetoothSocket`: a connected socket over the streams the test passes. `close()` only marks it
    closed. The tests depend on this stub: `FakeAttDevice` (`tests/LibrePodsSupport.kt`) plays the AirPods' ATT server
    behind it. One packet per `read`, answers produced inside the phone's `write`, which runs under ATTManagerv2's
    output lock. For `AACPManager` it is a connected socket that discards writes.
  - `android.bluetooth.BluetoothAdapter`, `BluetoothDevice`, `android.os.ParcelUuid`: empty classes that
    `createBluetoothSocket` (BluetoothConnectionManager.kt:32-76) mentions. Never executed.
  - `me.kavishdevar.librepods.R`: the generated resource ids that `data/AirPods.kt` names. Values are arbitrary.
- `readerOf()` in `tests/LibrePodsSupport.kt` reads ATTManagerv2's private `readerThread` by reflection, only to join
  the reader thread at the end of a litmus run. `ATTConcurrentWritesTest` puts the starting value 01 straight into
  the public `characteristicList`, the state `writeCharacteristic(TRANSPARENCY, 01)` leaves at line 115, to save a
  round trip.
- `ATTReaderStartTest` copies two lines of `AirPodsService.connectToSocket` (2666 and 2673) because the Android
  service cannot be built. The race itself is between those lines and ATTManager.kt:154.
- The whole ATT path (F2-F4) is active only with the `vendor_id_hook` setting. The settings screens show its
  controls only then (`state.vendorIdHook`, e.g. HearingProtectionScreen.kt:85).
- A sequential bug seen while reading, not a concurrency finding and not counted: `setControlCommandStatusValue`
  removes the old entry only when the new value is *equal* (AACPManager.kt:218-220). So after a change,
  `getControlCommandStatus` and `ControlCommandRepository.getValue` (first match) return the old value, while
  `ControlCommandRepository.getMap` (`associate`, last match) returns the new one. Known upstream: PR #949 (closed
  unmerged) describes it.
- `upstream/` (the sparse clone) was deleted at the end; `upstream-files.txt` lists the JVM files of the commit.
