#!/usr/bin/env bash
# scrub-check.sh — pre-publication scrub gate for miniapp-test-shell.
#
# Scans the tree that will be published as the open-source repository for
# internal identifiers and secret-shaped strings. Prints every hit as
#   file:line:pattern
# and exits 1 if anything is found. Exits 0 and prints "SCRUB OK" when clean.
#
# Reviewed false positives for the long-token pattern are filtered out in
# the scan loop: a slash-joined feature list in README prose, and the
# base64 MP4 sample fixture in android/assets/env-probe.html (a media
# capability test clip, not a secret).
#
# This script intentionally contains the patterns it searches for (in the
# PATTERNS list below); it excludes itself from the scan.
set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT" || exit 2

# Targets: the publishable tree only.
TARGETS=(android/src android/res android/assets tools docs README.md INSTALL.md LICENSE)

# Exclusions: build output, APKs, verification dumps, design mockups,
# and this script itself (it contains the pattern list).
EXCLUDES=(
  --exclude-dir=build
  --exclude='*.apk'
  --exclude-dir=verification
  --exclude-dir=design-mockup
  --exclude='scrub-check.sh'
)

# Patterns (extended regex). Each hit is reported with the pattern label.
declare -a LABELS=(
  "internal-name:org"
  "internal-name:site"
  "device-adb-port:15672"
  "device-adb-port:15555"
  "email"
  "relay-key"
  "home-path"
  "deployment-id"
  "long-hex-or-base64"
)
declare -a PATTERNS=(
  'internal-org'
  'internal-site'
  '15672'
  '15555'
  '[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}'
  'relay[^[:space:]"'\'']{0,24}(key|token|secret|password)'
  '(/home/user|~/workspace|/home/[^/[:space:]]+/workspace)'
  '01a[0-9a-fA-F]{33}'
  '\b[0-9a-fA-F]{40,}\b|\b[A-Za-z0-9+/]{48,}={0,2}\b'
)

hits=0
tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT

for i in "${!PATTERNS[@]}"; do
  label="${LABELS[$i]}"
  pat="${PATTERNS[$i]}"
  grep -RInE "${EXCLUDES[@]}" -- "$pat" "${TARGETS[@]}" 2>/dev/null \
    | grep -vE 'clipboard/storage/location/contacts/photos/permissions|data:video/mp4;base64' \
    | while IFS= read -r line; do
        # grep output is file:line:content — re-emit as file:line:pattern
        file="${line%%:*}"
        rest="${line#*:}"
        lineno="${rest%%:*}"
        echo "${file}:${lineno}:${label}"
      done >> "$tmp"
done

if [ -s "$tmp" ]; then
  sort -u "$tmp"
  hits="$(sort -u "$tmp" | wc -l | tr -d ' ')"
  echo "SCRUB FAIL: ${hits} hit(s)" >&2
  exit 1
fi

echo "SCRUB OK"
exit 0
