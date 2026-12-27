#!/usr/bin/env bash
# One-time setup inside a GitHub Codespace: OpenCode starts by itself whenever the Codespace starts.
# Everything it needs lives in /workspaces/.augop, which survives a rebuild.
set -euo pipefail

BASE="${AUGOP_BASE:-/workspaces}"
DIR="$BASE/.augop"
TTY="${AUGOP_TTY:-/dev/tty}"

if [ -z "${CODESPACE_NAME:-}" ]; then
  echo "Sa loob ng Codespace ito dapat patakbuhin." >&2
  exit 1
fi
PROJECT="$(git rev-parse --show-toplevel 2>/dev/null || pwd)"
case "$PROJECT" in
  "$BASE"/?*) ;;
  *) echo "Pumunta muna sa folder ng proyekto mo, halimbawa: cd $BASE/opencode-cloud" >&2; exit 1 ;;
esac

umask 077
mkdir -p "$DIR"
exec 3<"$TTY"

if [ ! -s "$DIR/password" ]; then
  password=""
  [ -s "$HOME/password.txt" ] && password="$(head -n 1 "$HOME/password.txt")"
  if [ -z "$password" ]; then
    printf 'Password ng server mo (Enter = gumawa ng bago): '
    IFS= read -r password <&3 || true
  fi
  [ -n "$password" ] || password="$(openssl rand -hex 12)"
  printf '%s\n' "$password" > "$DIR/password"
fi

printf 'I-paste ang GitHub token (hindi ito lalabas sa screen), tapos Enter: '
IFS= read -rs token <&3 || true
echo
if [ -n "$token" ]; then
  printf '%s\n' "$token" > "$DIR/github-token"
elif [ ! -s "$DIR/github-token" ]; then
  echo "Kailangan ang token. Patakbuhin ulit kapag mayroon na." >&2
  exit 1
fi
printf '%s\n' "$PROJECT" > "$DIR/project"

# A rebuild empties the home folder: copy the chats and settings out while the server is off.
pkill -f "$DIR/start.sh" || true
pkill -f "opencode serve" || true
sleep 1
for folder in .local/share/opencode .config/opencode; do
  if [ -d "$HOME/$folder" ] && [ ! -L "$HOME/$folder" ] && [ ! -e "$DIR/data/$folder" ]; then
    mkdir -p "$(dirname "$DIR/data/$folder")"
    cp -a "$HOME/$folder" "$DIR/data/$folder"
  fi
done

cat > "$DIR/start.sh" <<'START'
#!/usr/bin/env bash
# Runs OpenCode, restarts it if it ends, and makes its port public.
DIR="$(cd "$(dirname "$0")" && pwd)"
PORT=4096
export PATH="$DIR/bin:$DIR/npm/bin:$PATH"

exec 9>"$DIR/lock"
flock -w 10 9 || { echo "Tumatakbo na."; exit 0; }

# Chats, API keys and settings live outside the container.
keep() {
  local home="$HOME/$1" kept="$DIR/data/$1"
  [ -L "$home" ] && return
  mkdir -p "$(dirname "$home")" "$(dirname "$kept")"
  if [ -d "$home" ]; then
    if [ -e "$kept" ]; then mv "$home" "$home.old-$(date +%s)"; else mv "$home" "$kept"; fi
  fi
  mkdir -p "$kept"
  ln -s "$kept" "$home"
}
keep .local/share/opencode
keep .config/opencode

# Straight from the registry: npm and gh are missing from GitHub's recovery container.
install_opencode() {
  local target=linux-x64 version work
  [ "$(uname -m)" = aarch64 ] && target=linux-arm64
  [ "$target" = linux-x64 ] && ! grep -qw avx2 /proc/cpuinfo && target=linux-x64-baseline
  ls /lib/ld-musl-* > /dev/null 2>&1 && target="$target-musl"
  version="$(curl -fsSL https://registry.npmjs.org/@opencode/cli/latest | grep -o '"version":"[^"]*"' | head -n 1 | cut -d '"' -f 4)"
  echo "Ini-install ang OpenCode $version ($target)"
  work="$(mktemp -d "$DIR/install.XXXXXX")" || return 1
  if curl -fsSL --retry 3 "https://registry.npmjs.org/@opencode/cli-$target/-/cli-$target-$version.tgz" | tar -xz -C "$work" && [ -f "$work/package/bin/opencode" ]; then
    chmod 755 "$work/package/bin/opencode"
    mv "$work/package/bin/opencode" "$DIR/bin/opencode"
  fi
  rm -rf "$work"
}
install_gh() {
  local arch=amd64 version=2.89.0
  [ "$(uname -m)" = aarch64 ] && arch=arm64
  echo "Ini-install ang gh $version"
  curl -fsSL --retry 3 "https://github.com/cli/cli/releases/download/v$version/gh_${version}_linux_$arch.tar.gz" |
    tar -xz -O "gh_${version}_linux_$arch/bin/gh" > "$DIR/bin/gh.new" && chmod 755 "$DIR/bin/gh.new" && mv "$DIR/bin/gh.new" "$DIR/bin/gh"
}
mkdir -p "$DIR/bin"
for _ in 1 2 3; do
  opencode --version > /dev/null 2>&1 && break
  install_opencode
done
opencode --version > /dev/null 2>&1 || echo "HINDI NA-INSTALL ang OpenCode"
command -v gh > /dev/null || install_gh

# The status code the app would get, through the public address.
outside() {
  printf 'user = "opencode:%s"\n' "$(cat "$DIR/password")" |
    curl -s -m 15 -o /dev/null -w '%{http_code}' -K - "https://$CODESPACE_NAME-$PORT.app.github.dev/api/info"
}

make_public() {
  local public="" visibility status checks=0
  export GH_TOKEN
  # A port can go back to private at any time while the Codespace runs.
  while true; do
    GH_TOKEN="$(cat "$DIR/github-token")"
    visibility="$(gh codespace ports -c "$CODESPACE_NAME" --json sourcePort,visibility -q ".[] | select(.sourcePort == $PORT) | .visibility")"
    status=200
    # Asking from outside stops after ten minutes, so it can't keep an idle Codespace awake.
    [ "$visibility" = public ] && [ "$checks" -lt 40 ] && status="$(outside)"
    checks=$((checks + 1))
    if [ "$visibility" = public ] && [ "$status" = 200 ]; then
      [ -n "$public" ] || echo "$(date +%T) PUBLIC NA"
      public=yes
    else
      echo "$(date +%T) port: ${visibility:-wala} $status"
      public=""
      # Only a connected editor forwards ports by itself, and `visibility` fails for a port that isn't forwarded.
      [ -n "$visibility" ] || timeout 15 gh codespace ports forward "$PORT:1$PORT" -c "$CODESPACE_NAME"
      # gh does nothing for a port it already lists as public, even while GitHub still asks for a sign-in.
      case "$visibility $status" in
        "public 302" | "public 401" | "public 404") gh codespace ports visibility "$PORT:private" -c "$CODESPACE_NAME" ;;
      esac
      gh codespace ports visibility "$PORT:public" -c "$CODESPACE_NAME"
    fi
    sleep "${AUGOP_POLL:-15}"
  done
}
make_public 9>&- &

