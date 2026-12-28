# librepods — verification of the third run

Repository: librepods-org/librepods (`kavishdevar/librepods` redirects there), commit `89356c08`.
That commit is the head of `main` (checked with `gh api -X GET repos/librepods-org/librepods/commits/main`)
and the target of the latest stable release v1.0.4 (2026-10-16).
The prerelease `rewrite-v2.0.0-alpha.4` (branch `android/rewrite`) is a different code base:
its `AACPManager` has no status list or listener lists, and its `ATTManager` is a stub (`return null`).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `AACPManager` CME when a setting arrives while the user changes one or a screen registers a listener (BUG-SC) | REAL-BUG (BUG-SC, high) | source lines; both classic traces re-run (FAIL, FAIL); threads in the app (Dispatchers.IO reader vs main thread); PR #453 and its closing |
| F2 `ATTManagerv2` two concurrent reads get each other's values (BUG-SC) | WRONG-TEST | source lines; classic re-run (FAIL, the swap is real at the class level); every caller of `readCharacteristic`/`getCharacteristic` in the app: none runs concurrently with another read |
| F3 `ATTManagerv2` two overlapping writes leave cache and AirPods different (BUG-SC) | REAL-BUG (BUG-SC, medium) | source lines; classic re-run (FAIL, `cache=03 device=02`); the app's concurrent writers (one `Dispatchers.IO` coroutine per change); the opt-in setting that enables ATT |
| F4 `ATTManagerv2` reader started before `AirPodsService` publishes the socket (BUG-SC) | REAL-BUG (BUG-SC, high) | source lines of `ATTManager.kt` and `AirPodsService.kt`; classic re-run (FAIL); agent's sc/jmm graphs; PR #787 and its closing |
| G1 enum keys put into a `HashMap` before the run are not found inside it | tool gap, genuine, `new` (same as easyexcel G1 / penpot G3) | traces (`HashMap.hash(LISTENING_MODE): 0`); not reduced again (brief) |
| G2 sc/jmm time out or "hang" on the packet code | tool gap, genuine, L26 | logs: one execution of 10,946 events, no thread dump, 101 s; AACP tests TIMEOUT on the first scenario |

## Sources, stubs and setup

- The six copied files under `kotlin-src/` (`AACPManager.kt`, `ATTManager.kt`, `BluetoothConnectionManager.kt`,
  `ControlCommandRepository.kt`, `AirPods.kt`, `CustomEq.kt`) are byte-identical to
  `raw.githubusercontent.com/librepods-org/librepods/89356c08…/android/app/src/main/java/me/kavishdevar/librepods/…`
  (`cmp`, GET only). `ATTManager.kt` and `AACPManager.kt` are also identical at tag v1.0.4.
- The copies import only `android.util.Log` and `android.bluetooth.BluetoothSocket` at run time; no `Handler`,
  `Looper` or Android thread is used by them.
  `Log` is a no-op (the real one does no Java-level synchronisation the races could depend on).
  `BluetoothSocket` returns the streams the test passes; `AACPManager` reaches it only after the CME point
  (`sendPacket`, AACPManager.kt:1162-1167). `BluetoothAdapter`, `BluetoothDevice`, `ParcelUuid` and `R` are
  compile-only (`createBluetoothSocket`, drawable ids) and never run on the tested paths.
  The only behaviour is the test's `FakeAttDevice` (`tests/LibrePodsSupport.kt`), which plays the AirPods' ATT server:
  it answers inside the phone's `write` (under `synchronized(output)`, so in wire order) and returns one packet per
  `read`, as an L2CAP socket does.
- `ATTReaderStartTest` copies the order of `AirPodsService.connectToSocket` (lines 2666 and 2673), since the service
  cannot be built; I read those lines at the pinned commit (below).
- Upstream context was read from a sparse clone at `89356c08` in `upstream/` (deleted afterwards).

