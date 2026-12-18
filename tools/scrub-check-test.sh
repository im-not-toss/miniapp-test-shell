#!/usr/bin/env bash
# scrub-check-test.sh — prove the publication gate blocks every class of data
# that was scrubbed out of this repository's history: evidence dumps, device
# screenshots and state files, app bundles, signing material, personal
# identifiers, device/network identifiers, credentials, internal names, and
# reintroduction through an old commit.
#
# Builds a throwaway git repository, seeds one violation at a time and asserts
# the gate rejects it. Exits 0 only when every case behaves.
set -u

SRC="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
cd "$WORK" || exit 2
git init -q .
git config user.name "scrub test"
git config user.email "scrub-test$(printf '@')example.invalid"
mkdir -p tools
cp "$SRC/tools/scrub-check.sh" tools/
chmod +x tools/scrub-check.sh
echo "clean fixture" > README.md
git add README.md tools/scrub-check.sh
git commit -qm "clean fixture"

pass=0
fail=0
expect() {
  # $1 = case name, $2 = expected exit (0 clean / 1 blocked), rest = command
  local name="$1" want="$2"
  shift 2
  "$@" >"$WORK/out.txt" 2>&1
  local got=$?
  if [ "$got" -eq "$want" ]; then
    pass=$((pass + 1))
    echo "ok   $name"
  else
    fail=$((fail + 1))
    echo "FAIL $name (want exit $want, got $got)"
    sed 's/^/     /' "$WORK/out.txt"
  fi
}
seed() { mkdir -p "$(dirname "$1")"; printf '%s\n' "$2" > "$1"; }
unseed() { rm -rf "$1"; }

expect "clean tree passes" 0 tools/scrub-check.sh
expect "clean history passes" 0 tools/scrub-check.sh --history

# --- evidence / capture / bundle paths, wherever they sit -------------------
for p in \
  "verification/run-notes.md" \
  "nested/evidence/photo.png" \
  "notes/screenshot-1.png" \
  "notes/device-capture.jpg" \
  "notes/photo.png" \
  "notes/demo.mp4" \
  "run/device-state.json" \
  "run/grade-progress.json" \
  "run/events.jsonl" \
  "run/session.log" \
  "build/app.ait" \
  "build/app.aab" \
  "keys/release.jks" \
  "keys/cert.pem" \
  "data/dump.sqlite" \
  "data/archive.zip" \
  ".env.local" \
  "docs/FEATURE-E2E-RESULT.md"
do
  seed "$p" "seeded"
  expect "path blocked: $p" 1 tools/scrub-check.sh
  unseed "$(echo "$p" | cut -d/ -f1)"
done

# Curated asset directories may hold media.
seed "docs/assets/demo.gif" "seeded"
expect "curated media allowed" 0 tools/scrub-check.sh
unseed docs

# --- personal / device / network identifiers in content ---------------------
# Seeded values are assembled at runtime so this file stays clean itself.
seed "notes/a.txt" "contact seed$(printf '@')example.com"
expect "email blocked" 1 tools/scrub-check.sh; unseed notes
seed "notes/a.txt" "path /home/$(printf 'seeduser')/work"
expect "home path blocked" 1 tools/scrub-check.sh; unseed notes
seed "notes/a.txt" "host 192.168.$(printf '7.7')"
expect "lan ip blocked" 1 tools/scrub-check.sh; unseed notes
seed "notes/a.txt" "host 100.$((64 + 36)).7.7"
expect "cgnat ip blocked" 1 tools/scrub-check.sh; unseed notes
seed "notes/a.txt" "device SM-$(printf 'S931N')"
expect "device model blocked" 1 tools/scrub-check.sh; unseed notes
seed "notes/a.txt" "phone 010-$(printf '1234')-5678"
expect "kr phone blocked" 1 tools/scrub-check.sh; unseed notes

# --- credentials -------------------------------------------------------------
seed "notes/a.txt" "key sk-$(printf 'a%.0s' $(seq 1 24))"
expect "secret key blocked" 1 tools/scrub-check.sh; unseed notes
seed "notes/a.txt" "auth eyJ$(printf 'a%.0s' $(seq 1 16)).$(printf 'b%.0s' $(seq 1 16)).sig"
expect "jwt blocked" 1 tools/scrub-check.sh; unseed notes
seed "notes/a.txt" "url https://user:$(printf 'hunter2hunter2')@example.com/x"
expect "credential url blocked" 1 tools/scrub-check.sh; unseed notes
seed "notes/a.txt" "url https://example.com/x?token=$(printf 'a%.0s' $(seq 1 20))"
expect "token query blocked" 1 tools/scrub-check.sh; unseed notes

# A local driver dropped into a brand-new folder is still scanned.
seed "local-tools/driver.mjs" "const p = '/home/$(printf 'seeduser')/x';"
expect "new folder scanned" 1 tools/scrub-check.sh; unseed local-tools

# --- staged mode catches a force-added ignored evidence file ----------------
seed "verification/run-notes.md" "seeded"
git add -f verification/run-notes.md
expect "staged evidence blocked" 1 tools/scrub-check.sh --staged
git reset -q
unseed verification

# --- internal names: fail closed, then block --------------------------------
expect "missing extra patterns fail closed" 1 \
  env SCRUB_REQUIRE_EXTRA=1 tools/scrub-check.sh
printf '%s\n' "internal-codename-seed" > .scrub-extra.txt
expect "extra patterns loaded, clean passes" 0 \
  env SCRUB_REQUIRE_EXTRA=1 tools/scrub-check.sh
seed "notes/a.txt" "mentions internal-codename-seed here"
expect "internal name blocked" 1 env SCRUB_REQUIRE_EXTRA=1 tools/scrub-check.sh
unseed notes
git add -f .scrub-extra.txt
expect "staged extra-pattern file blocked" 1 tools/scrub-check.sh --staged
git reset -q
rm -f .scrub-extra.txt

# --- history: a removed commit still fails -----------------------------------
seed "notes/leak.txt" "contact seed$(printf '@')example.com"
git add notes/leak.txt
git commit -qm "seeded leak"
git rm -q notes/leak.txt
git commit -qm "remove leak"
expect "history content blocked" 1 tools/scrub-check.sh --history
seed "verification/run-notes.md" "seeded"
git add -f verification/run-notes.md
git commit -qm "seeded evidence"
git rm -q verification/run-notes.md
git commit -qm "remove evidence"
expect "history path blocked" 1 tools/scrub-check.sh --history

echo "scrub-check-test: $pass passed, $fail failed"
[ "$fail" -eq 0 ]
