#!/bin/bash
# The acceptance gate for the reimplementation. Fails unless
#   1. the contract tests are byte-for-byte those of the reference commit,
#   2. every contract test passes and none has disappeared or been newly skipped,
#   3. the supported API is binary and source compatible with the reference build (when BASE_JAR is set).
#
#   BASE_JAR=... JAPICMP=... DEPS_CP=... harness/gate.sh
# GRADLE overrides the build command (default ./gradlew).
set -euo pipefail
cd "$(dirname "$0")/.."
REFERENCE=${REFERENCE:-1613d417524ba3b70cab51635f7b74c86093cb1e}
EXPECTED_TESTS=4599 EXPECTED_SKIPPED=25

git diff --quiet "$REFERENCE" -- contract-tests || { echo "GATE FAILED: contract-tests/ differs from $REFERENCE"; exit 1; }

${GRADLE:-./gradlew} :contract-tests:cleanTest :contract-tests:test --console=plain > build/gate.log 2>&1 \
  || { grep -E 'FAILED|error:|went wrong' -A4 build/gate.log | head -60; echo "GATE FAILED: contract tests (build/gate.log)"; exit 1; }
python3 - "$EXPECTED_TESTS" "$EXPECTED_SKIPPED" <<'PY'
import glob, sys, xml.etree.ElementTree as ET
suites = [ET.parse(path).getroot() for path in glob.glob("contract-tests/build/test-results/test/*.xml")]
tests, failed, skipped = (sum(int(s.get(k)) for s in suites) for k in ("tests", "failures", "skipped"))
print(f"contract tests: {tests} run, {failed} failed, {skipped} skipped")
sys.exit(0 if (tests, failed, skipped) == (int(sys.argv[1]), 0, int(sys.argv[2])) else "GATE FAILED: unexpected test counts")
PY

if [ -n "${BASE_JAR:-}" ]; then
  jar=$(ls -t build/libs/graphql-java-*.jar | grep -vE -- '-(jmh|jcstress|sources|javadoc)\.jar$' | head -1)
  harness/api-check.sh "$BASE_JAR" "$jar" "${DEPS_CP:?}" > build/api-check.txt 2>&1 \
    || { tail -60 build/api-check.txt; echo "GATE FAILED: incompatible API change (build/api-check.txt)"; exit 1; }
  echo "public API: compatible"
fi
echo "GATE PASSED"
