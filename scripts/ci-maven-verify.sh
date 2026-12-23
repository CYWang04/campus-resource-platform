#!/usr/bin/env bash
# Retry only Maven Central rate limiting; never skip compilation or tests.
set -euo pipefail
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"
mkdir -p .work/ci-maven
log="$(mktemp "$root/.work/ci-maven/verify.XXXXXX")"
trap 'rm -f "$log"' EXIT
for attempt in 1 2 3; do
  args=(-U -B -f backend/pom.xml verify)
  if [[ "$attempt" -gt 1 ]]; then
    args+=(--settings "$root/.github/maven-central-fallback.xml")
  fi
  if mvn "${args[@]}" 2>&1 | tee "$log"; then
    exit 0
  else
    result=${PIPESTATUS[0]}
  fi
  # A real source/test failure must not become a pass after an automatic retry.
  if grep -Eq 'COMPILATION ERROR|There are test failures|Failures: [1-9]|Errors: [1-9]|Fatal error compiling' "$log"; then
    exit "$result"
  fi
  if [[ "$attempt" == 3 ]] || ! grep -Eiq 'HTTP (Status: )?429|status( code)?[ :=]+429|Too Many Requests' "$log"; then
    exit "$result"
  fi
  echo "Maven dependency server returned HTTP 429; retry $((attempt + 1))/3 with the Google-hosted Central mirror after a delay."
  sleep "${CI_MAVEN_RETRY_DELAY_SECONDS:-30}"
done
