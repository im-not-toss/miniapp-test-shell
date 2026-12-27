#!/usr/bin/env bash
# scrub-check.sh — publication gate for this public repository.
#
# Blocks personal data, run evidence, device captures and internal identifiers
# from entering the tree or the history. Three modes:
#
#   tools/scrub-check.sh            scan tracked + untracked (non-ignored) files
#   tools/scrub-check.sh --staged   scan only what is staged (pre-commit hook)
#   tools/scrub-check.sh --history  tree scan, plus every commit's paths,
#                                   messages and file contents
#
# Prints every hit as `file:line:label` and exits 1; prints `SCRUB OK` and
# exits 0 when clean.
#
# Organization-specific names are deliberately NOT written into this file — a
# checker that lists them would leak them itself. Put such names, one extended
# regex per line, in .scrub-extra.txt at the repository root (git-ignored),
# in $SCRUB_EXTRA_PATTERNS_FILE, or in the SCRUB_EXTRA_PATTERNS environment
# variable (newline separated); CI fills that variable from a repository
# secret. Set SCRUB_REQUIRE_EXTRA=1 (install-hooks.sh wires this up through
# the scrub.requireExtra git config) to fail closed when no extra pattern is
# loaded, instead of silently passing without the internal-name list.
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
# Files that must never be committed, wherever they sit in the tree: run
# evidence, device captures and screenshots, app bundles, signing material,
# per-device state/progress dumps, logs, databases and archives.
FORBIDDEN_PATHS='(^|/)(verification|evidence|captures|screenshots|design-mockup|\.artifacts)/'
FORBIDDEN_PATHS="${FORBIDDEN_PATHS}|(^|/)files/profile\.json$"
FORBIDDEN_PATHS="${FORBIDDEN_PATHS}|\.(apk|aab|ait|jks|keystore|p12|pfx|pem|key|jsonl|log|db|sqlite3?|zip|tar|gz|tgz|7z|rar)$"
FORBIDDEN_PATHS="${FORBIDDEN_PATHS}|(^|/)[^/]*-(e2e|result)-[^/]*\.(md|png|jpe?g|webp|log|json)$"
FORBIDDEN_PATHS="${FORBIDDEN_PATHS}|(^|/)[^/]*(screenshot|capture)[^/]*$"
FORBIDDEN_PATHS="${FORBIDDEN_PATHS}|(^|/)[^/]*-state\.json$"
FORBIDDEN_PATHS="${FORBIDDEN_PATHS}|(^|/)[^/]*progress[^/]*\.json$"
FORBIDDEN_PATHS="${FORBIDDEN_PATHS}|(^|/)\.env(\..*)?$"
FORBIDDEN_PATHS="${FORBIDDEN_PATHS}|keystore"
FORBIDDEN_PATHS="${FORBIDDEN_PATHS}|(^|/)\.scrub-extra\.txt$"
# Media is evidence by default; only curated asset directories may hold it.
MEDIA_PATHS='\.(png|jpe?g|webp|gif|mp4|mov|heic)$'
MEDIA_ALLOWED='^(docs/assets/|android/res/|android/assets/)'

path_is_forbidden() {
  # $1 = repository-relative path
  if printf '%s\n' "$1" | grep -qiE "$FORBIDDEN_PATHS"; then
    return 0
  fi
  if printf '%s\n' "$1" | grep -qiE "$MEDIA_PATHS" \
      && ! printf '%s\n' "$1" | grep -qE "$MEDIA_ALLOWED"; then
    return 0
  fi
  return 1
}

