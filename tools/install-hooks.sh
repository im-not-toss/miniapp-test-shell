#!/usr/bin/env bash
# install-hooks.sh — wire the versioned pre-commit hook into this clone and
# make the scrub gate fail closed when the internal-name list is missing.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

git config core.hooksPath .githooks
git config scrub.requireExtra true
chmod +x .githooks/pre-commit tools/scrub-check.sh

if [ ! -f .scrub-extra.txt ]; then
  cat > .scrub-extra.txt <<'EOF'
# Internal names that must never enter this public repository.
# One extended regex per line. This file is git-ignored; never commit it.
# The gate fails closed while this file has no pattern lines, so add the
# deployment-specific names (people, apps, devices, accounts) before
# committing anything.
EOF
  echo "created .scrub-extra.txt — fill in the internal-name patterns before committing."
fi

echo "pre-commit hook installed (core.hooksPath=.githooks, scrub.requireExtra=true)."
if SCRUB_REQUIRE_EXTRA=1 tools/scrub-check.sh; then
  echo "scrub gate: clean."
else
  echo "scrub gate: hits above must be cleared before anything is committed." >&2
fi
