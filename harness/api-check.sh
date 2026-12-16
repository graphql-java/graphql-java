#!/bin/bash
# Report binary and source incompatible changes to the supported API (everything not annotated @Internal).
#   harness/api-check.sh baseline.jar candidate.jar dependencies-classpath
# Needs JAPICMP to point at japicmp's jar-with-dependencies.
set -euo pipefail
exec java -jar "${JAPICMP:?set JAPICMP to japicmp-*-jar-with-dependencies.jar}" \
  --old "$1" --new "$2" --old-classpath "$3" --new-classpath "$3" \
  --exclude '@graphql.Internal;graphql.com;graphql.org;graphql.parser.antlr' \
  --exclude-exclusively --ignore-missing-classes \
  --only-incompatible --only-modified -a protected \
  --error-on-binary-incompatibility --error-on-source-incompatibility "${@:4}"
