# Lincheck defects of the third run: catalogue additions

Source: `review/lincheck-issues-run3.json` (same content, plus the `mapping` of all 275 tool-gap entries of the
verifiers and the testing agents); `review/integrate_run3.py` merges it into `data/lincheck-issues.json`.
Every file:line below was read in `lincheck-src` (the third-run Lincheck build).

## New entries

| Id | Kind | Title | Seen in |
|---|---|---|---|
| L38 | tool | An identity-based `hashCode()` is 0 in analysed code, but real outside it | penpot, easyexcel, librepods, mindustry, eventbus, gson |
| L39 | tool | A method with unreachable code makes the instrumentation give up on its whole class | penpot, metabase, logseq, leakcanary |
| L40 | tool | Classes of a retransformation batch that fails stay uninstrumented, but are recorded as instrumented | okhttp, seal |
| L41 | tool | A non-local `return` out of an inlined function with `try/finally` makes the class fail verification | magisk, okhttp, seal |
| L42 | tool | A timed `Object.wait(t)` or `Thread.join(t)` returns at once without releasing the monitor | gkd, spark |
| L43 | tool | `kotlin.*` outside collections, ranges, random and coroutines is not instrumented, though `lazy {}` synchronises there | kotlin |
| L44 | tool | Classic: a class reached only through instance fields of a pre-run object is never instrumented | metabase, logseq, nacos |
| L45 | tool | Experimental checker: the initial value of a field of a pre-run object can name another object | easyexcel, spring-cloud-alibaba, vhr, openapi-generator, ghidra |
| L46 | tool | Experimental checker: a wait can be woken by its own thread's earlier notify | canal, termux |
| L47 | tool | Experimental checker: a clock read in uninstrumented JDK code breaks the replay | spotube, spring-cloud-alibaba, selenium, komi-store |
| L48 | tool | Experimental checker: `Thread.interrupt()` does not wake a parked or waiting thread | apktool |
| L49 | tool | A test thread that outlives the invocation timeout crashes the checker with a `ConcurrentModificationException` | okhttp, zxing, leakcanary, jeecgboot, apollo |
| L50 | tool | A `hashCode()` that calls `super.hashCode()` recurses until `StackOverflowError` | glide, canal |
| L51 | tool | A byte-array view `VarHandle` crashes every checker | selenium |
| L52 | tool | Every `java.security.Principal` method is taken for a file operation | vhr |
| L53 | tool | A class Lincheck cannot find by name crashes the checkers at its first static field read | penpot, logseq |
| L54 | tool | Experimental checker: an atomicfu runtime object crashes the checker | animeko |
| L55 | tool | Experimental checker: a thread start can fail with an internal `NullPointerException` | micrometer (second run); metabase, spark, seata, eladmin |
| L56 | tool | A blocking operation of the sequential specification hangs the result verification | nacos |
| L57 | tool | Classic: a thread can block on the JVM monitor of a synchronized method whose holder is suspended | canal |
| L58 | tool | A method whose instrumented code exceeds 64 KB leaves its whole class uninstrumented | penpot, metabase, logseq, retrofit |
| L59 | tool | Lazy instrumentation loads enclosing classes the program never loads | glide |
| L60 | report | The minimizer moves parallel operations into the init/post parts, which run on another thread | conductor |
| L61 | report | The classic trace drops the events of the middle calls of a folded same-named chain | hutool |
| L62 | report | A launched coroutine that stays suspended hides the other threads from the classic trace | animeko |
| L63 | report | A timeout of the lambda entry point is reported without its thread dump | gkd |
| L64 | report | The `sc` interleaving table can contradict the coherence order | mihon |
| L65 | performance | The experimental checker instruments the whole object graph of every value it reads, inside the execution | penpot, metabase |
| L66 | performance | The first read of a static `java.util` collection snapshots its graph in quadratic time | zxing |
| L67 | false-negative | Classic: the await-loop analysis takes a scanning loop for a busy-wait | mall |
| L68 | false-negative | The experimental checker can report "exploration exhausted" without an execution it finds with the threads swapped | mall |

## Updates of catalogued defects

