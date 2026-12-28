#!/bin/bash
# Sets up the reproduction kit in the directory this script lives in.
#
# Usage: ./setup.sh [--lincheck-ref <commit|tag|branch>] [--lincheck-repo <git-url>] [--lincheck-src <dir>]
#   --lincheck-ref   the revision of Lincheck to build (env LINCHECK_REF); default: the commit the kit was last
#                    verified with, DEFAULT_LINCHECK_REF below. A full commit hash, a tag or a branch name.
#   --lincheck-repo  the repository to fetch it from (env LINCHECK_REPO); default: https://github.com/JetBrains/lincheck.git
#   --lincheck-src   build an existing Lincheck checkout instead of fetching one (env LINCHECK_SRC);
#                    the directory is copied, never modified.
#
# What it does:
#   1. downloads coursier and the Kotlin 2.2.0 compiler into tools/, JUnit into harness/lib, jcstress into jcstress/lib;
#   2. fetches the Lincheck sources into lincheck-src/, builds the jar and its runtime classpath into lincheck-libs/
#      (Gradle; the init script in gradle-stub/ adds the copy task and substitutes a no-op stub for the
#      `kotlinx.team.infra` build plugin, whose repository is not reachable from every network);
#      the commit that was built is written to lincheck-libs/LINCHECK_COMMIT;
#   3. builds the test harness (harness/build/harness.jar);
#   4. fetches the model files of herdtools7 7.58 for the litmus tests (the `herd7` binary itself must be installed:
#      `apt-get install herdtools7` or `opam install herdtools7`).
# The harness uses the `LincheckSettings` API: Lincheck revisions older than DEFAULT_LINCHECK_REF may not compile with it.
# Prerequisites: JDK 17 (JDK 21 and 8 as well for the few repositories that need them), git, curl, unzip, python3.
# Environment: HUNT_JAVA_HOME (default /usr/lib/jvm/java-17-openjdk-amd64) selects the JDK.
set -euo pipefail
DEFAULT_LINCHECK_REF=64b0c39de2c1c72b0ccf19fb3d4bb8567aeac391
H="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REF="${LINCHECK_REF:-$DEFAULT_LINCHECK_REF}"
REPO="${LINCHECK_REPO:-https://github.com/JetBrains/lincheck.git}"
SRC="${LINCHECK_SRC:-}"
while [ $# -gt 0 ]; do
  case "$1" in
    --lincheck-ref) REF="$2"; shift 2 ;;
    --lincheck-repo) REPO="$2"; shift 2 ;;
    --lincheck-src) SRC="$2"; shift 2 ;;
    *) echo "usage: ./setup.sh [--lincheck-ref <commit|tag|branch>] [--lincheck-repo <git-url>] [--lincheck-src <dir>]" >&2
       exit 2 ;;
  esac
done
export JAVA_HOME="${HUNT_JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}"
export PATH="$JAVA_HOME/bin:$PATH"
cd "$H"
mkdir -p tools harness/lib harness/compile-only jcstress/lib logs

if [ ! -x tools/cs ]; then
  curl -fL "https://github.com/coursier/launchers/raw/master/cs-x86_64-pc-linux.gz" | gzip -d > tools/cs
  chmod +x tools/cs
fi
if [ ! -x tools/kotlinc/bin/kotlinc ]; then
  curl -fL -o tools/kotlinc.zip "https://github.com/JetBrains/kotlin/releases/download/v2.2.0/kotlin-compiler-2.2.0.zip"
  (cd tools && unzip -q -o kotlinc.zip)
fi
for jar in $(tools/cs fetch -q junit:junit:4.13.1); do cp -n "$jar" harness/lib/; done
for jar in $(tools/cs fetch -q org.openjdk.jcstress:jcstress-core:0.16); do cp -n "$jar" jcstress/lib/; done

rm -rf lincheck-src
if [ -n "$SRC" ]; then
  cp -r "$SRC" lincheck-src
  COMMIT="$(git -C lincheck-src rev-parse HEAD 2> /dev/null || echo "unknown (copied from $SRC)")"
else
  git init -q lincheck-src
  # A shallow fetch works for branches, tags and full commit hashes; anything else needs the whole history.
  if ! git -C lincheck-src fetch -q --depth 1 "$REPO" "$REF"; then
    git -C lincheck-src fetch -q --tags "$REPO" "+refs/heads/*:refs/remotes/origin/*"
    git -C lincheck-src update-ref FETCH_HEAD "$(git -C lincheck-src rev-parse --verify "$REF^{commit}")"
  fi
  git -C lincheck-src checkout -q --detach FETCH_HEAD
  COMMIT="$(git -C lincheck-src rev-parse HEAD)"
fi
echo "Lincheck: $REPO $REF -> $COMMIT"
rm -rf lincheck-libs
(cd lincheck-src && ./gradlew -I "$H/gradle-stub/init.gradle.kts" -Dhunt.home="$H" :lincheck:hunterLibs \
   --console=plain -q -Pkotlin.compiler.execution.strategy=in-process \
   -Dorg.gradle.jvmargs="-Xmx1800m -XX:MaxMetaspaceSize=768m")
(cd lincheck-src && ./gradlew --stop > /dev/null 2>&1 || true)
echo "$COMMIT" > lincheck-libs/LINCHECK_COMMIT
(cd harness/compile-only && unzip -q -o ../../lincheck-libs/jvm-agent.jar bootstrap.jar)
bin/hunt-build-harness

if [ ! -d herd/herdtools7-7.58/herd/libdir ]; then
  curl -fL -o herd/herdtools7.tar.gz "https://github.com/herd/herdtools7/archive/refs/tags/7.58.tar.gz"
  (cd herd && tar xzf herdtools7.tar.gz herdtools7-7.58/herd/libdir)
fi
command -v herd7 > /dev/null || echo "note: herd7 is not installed; bin/hunt-herd needs it (apt-get install herdtools7)"
echo "kit ready in $H (Lincheck $COMMIT) — try: python3 scripts/run_findings.py F01"
