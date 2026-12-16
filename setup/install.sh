#!/data/data/com.termux/files/usr/bin/bash
# Phone MCP: one-shot setup for the Discord bot + Claude Code inside Termux. Run in Termux (not inside Ubuntu):
#   curl -fsSL https://raw.githubusercontent.com/Kim-qjaJ/SubPhone_LLM_MCP/main/setup/install.sh -o ~/phone-setup.sh && bash ~/phone-setup.sh
# Safe to run again: existing settings (.env, MCP registration, logins) are kept.
set -euo pipefail

REPO="${PHONE_MCP_REPO:-Kim-qjaJ/SubPhone_LLM_MCP}"
REF="${PHONE_MCP_REF:-main}"
DISTRO="${PHONE_MCP_DISTRO:-ubuntu}"
# For testing: PHONE_MCP_SRC=<extracted repo dir> skips the download.

say() { printf '\n\033[1;36m==> %s\033[0m\n' "$*"; }
die() { printf '\n\033[1;31m오류: %s\033[0m\n' "$*" >&2; exit 1; }

[ -n "${PREFIX:-}" ] && [ -d "$PREFIX" ] || die "Termux 안에서 실행하세요."
[ "$(id -u)" != 0 ] || die "root가 아닌 일반 Termux 셸에서 실행하세요."

say "1/5 Termux 패키지 설치 (몇 분 걸립니다)"
APT_OPTS=(-y -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold)
export DEBIAN_FRONTEND=noninteractive
pkg update "${APT_OPTS[@]}"
[ -n "${PHONE_MCP_SKIP_UPGRADE:-}" ] || pkg upgrade "${APT_OPTS[@]}"
pkg install "${APT_OPTS[@]}" proot-distro curl tar

say "2/5 Ubuntu 설치"
if proot-distro login "$DISTRO" -- true 2>/dev/null; then
  echo "이미 설치됨, 건너뜀"
else
  proot-distro install "$DISTRO"
fi

say "3/5 봇 파일 받기 ($REPO@$REF)"
if [ -n "${PHONE_MCP_SRC:-}" ]; then
  SRC="$PHONE_MCP_SRC"; KEEP_SRC=1
else
  SRC="$PREFIX/tmp/phone-mcp-src"
  rm -rf "$SRC" && mkdir -p "$SRC"
  curl -fsSL "https://codeload.github.com/$REPO/tar.gz/$REF" | tar -xz -C "$SRC" --strip-components=1
fi
[ -f "$SRC/bot/index.mjs" ] && [ -f "$SRC/setup/ubuntu-setup.sh" ] || die "다운로드한 파일이 올바르지 않습니다."

say "4/5 Ubuntu 안에서 Node.js, Claude Code, 봇 설치"
# Copy the sources into the Ubuntu rootfs so the script inside can read them at a fixed path.
ROOTFS="$PREFIX/var/lib/proot-distro/containers/$DISTRO/rootfs"
[ -d "$ROOTFS" ] || ROOTFS="$PREFIX/var/lib/proot-distro/installed-rootfs/$DISTRO"
[ -d "$ROOTFS/root" ] || die "Ubuntu rootfs를 찾지 못했습니다."
rm -rf "$ROOTFS/root/.phone-mcp-src" && cp -r "$SRC" "$ROOTFS/root/.phone-mcp-src"
proot-distro login "$DISTRO" -- bash /root/.phone-mcp-src/setup/ubuntu-setup.sh
rm -rf "$ROOTFS/root/.phone-mcp-src"
[ -n "${KEEP_SRC:-}" ] || rm -rf "$SRC"

say "5/5 실행 스크립트와 부팅 자동 실행 설치"
# start-termux.sh always logs into "ubuntu", so a test install under another alias must not replace it.
[ "$DISTRO" = ubuntu ] || { echo "테스트 배포판($DISTRO): 건너뜀"; exit 0; }
cp"$ROOTFS/root/phone-agent-bot/start-termux.sh" "$HOME/start-phone-agent.sh"
mkdir -p "$HOME/.termux/boot"
cp "$ROOTFS/root/phone-agent-bot/termux-boot/start-phone-agent" "$HOME/.termux/boot/start-phone-agent"
chmod +x "$HOME/start-phone-agent.sh" "$HOME/.termux/boot/start-phone-agent"

cat <<'EOF'

설치 완료! 남은 단계 (직접 해야 하는 것):

 1) Claude 로그인 (한 번만):
      proot-distro login ubuntu -- claude
    화면 안내대로 로그인한 뒤 /exit 로 나옵니다.

 2) 봇 시작:
      bash ~/start-phone-agent.sh
    디스코드에서 봇에게 !help 를 보내 확인하세요. (종료: Ctrl+C 두 번)

 3) 재부팅 후 자동 실행을 원하면:
    - Termux:Boot 앱을 설치하고 한 번 실행
    - 설정 → 앱 → Termux / Termux:Boot → 배터리 → '제한 없음'
    - Phone MCP 앱에서 '부팅 시 자동 시작' 켜기
EOF