cd "$(cat "$DIR/project")" || exit 1
export OPENCODE_PASSWORD="$(cat "$DIR/password")"
# Lets the agent open pull requests with gh in any repository the token covers.
export GH_TOKEN="$(cat "$DIR/github-token")"
while true; do
  opencode serve --hostname 0.0.0.0 --port "$PORT" 9>&-
  sleep 3
done
START
chmod 700 "$DIR/start.sh"

HOOK="setsid nohup bash $DIR/start.sh > $DIR/server.log 2>&1 < /dev/null & sleep 1"
CONFIG="$PROJECT/.devcontainer/devcontainer.json"
[ -f "$CONFIG" ] || { [ -f "$PROJECT/.devcontainer.json" ] && CONFIG="$PROJECT/.devcontainer.json"; }
if [ ! -f "$CONFIG" ]; then
  mkdir -p "$(dirname "$CONFIG")"
  umask 022
  cat > "$CONFIG" <<JSON
{
  "image": "mcr.microsoft.com/devcontainers/universal:latest",
  "forwardPorts": [4096],
  "postStartCommand": "$HOOK"
}
JSON
elif ! grep -qF "$DIR/start.sh" "$CONFIG"; then
  echo
  echo "May sarili nang $CONFIG ang proyekto mo. Idagdag dito ang linyang ito:"
  echo "  \"postStartCommand\": \"$HOOK\","
fi

echo
echo "ADDRESS:  https://$CODESPACE_NAME-4096.app.github.dev"
echo "USERNAME: opencode"
echo "PASSWORD: nasa $DIR/password"
echo
if ! grep -qF "$DIR/start.sh" "$CONFIG"; then
  echo "Idagdag muna ang linya sa itaas, tapos patakbuhin ulit ito."
  exit 1
fi
echo "Pinapatakbo at sinusubukan ang server. Hanggang 4 na minuto ito..."
setsid nohup bash "$DIR/start.sh" > "$DIR/setup.log" 2>&1 < /dev/null 3<&- &
status=""
for _ in $(seq 1 "${AUGOP_TRIES:-48}"); do
  sleep "${AUGOP_WAIT:-5}"
  # Through the public address, as the app sees it.
  status="$(printf 'user = "opencode:%s"\n' "$(cat "$DIR/password")" | curl -s -m 10 -o /dev/null -w '%{http_code}' -K - "https://$CODESPACE_NAME-4096.app.github.dev/api/info" || true)"
  [ "$status" = 200 ] && break
done
if [ "$status" != 200 ]; then
  echo
  echo "HINDI PA GUMAGANA: HTTP $status. I-send ang screenshot nito:"
  grep -h PRETTY_NAME /etc/os-release || true
  df -h "$BASE" | tail -n 1
  grep -h '"image"' "$CONFIG" || true
  grep -iE 'recovery|no space' "$BASE/.codespaces/.persistedshare/creation.log" 2> /dev/null | cut -c 27-150 | tail -n 3 || true
  tail -n 8 "$DIR/setup.log"
  exit 1
fi
echo "GUMAGANA NA ANG SERVER. Puwede nang kumonekta ang app."

# The devcontainer's start command writes server.log, so it's already in place once that exists.
# GitHub's recovery container (Alpine) runs no start command.
[ -e "$DIR/server.log" ] && ! grep -q '^ID=alpine' /etc/os-release && { echo "TAPOS NA. Kusa na itong aandar pagbukas ng Codespace."; exit 0; }
echo "Ire-rebuild na ang Codespace. Mapuputol ang Terminal na ito, at normal iyon."
if ! GH_TOKEN="$(cat "$DIR/github-token")" PATH="$PATH:$DIR/bin" gh codespace rebuild -c "$CODESPACE_NAME"; then
  echo "Hindi na-rebuild. Gawin nang mano-mano: Command Palette → Codespaces: Rebuild Container."
  exit 1
fi
