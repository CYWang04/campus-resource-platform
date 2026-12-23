#!/usr/bin/env bash
set -euo pipefail
node scripts/common-baseline.mjs
# The PR #8 implementation and its test must land together. Never fetch code from an open PR.
if [[ -f scripts/common-regression.mjs ]]; then
  node scripts/common-regression.mjs
elif [[ -f docs/COMMON_HANDOFF.md ]] || find backend -name RoleDirectory.java -print -quit | grep -q .; then
  echo 'Public layer detected but common-regression.mjs is missing' >&2
  exit 1
else
  echo 'PR #8 has not landed. Baseline checks passed.'
fi