| Id | Third run | What is new |
|---|---|---|
| L15 | seata | Left open by the experimental change: a `ConcurrentHashMap` created by `sun.security` inside `MessageDigest.getInstance` changes identity |
| L19 | v2rayng, magisk, revanced-manager, nekobox | Left open by the experimental change: kotlinx `launch` through a dispatcher and `runBlocking` still diverge on replay |
| L20 | p3c, eventbus, androidutilcode, seal, nekobox | New sites: JDK reflection inflation; caches filled by the verifier's sequential run; a static kotlinx `Mutex` after restore |
| L21 | fastjson | Left open by the experimental change: `Arrays.binarySearch` (and the rest of `java.util.Arrays`) |
| L23 | apollo | Left open by the experimental change: one interleaving per execution; unobserved write orders count as one |
| L24 | shizuku, mall, floci, signal, flink, seata, lsposed, gson | Part (b) left open by the experimental change: the forced switch every 10th iteration |
| L26 | 36 repositories (+3 unverified) | Regression of the experimental change: contended `tryLock` blocks under `sc`/`jmm` (conductor); false hangs come from the per-lock full consistency check |
| L29 | libgdx, androidutilcode, seal, seata | Left open by the experimental change: unchecked replay results printed as the failure; internal errors in the replay not caught |
| L32 | selenium, libgdx, openapi-generator | Left open by the experimental change: loops in the parallel part (`sc`/`jmm`), a waiter's lock loop under `classic` |

## Limitations (not defects)

- File operations are unsupported (gkd, chat2db): documented and thrown on purpose.
- The constant clock (keycloak, v2rayng): documented; time never passes, and a constructor time is later than every in-run time.
- JDK classes outside `java.util` are not instrumented (zxing G2; the verifier rated it not genuine): deliberate scope.

## Grouping decisions that were not obvious

- **L38** is not L31: same function, but the cause is the stub `identityHashCodeDeterministic` returning 0 for objects hashed
  before the run (`Injections.java:1110-1114`); gson's annotation-cache failure is the same defect.
- **L39, L40, L41, L58** all end in "class runs uninstrumented", but each has its own cause and fix
  (CFG leaders, consumed lazy requests, inline-return verification, method size), so they stay separate.
  L41 triggers L40 in okhttp and seal.
- **L43**: the verifier filed `kotlin.*` as a pitfall. I made it a defect, not a limitation:
  the exclusion is deliberate, but it rests on "most standard Kotlin classes do not need analysis",
  which is false for `LazyJVM`, and the result is false hangs and false failures, not just missed races.
- **L44** takes nacos's `ReentrantLock` hang (verifier: new, cause unknown):
  the lock sits in a companion object, so only `ReentrantLock` is transformed, not its `sync` (AQS),
  the same mechanism as metabase's and logseq's. canal's synchronized-method hang has nothing allocated before the run,
  so it is a separate entry (L57) with its trigger not isolated.
- **L45** takes ghidra's tool gap (verifier: L20, not reproduced): its symptom, a pre-existing set node's key read as
  `Object#18`, matches openapi-generator's reduced case. The same cached-number mechanism may also explain the L19 remainder.
- **L46** takes termux's gap (verifier: pitfall), which is canal's self-signal defect seen under `sc`.
- **L47 vs the clock limitation**: spotube's verifier calls keycloak's case the same defect; keycloak's says related.
  I split them by cause. Replay divergence comes from uninstrumented clock reads (a defect, `sc`/`jmm` only).
  The constructor time is later than every in-run time because of the documented constant (a limitation, all checkers).
- **L49** includes jeecgboot's and apollo's `WritesBeforeOrder` CME: same cause, another iteration site.
  The slow first invocation behind zxing's CME is a separate performance defect (L66).
- **androidutilcode, seal** (verifiers: L29) are mapped to L20, the cause (a JVM-wide inflation counter).
  The fact that their errors escape the experimental change fallback goes into the L29 update. Likewise seata maps to L15, with the L29 note.
- **conductor's `tryLock`** goes into L26's update as a regression in the experimental build, not into a new entry.
- **Doubtful entries**: L57 (trigger not isolated), L64 (seen once), and L68 (cause unknown; it may merge into L20 once
  reduced). L55 has a known crash site but no trigger.