# ------------------------------------------------------------ content labels
declare -a LABELS=(
  "email"
  "home-path"
  "private-lan-ip"
  "cgnat-ip"
  "device-model"
  "kr-phone"
  "kr-resident-id"
  "secret-key"
  "bearer-token"
  "jwt"
  "credential-url"
  "token-query"
  "presigned-url"
  "long-hex-or-base64"
)
declare -a PATTERNS=(
  '[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}'
  '(/home/[A-Za-z0-9._-]+|/Users/[A-Za-z0-9._-]+)'
  '\b((10|192\.168|172\.(1[6-9]|2[0-9]|3[01]))\.[0-9]{1,3}\.[0-9]{1,3})\b'
  '\b100\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\.[0-9]{1,3}\.[0-9]{1,3}\b'
  '\bSM-[A-Z][0-9]{3}[A-Z]?\b'
  '\b01[016789]-?[0-9]{3,4}-?[0-9]{4}\b'
  '\b[0-9]{6}-?[1-4][0-9]{6}\b'
  '(sk-[A-Za-z0-9]{16,}|ghp_[A-Za-z0-9]{20,}|AKIA[0-9A-Z]{16}|AIza[0-9A-Za-z_-]{35}|xox[baprs]-[A-Za-z0-9-]{10,}|npm_[A-Za-z0-9]{20,}|-----BEGIN [A-Z ]*PRIVATE KEY-----)'
  '[Bb]earer [A-Za-z0-9._-]{20,}'
  '\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.'
  'https?://[^/@[:space:]]+:[^/@[:space:]]+@'
  '[?&](token|api[_-]?key|access_token|signature)=[A-Za-z0-9._-]{12,}'
  'X-Amz-Signature=[0-9a-f]{16,}'
  '\b[0-9a-fA-F]{40,}\b|\b[A-Za-z0-9+/]{48,}={0,2}\b'
)

# Extra, deployment-specific patterns (never stored in the repository).
EXTRA=""
EXTRA_FILE="${SCRUB_EXTRA_PATTERNS_FILE:-$ROOT/.scrub-extra.txt}"
if [ -f "$EXTRA_FILE" ]; then
  EXTRA="$(grep -vE '^[[:space:]]*(#|$)' "$EXTRA_FILE" || true)"
fi
if [ -n "${SCRUB_EXTRA_PATTERNS:-}" ]; then
  EXTRA="${EXTRA}${EXTRA:+$'\n'}${SCRUB_EXTRA_PATTERNS}"
fi
extra_count=0
if [ -n "$EXTRA" ]; then
  while IFS= read -r pat; do
    [ -z "$pat" ] && continue
    LABELS+=("extra-pattern")
    PATTERNS+=("$pat")
    extra_count=$((extra_count + 1))
  done <<< "$EXTRA"
fi

# Reviewed false positives inside this repository (media fixtures, prose).
# Only the long-hex/base64 label is waived on such lines; every other label
# still applies to the same line.
FALSE_POSITIVES='data:video/mp4;base64|clipboard/storage/location/contacts/photos/permissions'

# Reviewed public endpoint (custom domain since 2026-12-27; the previous
# host stays live for compatibility but is no longer shipped).
# Only this exact host is waived, and only for extra-pattern hits: the host
# is stripped from the line and the remainder is re-scanned against the same
# pattern, so any other internal name on the same line still blocks.
ALLOWED_EXTRA_HOST='ranking.enghyu.com'
extra_hit_is_only_allowed_host() {
  # $1 = extra pattern, $2 = line content
  local stripped="${2//$ALLOWED_EXTRA_HOST/}"
  ! printf '%s\n' "$stripped" | grep -qE -- "$1"
}

tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT
emit() { echo "$1" >> "$tmp"; }

if [ "${SCRUB_REQUIRE_EXTRA:-}" = "1" ] && [ "$extra_count" -eq 0 ]; then
  emit ".scrub-extra.txt:0:extra-patterns-missing"
fi

# ------------------------------------------------------------- file inventory
# Tree/history scan every publishable file: tracked plus untracked files that
# .gitignore does not cover. A hardcoded directory list would let evidence
# dropped into a new folder sail through.
declare -a FILES=()
if git rev-parse --git-dir >/dev/null 2>&1; then
  if [ "$MODE" = "staged" ]; then
    while IFS= read -r -d '' f; do FILES+=("$f"); done \
      < <(git diff --cached --name-only -z --diff-filter=ACMR 2>/dev/null)
  else
    while IFS= read -r -d '' f; do FILES+=("$f"); done \
      < <(git ls-files -z --cached --others --exclude-standard 2>/dev/null)
  fi
fi

# ---------------------------------------------------------------- path check
# .scrub-extra.txt must exist locally but must never be tracked or staged.
if git ls-files --cached --error-unmatch .scrub-extra.txt >/dev/null 2>&1; then
  emit ".scrub-extra.txt:0:forbidden-path"
fi
for f in "${FILES[@]:-}"; do
  [ -z "$f" ] && continue
  [ "$f" = ".scrub-extra.txt" ] && continue
  if path_is_forbidden "$f"; then
    emit "${f}:0:forbidden-path"
  fi
done

