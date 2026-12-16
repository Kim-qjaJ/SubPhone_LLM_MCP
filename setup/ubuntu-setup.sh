#!/usr/bin/env bash
# Runs inside proot Ubuntu, called by install.sh with the repo extracted at /root/.phone-mcp-src.
# Never prints the tokens it asks for.
set -euo pipefail

SRC=/root/.phone-mcp-src
BOT=/root/phone-agent-bot
PIN_DIR=/opt/claude-pinned
# Pinned to a version verified under proot: 2.1.347~2.1.348 crashed in -p mode (Bun malloc panic),
# 2.1.349+ works again. Auto-update stays off so a new release cannot silently break the bot.
CLAUDE_VERSION="${CLAUDE_VERSION:-2.1.350}"
CLAUDE_BIN="$PIN_DIR/node_modules/.bin/claude"
MCP_URL="${PHONE_MCP_URL:-http://127.0.0.1:8765/mcp}"

say() { printf '\n\033[1;36m--> %s\033[0m\n' "$*"; }
die() { printf '\n\033[1;31m오류: %s\033[0m\n' "$*" >&2; exit 1; }

# npm under proot sometimes fails renaming files in its cache (ENOENT); clearing the cache and retrying fixes it.
npm_retry() {
  local i
  for i in 1 2 3; do
    npm "$@" && return 0
    echo "npm 실패 ($i/3), 캐시를 비우고 다시 시도합니다…"
    npm cache clean --force >/dev/null 2>&1 || true
    sleep 2
  done
  die "npm $1 이 계속 실패합니다. 잠시 후 설치 명령을 다시 실행하세요."
}

say "Node.js 설치"
export DEBIAN_FRONTEND=noninteractive
apt-get update -y
apt-get install -y --no-install-recommends nodejs npm curl ca-certificates
major=$(node -p 'process.versions.node.split(".")[0]')
[ "$major" -ge 18 ] || die "Node.js 18 이상이 필요합니다 (현재 $(node --version))."

say "Claude Code $CLAUDE_VERSION 설치 (자동 업데이트 끔)"
if [ "$("$CLAUDE_BIN" --version 2>/dev/null | cut -d' ' -f1)" = "$CLAUDE_VERSION" ]; then
  echo "이미 설치됨"
else
  mkdir -p "$PIN_DIR"
  npm_retry install --prefix "$PIN_DIR" --save-exact --no-fund --no-audit "@anthropic-ai/claude-code@$CLAUDE_VERSION"
fi
# Make `claude` available for the login step, unless the user already has their own claude on PATH.
command -v claude >/dev/null 2>&1 || ln -sf "$CLAUDE_BIN" /usr/local/bin/claude

say "봇 설치 ($BOT)"
mkdir -p "$BOT"
# Repo files only; .env, sessions.json and settings.json are not in the repo and stay untouched.
cp -r "$SRC/bot/." "$BOT/"
(cd "$BOT" && npm_retry install --omit=dev --no-fund --no-audit)

setenv() { # setenv KEY VALUE: set or replace KEY in .env
  touch "$BOT/.env" && chmod 600 "$BOT/.env"
  grep -v "^$1=" "$BOT/.env" > "$BOT/.env.tmp" || true
  printf '%s=%s\n' "$1" "$2" >> "$BOT/.env.tmp"
  mv "$BOT/.env.tmp" "$BOT/.env" && chmod 600 "$BOT/.env"
}

say "디스코드 봇 설정"
umask 077
if grep -q '^DISCORD_TOKEN=.' "$BOT/.env" 2>/dev/null; then
  read -r -p "기존 디스코드 설정이 있습니다. 그대로 쓸까요? [Y/n] " keep
else
  keep=n
fi
if [[ "$keep" =~ ^[Nn] ]]; then
  echo "Discord Developer Portal → 내 앱 → Bot → Reset Token 으로 받은 '봇 토큰'을 붙여넣으세요."
  echo "(Public Key / Client Secret 이 아닙니다. 입력 내용은 화면에 표시되지 않습니다)"
  while :; do
    read -r -s -p "봇 토큰: " token; echo
    # Bot tokens are three dot-separated base64url parts; catches pasting the Public Key or Client Secret.
    [[ "$token" =~ ^[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{4,}\.[A-Za-z0-9_-]{20,}$ ]] && break
    echo "봇 토큰 형식이 아닙니다 (점 2개로 나뉜 긴 문자열). 다시 입력하세요."
  done
  while :; do
    read -r -p "내 디스코드 사용자 ID (숫자): " user
    [[ "$user" =~ ^[0-9]{15,22}$ ]] && break
    echo "숫자 ID를 입력하세요 (디스코드 설정 → 고급 → 개발자 모드 → 내 이름 우클릭 → ID 복사)."
  done
  read -r -p "봇이 응답할 채널 ID (비워두면 모든 채널 + DM): " channel
  setenv DISCORD_TOKEN "$token"
  setenv ALLOWED_USER_ID "$user"
  setenv CHANNEL_ID "$channel"
  unset token
fi
setenv CLAUDE_BIN "$CLAUDE_BIN"
setenv DISABLE_AUTOUPDATER 1

say "Phone MCP 서버 연결"
if "$CLAUDE_BIN" mcp get phone >/dev/null 2>&1; then
  echo "이미 등록됨 (다시 등록하려면: claude mcp remove phone --scope user 후 재실행)"
else
  echo "Phone MCP 앱에서 서버를 켜고 '토큰 복사'를 누른 뒤 붙여넣으세요. (입력 내용은 표시되지 않습니다)"
  hdr=$(mktemp)
  while :; do
    read -r -s -p "MCP 토큰: " mcp; echo
    printf 'Authorization: Bearer %s\n' "$mcp" > "$hdr"
    code=$(curl -s -o /dev/null -w '%{http_code}' -m 5 -H @"$hdr" -H 'Content-Type: application/json' \
      -H 'Accept: application/json, text/event-stream' \
      -d '{"jsonrpc":"2.0","id":1,"method":"ping"}' "$MCP_URL" || true)
    case "$code" in
      200) break ;;
      401) echo "토큰이 맞지 않습니다. 다시 복사해서 붙여넣으세요." ;;
      000) echo "서버에 연결되지 않습니다. Phone MCP 앱에서 서버가 켜져 있는지 확인하세요." ;;
      *) echo "예상하지 못한 응답($code). 그래도 등록합니다."; break ;;
    esac
  done
  rm -f "$hdr"
  "$CLAUDE_BIN" mcp add --transport http --scope user phone "$MCP_URL" --header "Authorization: Bearer $mcp" >/dev/null
  unset mcp
  echo "등록 완료"
fi
