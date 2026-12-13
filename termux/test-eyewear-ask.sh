#!/usr/bin/env bash
set -eu
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
export EYEWEAR_WORK="$tmp/work" TMPDIR="$tmp" PATH="$tmp:$PATH" LOG="$tmp/log"
cat >"$tmp/cli" <<'MOCK'
#!/usr/bin/env bash
printf '%s\n' "$*" >>"$LOG"
if [[ ${FAIL:-0} == 1 ]]; then exit 17; fi
[[ ${!#} == ' --test words' ]] || exit 42
if [[ $1 == exec ]]; then
  [[ $3 == -o ]] || exit 43
  echo answer >"$4"
  echo noise
else
  echo answer
fi
MOCK
chmod +x "$tmp/cli"
for agent in claude gemini codex; do
  cp "$tmp/cli" "$tmp/$agent"
  : >"$LOG"
  ask() { bash "$(dirname "$0")/eyewear-ask" "$agent" '--test words' "$1"; }
  [[ $(ask continue) == answer ]]
  [[ $(ask continue) == answer ]]
  if FAIL=1 ask continue; then exit 1; else [[ $? == 17 ]]; fi
  [[ $(ask new) == answer ]]
  [[ $(wc -l <"$LOG") == 4 ]]
  sed -i -E "s/eyewear-codex[.][[:alnum:]]+/TEMP/g" "$LOG"
  [[ $(head -1 "$LOG") == "$(tail -1 "$LOG")" ]]
  [[ $(head -1 "$LOG") != "$(sed -n 2p "$LOG")" ]]
  echo "$agent OK"
done
