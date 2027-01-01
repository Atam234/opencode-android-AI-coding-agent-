#!/usr/bin/env bash
# Connects Modal (modal.com) to OpenCode in a GitHub Codespace, so the agent can rent a GPU.
# Runs from a chat: it prints a sign-in link and ends, and the sign-in finishes in the background.
set -euo pipefail

DIR="${AUGOP_BASE:-/workspaces}/.augop"
[ -d "$DIR/bin" ] || { echo "Patakbuhin muna ang codespace-auto.sh." >&2; exit 1; }
umask 077

if ! "$DIR/modal/venv/bin/modal" --version > /dev/null 2>&1; then
  echo "Ini-install ang Modal..."
  mkdir -p "$DIR/modal"
  python3 -m venv --clear "$DIR/modal/venv"
  "$DIR/modal/venv/bin/pip" install -q --disable-pip-version-check modal
fi

# $DIR is kept when the Codespace is rebuilt, and $DIR/bin is on the server's PATH.
cat > "$DIR/bin/modal" <<MODAL
#!/usr/bin/env bash
export MODAL_CONFIG_PATH="$DIR/modal/modal.toml"
exec "$DIR/modal/venv/bin/modal" "\$@"
MODAL
chmod 700 "$DIR/bin/modal"

RULES="$HOME/.config/opencode/AGENTS.md"
mkdir -p "$(dirname "$RULES")"
if ! grep -qs '^## Modal' "$RULES"; then
  cat >> "$RULES" <<'RULES'

## Modal

The `modal` command is installed and signed in. Use it only for work that needs a GPU, such as
generating images or video with an AI model.

- It spends the user's money or monthly credits. Before the first `modal run` of a task, say which
  GPU, about how long and about how much, and wait for a yes.
- Use the cheapest GPU that fits, set a `timeout` on every function, and run with `modal run`.
  Don't use `modal deploy`, `min_containers` or schedules unless the user asks.
- Keep model weights in a `modal.Volume`, so they're downloaded once.
- Save results in the project folder and give the path.
- Never print or open the Modal config file or its tokens.
RULES
fi

if [ "${1:-}" != --login ] && "$DIR/bin/modal" token info > /dev/null 2>&1; then
  echo "NAKAKABIT NA ANG MODAL."
  exit 0
fi

LOG="$DIR/modal/login.log"
pkill -f "$DIR/modal/venv/bin/modal token new" || true
PYTHONUNBUFFERED=1 NO_COLOR=1 COLUMNS=500 setsid nohup "$DIR/bin/modal" token new > "$LOG" 2>&1 < /dev/null &
for _ in $(seq 30); do
  sleep 1
  grep -q 'https://' "$LOG" && break
done
sleep 1
if ! grep -q 'https://' "$LOG"; then
  echo "HINDI NAKUHA ANG LINK:"
  tail -n 5 "$LOG"
  exit 1
fi
echo "BUKSAN ANG LINK NA ITO AT MAG-SIGN IN:"
grep -o 'https://[^ ]*' "$LOG" | head -n 1
grep -i 'code' "$LOG" | head -n 1 || true