## F1. `AACPManager`: a control command reported by the AirPods while the main thread changes a setting or registers a listener throws `ConcurrentModificationException`

**Source.** `controlCommandStatusList` is `mutableListOf()` and `controlCommandListeners` is `mutableMapOf()` of
`mutableListOf()`s (AACPManager.kt:179-182). `setControlCommandStatusValue` (214-229) walks the status list with
`find` (`getControlCommandStatus`, 211, called at 217), walks the setting's listener list with `forEach` (221-223)
and appends with `add` (224). `receivePacket` calls it at 431; `sendControlCommand` at 311 (outside any `try`;
`sendPacket`'s `try` is 1141-1175); `registerControlCommandListener` appends a listener at 273.
No lock anywhere. The agent's explanation is right; one correction in the step list: in the first trace the reader
does not return before the main thread throws (it is still in `fromByte` at line 458), which does not change the run.

**Threads in the app.**
Reader side: the AACP read loop runs in `CoroutineScope(Dispatchers.IO).launch` (AirPodsService.kt:2744) and calls
`aacpManager.receivePacket(data)` for every packet (2792).
Main-thread side: `MainActivity.onServiceConnected` (MainActivity.kt:190-199) calls `AirPodsViewModel.init`
(AirPodsViewModel.kt:200-219), which runs `observeAACP` (424-459: `registerControlCommandListener` for 26
identifiers, `LISTENING_MODE` among them) and `loadCurrentStatus` (461-473: `getValue`'s `find` and `getMap`'s
`associate` over the status list). The settings switches call `setControlCommandValue` → `controlRepo.setValue`
(373) from Compose callbacks, e.g. AccessibilitySettingsScreen.kt:251-254. So both sides of both traces run on
different threads in the app.
Effect: on the main thread the exception propagates out of the tap handler (uncaught: app crash), and the new value is
neither stored nor sent (line 314 is not reached). In the reader, the loop's `catch` (AirPodsService.kt:2807-2815)
broadcasts `AIRPODS_DISCONNECTED`, clears the AACP state and ends the loop; the receiver nulls both socket fields
(694-702) without closing the socket. The observe trace also shows the reported value lost (`mode(): null`).

**Contract.** None written: the class KDoc (AACPManager.kt:30-34) says only "This class is responsible for handling
the L2CAP socket management, constructing and parsing packets for communication with AirPods."
Evident contract: the app shares one instance between the reader coroutine and the main thread (above), and the author
already guards one walk of the same list against concurrent change (`try { controlCommandStatusList.joinToString … }
catch (e: Exception)`, AACPManager.kt:441-451). A packet arriving while the user taps a switch must not crash the app
or drop the connection.

**Checker artefacts.** None of B1/B3: a plain interleaving, the exception comes from `ArrayList.Itr.checkForComodification`
(the JDK's own count check, `modCount ➜ 2` against an expected 1 in the trace). The objects are created per invocation;
the static `BluetoothConnectionManager.aacpSocket` is reset in every constructor. G1 hides the constructor's listener
from the run (the trace shows `controlCommandListeners.get(LISTENING_MODE): null`); this changes only the listener
part of the initial state: the status-list race does not hash, and the observe test registers its first listener in
the scenario's initial part. The classic await-loop heuristic forces extra switches in `fromByte`'s 12-step loop
(`switch (reason: active lock detected)`); that only adds interleavings.

**Evidence.** classic, re-run: `FindingAACPReceiveSendTest.classic` FAIL (`receive(3): void | send(4):
ConcurrentModificationException`, then `mode(): 3`); `FindingAACPReceiveObserveTest.classic` FAIL
(`receive(3): ConcurrentModificationException | observe(): void`, then `mode(): null`). sc/jmm time out (G2).

**Upstream.** Known, not fixed. PR #453 "fix(android): support non-rooted OnePlus 12 / OxygenOS 16" lists
"Thread safety fixes: Convert AACP collections to CopyOnWriteArrayList/ConcurrentHashMap to prevent
ConcurrentModificationException". It was closed unmerged on 2026-09-12 by its own author (teng-lin); the only
maintainer comment (kavishdevar, 2026-05-04) asks for a separate PR for the CI fix. Nothing says the behaviour is
intended. No issue reports the exception. `main` and v1.0.4 (= 89356c08) still have the plain collections.

**Severity.** high: a core operation throws (an uncaught crash on the main thread, or the end of the read loop with a
false disconnect) and the update is lost.

## F2. `ATTManagerv2`: two concurrent `readCharacteristic` calls can return each other's values

**Source.** Confirmed at the class level: a read writes `0A <handle> 00` under `synchronized(output)`
(ATTManager.kt:92-96) and then takes the next element of the one queue for opcode `0x0B` (`waitForResponse`, 99,
202-210); the reader thread queues every PDU by opcode (176-177); nothing ties a response to its request.
The classic trace is a genuine interleaving (thread 2's `poll` takes `0B 11`, the answer to the main thread's
request). Re-run: FAIL, `TRANSPARENCY=22 HEARING_AID=11`.

**Callers.** No two reads run at the same time in the app. `readCharacteristic` is called only by
`getCharacteristic` (ATTManager.kt:84) and by `AirPodsService.connectToSocket` (AirPodsService.kt:2667-2669);
`getCharacteristic` only by `AirPodsViewModel.loadATT` (AirPodsViewModel.kt:666, 670, 671: three sequential calls on
the main thread, from `init`, line 213). The reads in `connectToSocket` run before the socket is published (2673),
find `BluetoothConnectionManager.attSocket == null` and return at line 89 without sending. Every other ATT call is a
write (`setATTCharacteristicValue`, AirPodsViewModel.kt:656-662; `enableNotification`, 683-684), and writes wait in
the `0x13` queue, not in the read queue. A read overlapping another read would need two overlapping connection
attempts with a stale socket while the activity binds; I found no such path. Nothing documents the class as safe for
concurrent reads.

**Verdict.** WRONG-TEST: the test exercises a use that neither a comment nor the app makes. It becomes a real bug the
moment a second concurrent reader appears. Not tested and not counted: the sequential variant (a read that times out
after 2 s leaves its late response in the queue, and the next read, e.g. the next of `loadATT`'s three, takes it).

## F3. `ATTManagerv2`: two overlapping `writeCharacteristic` calls for one setting leave the cache with a value the AirPods do not hold

**Source.** `writeCharacteristic(handle, data)` stores the value in the plain `LinkedHashMap` cache
(ATTManager.kt:42, 115) and then calls the byte overload (116), which sends the PDU under `synchronized(output)`
(124-127) and waits for `0x13` (130, 205). No lock covers 115 and 124-127. `getCharacteristic` returns the cached value
whenever it is non-empty (81-86). Trace (my re-run): the main thread stores 02 and reads the socket field; thread 2
stores 03, sends `12 18 00 03`; the main thread sends `12 18 00 02`; the reader queues both `13` responses; thread 2
then the main thread take one each. Outcome `cache=03 device=02`. The story's response order was corrected to match.

**Callers and configuration.** Concurrent writers exist: every change starts its own
`viewModelScope.launch(Dispatchers.IO) { service.attManager.writeCharacteristic(handle, value) }`
(AirPodsViewModel.kt:656-662), and the loud-sound-reduction switches call it on every tap without a delay
(HearingProtectionScreen.kt:91-95, AccessibilitySettingsScreen.kt:264-268, AirPodsSettingsScreen.kt:479-483); two
quick taps give two coroutines on two pool threads. The cache is what the screens load (`loadATT`,
AirPodsViewModel.kt:665-679), and it is never corrected: `ATTManagerv2.disconnected()` (which clears it, line 142) is
never called by the app, so the wrong value survives reconnections until the next write or the service restarts.
The ATT path is opt-in: the ATT socket is opened only when the `vendor_id_hook` preference is on
(AirPodsService.kt:2655), the "Act as an Apple device (requires Xposed)" toggle (AppSettingsScreen.kt:369-383, shown
only with Xposed and the module's Bluetooth scope). It is a documented, supported configuration: README §"VendorID
Spoofing": "For android you can enable the `act as Apple device` setting in the app's settings (shown only when Xposed
is available and LibrePods module is enabled)", and §"Accessibility Settings and Hearing Aid": "Accessibility settings
like customizing transparency mode (…), and loud sound reduction can be configured."

**Contract.** None written. Evident: `getCharacteristic` serves the cache as the characteristic's value
(ATTManager.kt:81-86) and the app shows it; after two writes that both succeed, the cache must hold what the AirPods
hold, as it does for any serial order. (Sequentially a *failed* write also leaves the cache optimistic, line 115
before 120; the concurrent case breaks it with both writes succeeding.)

**Evidence.** classic re-run FAIL (`outcome cache=03 device=02`); sc/jmm not run (G2 would apply).
**Upstream.** Not found (searched issues and PRs for the ATT client; the experimental change "Transparency settings not changing /
enabling" is open but has no analysis).
**Severity.** medium: a status query (`getCharacteristic`, the value the settings screens load) is wrong until the next
write of that setting or a service restart. Which value the AirPods keep is decided by the view model's unordered
coroutines and would be possible even with an atomic `writeCharacteristic`, so I do not count it as a lost update of
this class.

## F4. `ATTManagerv2`: the ATT reader thread can read `BluetoothConnectionManager.attSocket` before `AirPodsService` publishes it and stop

**Source.** `startReader` (ATTManager.kt:51-65) starts the "ATT-Reader" thread; its first step, `runReaderLoop`, reads
the plain static field once (154; `BluetoothConnectionManager.kt:29`) and returns when it is `null` (155-157; the
`finally` at 60 clears `readerRunning` too). `AirPodsService.connectToSocket` runs in a `Dispatchers.IO` coroutine
(AirPodsService.kt:681-684, inside `runBlocking`, 2649) and calls `attManager.startReader()` (2666), then three
`readCharacteristic` calls (2667-2669, which return `null` at ATTManager.kt:89 because the field is still `null`),
then `BluetoothConnectionManager.aacpSocket = socket` (2672) and `attSocket = attSocket` (2673). The field is `null`
before the first connection and after every disconnect (701, 2882). `attManager` is created once per service (385)
and `startReader` has no other caller, so nothing restarts the reader on that connection.
Effect, corrected from the agent's text: writes still reach the AirPods (the request goes out on the published socket,
line 120) but each waits 2 s for a response nobody reads; reads return `null` after 2 s (99-102); notifications
(179) are lost. When the screen is opened during that connection, `AirPodsViewModel.init` runs `loadATT` on the main
thread (MainActivity.kt:190-199; AirPodsViewModel.kt:213, 665-671), whose three reads wait 2 s each when the cache is
empty (as on the service's first connection).

**Threads.** The service's connect thread (a `Dispatchers.IO` worker) writes the field after `Thread.start`; the
ATT-Reader thread reads it. `Thread.start` orders only the earlier writes before the new thread. Plain interleaving:
the reader runs first. The service thread's window is short (one `Log.d`, three reads that return at once, one field
write), so the run needs the new thread to be scheduled at once; the effect, when it happens, lasts the whole
connection.

**Contract.** None written; evident from `connectToSocket` itself, which starts the reader for the ATT socket it has
just connected (2663-2673). Opt-in path, as for F3 (`vendor_id_hook`, README §"VendorID Spoofing").

**Checker artefacts.** None: the static field is reset at the start of every litmus run (`INSTANCE.setAttSocket(null)`
in the trace) and the reader's read sees that write (`attSocket ➜ null`; sc graph `rf: T0:4`).

**Evidence.** classic re-run FAIL (`outcome reader stopped before the socket was published`); the agent's sc and jmm
runs FAIL with the same outcome.

**Upstream.** Known, not fixed. PR #787 "Fix SDP registration and Bluetooth connection setup" (base `main`) says
"Publish the ATT socket before starting its reader". It was closed unmerged on 2026-12-02 by its own author
(cfy114514); the timeline has only a Copilot review and the author's "ok", no maintainer comment and nothing calling
the order intended. `main` and v1.0.4 still start the reader first (AirPodsService.kt:2666, 2673 at both).

**Severity.** high: notifications are lost and every read of the ATT settings fails for the rest of the connection.

## Tool gaps

- **G1** (enum key in a `HashMap` filled by the test constructor is missed inside the run): genuine, the defect that
  easyexcel's verifier (G1, `repos/easyexcel/tests/ToolGapPreRunIdentityHashTest.kt`) and penpot's (G3,
  `repos/penpot/tests/ToolGapIdentityHashTest.kt`) reduced: `Injections.hashCodeDeterministic` returns 0 for an
  identity-based `hashCode()` in analysed code, while the constructor ran with the real identity hash. Not in
  `data/lincheck-issues.json` (L31 is the same function, another trigger). Seen here in
  `out/logs/FindingAACPReceiveObserveTest.classic.log` (`HashMap.hash(LISTENING_MODE): 0`, `Array<Node>#1[0] ➜ null`
  although the constructor registered a listener). Not reduced again (brief); it does not affect F1's verdict.
- **G2** (sc/jmm time out or "hang" on the packet code): L26. `ATTConcurrentReadsTest.sc`/`jmm`: "Concurrent test has
  hung" after 1 invocation (consistent) with 10,946 events per execution, 101 s, no thread dump (so not L33's
  `retransformClasses` dump); `AACPManagerTest` and `FindingAACPReceiveSendTest` sc/jmm reach 120 s on the first
  scenario without a report. Every request and packet builds log strings with `String.format`/`joinToString`
  (e.g. ATTManager.kt:97, 104, 174; AACPManager.kt:438, 442-448, 1142), evaluated even with the no-op `Log`. A slow
  execution meeting the per-invocation timeout, as accepted for dbeaver, halo and ruoyi-vue-pro; the timed `poll` alone
  is handled (`ToolGapTimedPollTest.jmm` PASS, exhaustive, 5 executions). Not reduced (presented as L26, not as a new
  defect or a regression).

## Runs made (5 `hunt-*` calls, logs in `out/verify-logs/`)

| Call | Result |
|---|---|
| `hunt-run FindingAACPReceiveSendTest classic 120` | FAIL (57.7 s): `send(4): ConcurrentModificationException` |
| `hunt-run FindingAACPReceiveObserveTest classic 120` | FAIL (51.0 s): `receive(3): ConcurrentModificationException` |
| `hunt-run ATTReaderStartTest classic 120` | FAIL (30.9 s): reader stopped before the socket was published |
| `hunt-run ATTConcurrentWritesTest classic 120` | FAIL (57.2 s): `cache=03 device=02` |
| `hunt-run ATTConcurrentReadsTest classic 120` | FAIL (48.0 s): `TRANSPARENCY=22 HEARING_AID=11` |

No `VerifyError`, "Failed to retransform" or "Unable to transform" in any of the five logs. No classic pass is relied
on, so the `loopIterationsBeforeThreadSwitch` re-run of GUIDE-RUN3 §6 does not apply.

Edits: `explanations/F1.md` (step order), `explanations/F3.md` and `stories/F3.json` (response order, wording, the
cache is never cleared), `explanations/F4.md` and `stories/F4.json` (writes still reach the AirPods, `loadATT` waits
on the main thread, opt-in setting, PR closed by its author, marks), `stories/F1.json` (a wrong `stale` mark).
All stories pass `--check-story`. `explanations/F2.md` and `stories/F2.json` are left as the agent wrote them (not
confirmed).
