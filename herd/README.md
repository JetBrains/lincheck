# Arm architecture check for relaxed-memory findings

`bin/hunt-herd <test.litmus>` runs an AArch64 litmus test under the Arm architecture's own axiomatic memory
model (`aarch64.cat` of herdtools7 7.58; the Debian package lacks the model files, so they come from the
source tarball in `herd/herdtools7-7.58/herd/libdir`).

How Java accesses are written in the litmus tests — taken from HotSpot's C2 back end for AArch64,
`src/hotspot/cpu/aarch64/aarch64.ad` and `macroAssembler_aarch64.cpp` of openjdk/jdk17u (copies in `herd/hotspot/`):

| Java access | AArch64 instructions | Source |
|---|---|---|
| plain read / write | `LDR` / `STR` | — |
| volatile read, `getAcquire` | `LDAR` | aarch64.ad, "Optimizaton of volatile gets and puts"; `needs_acquiring_load` |
| volatile write | `STLR` (leading and trailing barriers elided) | same comment; `needs_releasing_store`, `unnecessary_release`, `unnecessary_volatile` |
| `lazySet` / `putOrdered*` / `setRelease` | `DMB ISH` then `STR` | `membar_release` (not elided: the store has no trailing barrier) |
| `compareAndSet` with LSE (`-XX:+UseLSE`, the default when the CPU has LSE) | `CASAL` | `MacroAssembler::cmpxchg` → `lse_cas`; `vm_version_aarch64.cpp` sets `UseLSE` |
| `compareAndSet` without LSE (ARMv8.0 cores, `-XX:-UseLSE`) | `LDAXR … STLXR` loop, no trailing `DMB` | `MacroAssembler::cmpxchg`; aarch64.ad comment |

A result `Sometimes` means the Arm architecture allows the outcome for that instruction sequence
(a given core may or may not exhibit it); `Never` means no conforming core can.

## Cross-check of the checker's verdict: JAM21

`*.java.litmus` files are Java access-mode litmus tests run under `herd/jam/jam21.cat`, the formal model of Java's
access modes from the artifact of Liu, Bender, Palsberg, "Compiling Volatile Correctly in Java" (ECOOP 2022),
https://github.com/ShuyangLiu/ECOOP22-Supplementary-Material (`litmus/java/jam21.cat`).
Each one distils the racing accesses of a finding to a few lines; the result tells whether an independent
implementation of the model agrees with Lincheck that the outcome is allowed.
