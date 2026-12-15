#!/usr/bin/env bash
# scrub-check.sh — publication gate for this public repository.
#
# Blocks personal data and internal identifiers from entering the tree or the
# history. Three modes:
#
#   tools/scrub-check.sh            scan the publishable tree as it is on disk
#   tools/scrub-check.sh --staged   scan only what is staged (pre-commit hook)
#   tools/scrub-check.sh --history  scan every commit message as well
#
# Prints every hit as `file:line:label` and exits 1; prints `SCRUB OK` and exits
# 0 when clean.
#
# Organization-specific names are deliberately NOT written into this file — a
# checker that lists them would leak them itself. Put such names in
# $SCRUB_EXTRA_PATTERNS_FILE (one extended regex per line, git-ignored) or in the
# SCRUB_EXTRA_PATTERNS environment variable (newline separated); the CI workflow
# fills that variable from a repository secret.
set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT" || exit 2

MODE="tree"
case "${1:-}" in
  --staged) MODE="staged" ;;
  --history) MODE="history" ;;
  "") ;;
  *) echo "usage: $0 [--staged|--history]" >&2; exit 2 ;;
esac

# ---------------------------------------------------------------- path guard
# Files that must never be committed: run evidence dumps, device captures, app
# bundles, signing material, per-device profiles.
FORBIDDEN_PATHS='^(verification/|\.artifacts/|design-mockup/|files/profile\.json|.*\.apk|.*\.apk\.idsig|.*\.ait|.*\.jks|.*keystore.*|.*-(E2E|RESULT)-.*\.(md|png|log)$)'

# ------------------------------------------------------------ content labels
declare -a LABELS=(
  "email"
  "home-path"
  "private-lan-ip"
  "kr-phone"
  "kr-resident-id"
  "secret-key"
  "bearer-token"
  "presigned-url"
  "long-hex-or-base64"
  "extra-pattern"
)
declare -a PATTERNS=(
  '[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}'
  '(/home/[A-Za-z0-9._-]+|/Users/[A-Za-z0-9._-]+)'
  '\b((10|192\.168|172\.(1[6-9]|2[0-9]|3[01]))\.[0-9]{1,3}\.[0-9]{1,3})\b'
  '\b01[016789]-?[0-9]{3,4}-?[0-9]{4}\b'
  '\b[0-9]{6}-?[1-4][0-9]{6}\b'
  '(sk-[A-Za-z0-9]{16,}|ghp_[A-Za-z0-9]{20,}|AKIA[0-9A-Z]{16}|-----BEGIN [A-Z ]*PRIVATE KEY-----)'
  '[Bb]earer [A-Za-z0-9._-]{20,}'
  'X-Amz-Signature=[0-9a-f]{16,}'
  '\b[0-9a-fA-F]{40,}\b|\b[A-Za-z0-9+/]{48,}={0,2}\b'
)

# Extra, deployment-specific patterns (never stored in the repository).
EXTRA=""
if [ -n "${SCRUB_EXTRA_PATTERNS_FILE:-}" ] && [ -f "${SCRUB_EXTRA_PATTERNS_FILE}" ]; then
  EXTRA="$(grep -vE '^[[:space:]]*(#|$)' "${SCRUB_EXTRA_PATTERNS_FILE}")"
fi
if [ -n "${SCRUB_EXTRA_PATTERNS:-}" ]; then
  EXTRA="${EXTRA}${EXTRA:+$'\n'}${SCRUB_EXTRA_PATTERNS}"
fi
if [ -n "$EXTRA" ]; then
  while IFS= read -r pat; do
    [ -z "$pat" ] && continue
    LABELS+=("extra-pattern")
    PATTERNS+=("$pat")
  done <<< "$EXTRA"
fi

# Reviewed false positives inside this repository (media fixtures, prose).
FALSE_POSITIVES='data:video/mp4;base64|clipboard/storage/location/contacts/photos/permissions'

hits=0
tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT

emit() { echo "$1" >> "$tmp"; }

# ---------------------------------------------------------------- path check
if git rev-parse --git-dir >/dev/null 2>&1; then
  case "$MODE" in
    staged)
      git diff --cached --name-only --diff-filter=ACMR 2>/dev/null \
        | grep -E "$FORBIDDEN_PATHS" | while IFS= read -r p; do echo "${p}:0:forbidden-path"; done >> "$tmp"
      ;;
    *)
      git ls-files 2>/dev/null \
        | grep -E "$FORBIDDEN_PATHS" | while IFS= read -r p; do echo "${p}:0:forbidden-path"; done >> "$tmp"
      ;;
  esac
fi

# ------------------------------------------------------------- content check
scan_text() {
  # $1 = file label, stdin = content
  local name="$1" i label pat lineno=0 line
  while IFS= read -r line; do
    lineno=$((lineno + 1))
    for i in "${!PATTERNS[@]}"; do
      label="${LABELS[$i]}"
      pat="${PATTERNS[$i]}"
      if printf '%s\n' "$line" | grep -qE "$FALSE_POSITIVES"; then
        continue
      fi
      if printf '%s\n' "$line" | grep -qE -- "$pat"; then
        emit "${name}:${lineno}:${label}"
      fi
    done
  done
}

if [ "$MODE" = "staged" ]; then
  git diff --cached --name-only --diff-filter=ACMR 2>/dev/null | while IFS= read -r f; do
    [ -z "$f" ] && continue
    git show ":$f" 2>/dev/null | scan_text "$f"
  done > "$tmp.content" 2>/dev/null || true
  [ -s "$tmp.content" ] && cat "$tmp.content" >> "$tmp"
  rm -f "$tmp.content"
else
  TARGETS=(android/src android/res android/assets tools docs telemetry-server README.md INSTALL.md LICENSE .github .githooks .gitignore)
  for i in "${!PATTERNS[@]}"; do
    label="${LABELS[$i]}"
    pat="${PATTERNS[$i]}"
    grep -RInE --binary-files=without-match \
        --exclude-dir=build --exclude-dir=.artifacts --exclude-dir=node_modules \
        --exclude='*.apk' --exclude='*.jar' --exclude='scrub-check.sh' \
        -- "$pat" "${TARGETS[@]}" 2>/dev/null \
      | grep -vE "$FALSE_POSITIVES" \
      | while IFS= read -r line; do
          file="${line%%:*}"
          rest="${line#*:}"
          echo "${file}:${rest%%:*}:${label}"
        done >> "$tmp"
  done
fi

# --------------------------------------------------------- history messages
if [ "$MODE" = "history" ] && git rev-parse --git-dir >/dev/null 2>&1; then
  if git rev-list --all 2>/dev/null | grep -q .; then
    for i in "${!PATTERNS[@]}"; do
      label="${LABELS[$i]}"
      pat="${PATTERNS[$i]}"
      case "$label" in
        # Author identity is not part of the message scan; only content-level
        # labels are meaningful for commit text.
        long-hex-or-base64) continue ;;
      esac
      git log --all --format='%H %s%n%b' 2>/dev/null \
        | grep -nE -- "$pat" \
        | while IFS= read -r line; do
            echo "commit-message:${line%%:*}:${label}"
          done >> "$tmp"
    done
  fi
fi

if [ -s "$tmp" ]; then
  sort -u "$tmp"
  echo "SCRUB FAIL: $(sort -u "$tmp" | wc -l | tr -d ' ') hit(s)" >&2
  exit 1
fi

echo "SCRUB OK"
exit 0