# ------------------------------------------------------------- content check
# This script lists the patterns and .scrub-extra.txt lists the internal
# names, so those two files are exempt from the content scan. Their paths
# are still checked above.
scan_text() {
  # $1 = file label, stdin = content
  local name="$1" i label pat line buf
  buf="$(mktemp)"
  cat > "$buf"
  for i in "${!PATTERNS[@]}"; do
    label="${LABELS[$i]}"
    pat="${PATTERNS[$i]}"
    while IFS= read -r line; do
      if [ "$label" = "long-hex-or-base64" ] \
          && printf '%s\n' "$line" | grep -qE "$FALSE_POSITIVES"; then
        continue
      fi
      if [ "$label" = "extra-pattern" ] \
          && extra_hit_is_only_allowed_host "$pat" "${line#*:}"; then
        continue
      fi
      emit "${name}:${line%%:*}:${label}"
    done < <(grep -aInE -- "$pat" "$buf" 2>/dev/null || true)
  done
  rm -f "$buf"
}

if [ "$MODE" = "staged" ]; then
  for f in "${FILES[@]:-}"; do
    [ -z "$f" ] && continue
    [ "$f" = "tools/scrub-check.sh" ] && continue
    [ "$f" = ".scrub-extra.txt" ] && continue
    git show ":$f" 2>/dev/null | scan_text "$f"
  done
else
  declare -a TEXT_TARGETS=()
  for f in "${FILES[@]:-}"; do
    [ -z "$f" ] && continue
    [ "$f" = "tools/scrub-check.sh" ] && continue
    [ "$f" = ".scrub-extra.txt" ] && continue
    [ -f "$f" ] && TEXT_TARGETS+=("$f")
  done
  if [ "${#TEXT_TARGETS[@]}" -gt 0 ]; then
    for i in "${!PATTERNS[@]}"; do
      label="${LABELS[$i]}"
      pat="${PATTERNS[$i]}"
      hits_for_label="$(
        printf '%s\0' "${TEXT_TARGETS[@]}" \
          | xargs -0 grep -IHnE -- "$pat" 2>/dev/null || true
      )"
      [ -z "$hits_for_label" ] && continue
      while IFS= read -r line; do
        if [ "$label" = "long-hex-or-base64" ] \
            && printf '%s\n' "$line" | grep -qE "$FALSE_POSITIVES"; then
          continue
        fi
        file="${line%%:*}"
        rest="${line#*:}"
        if [ "$label" = "extra-pattern" ] \
            && extra_hit_is_only_allowed_host "$pat" "${rest#*:}"; then
          continue
        fi
        emit "${file}:${rest%%:*}:${label}"
      done <<< "$hits_for_label"
    done
  fi
fi

# ------------------------------------------------------------- history check
# A merge from a pre-scrub clone reintroduces removed commits wholesale, so
# history mode checks every reachable commit: its paths, its message and its
# file contents — not just the current tree.
if [ "$MODE" = "history" ] && git rev-parse --git-dir >/dev/null 2>&1; then
  if git rev-list --all 2>/dev/null | grep -q .; then
    while IFS= read -r p; do
      [ -z "$p" ] && continue
      if path_is_forbidden "$p"; then
        emit "${p}:0:history-forbidden-path"
      fi
    done < <(git log --all --pretty=format: --name-only 2>/dev/null | sort -u)

    for i in "${!PATTERNS[@]}"; do
      label="${LABELS[$i]}"
      pat="${PATTERNS[$i]}"
      # Commit hashes and reviewed fixtures make this label meaningless in
      # history; author identity is likewise not part of the message scan.
      [ "$label" = "long-hex-or-base64" ] && continue
      git log --all --format='%H %s%n%b' 2>/dev/null \
        | grep -nE -- "$pat" \
        | while IFS= read -r line; do
            if [ "$label" = "extra-pattern" ] \
                && extra_hit_is_only_allowed_host "$pat" "${line#*:}"; then
              continue
            fi
            echo "commit-message:${line%%:*}:${label}"
          done >> "$tmp"
      # shellcheck disable=SC2046
      git grep -I -nE -- "$pat" $(git rev-list --all) -- . \
          ':(exclude)tools/scrub-check.sh' ':(exclude).scrub-extra.txt' 2>/dev/null \
        | while IFS= read -r line; do
            # rev:file:line:content
            rest="${line#*:}"
            file="${rest%%:*}"
            rest="${rest#*:}"
            if [ "$label" = "extra-pattern" ] \
                && extra_hit_is_only_allowed_host "$pat" "${rest#*:}"; then
              continue
            fi
            echo "${file}:${rest%%:*}:history-${label}"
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
