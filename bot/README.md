# 디스코드 봇 (공기계 에이전트)

메인폰의 디스코드에서 메시지를 보내면, 공기계의 Termux(Ubuntu) 안에 설치된 Claude Code가 받아서 폰 MCP 도구로 공기계를 조작하고 결과를 답장합니다.

```
메인폰 디스코드 → 디스코드 서버 ← 봇(공기계 Termux) → claude -p → 127.0.0.1:8765/mcp → 화면 조작
```

## 준비
1. 공기계: Termux → `proot-distro login ubuntu` 안에 Claude Code가 설치·로그인되어 있고, `claude mcp list`에서 `phone`이 Connected여야 합니다.
2. Discord Developer Portal에서 New Application → Bot:
   - **Reset Token**으로 토큰 발급 (절대 공유 금지)
   - **Message Content Intent** 켜기
   - OAuth2 → URL Generator: scope `bot`, 권한 `View Channels`, `Send Messages`, `Read Message History`, `Create Public Threads`, `Send Messages in Threads` → 나만 있는 서버에 초대
3. 디스코드 설정 → 고급 → 개발자 모드를 켜고, 내 이름 우클릭(길게 누르기) → **사용자 ID 복사**. 채널을 제한하려면 채널 ID도 복사.

## 설치 (Ubuntu 안에서)
```
apt-get install -y nodejs npm
cd /root/phone-agent-bot && npm install && npm test
bash configure.sh      # 토큰·사용자 ID 입력 → .env (권한 600)
npm start
```
상시 실행: Ubuntu 안에서 `cp /root/phone-agent-bot/start-termux.sh /sdcard/Download/` 한 번 한 뒤, Termux(Ubuntu 밖) 새 세션에서 `bash /sdcard/Download/start-termux.sh`. 화면 꺼짐 방지(wake-lock) 후 봇을 띄우고, 종료되면 10초 뒤 재시작합니다.

## 사용
- 아무 메시지: 작업 지시. 같은 채널(스레드)에서는 이전 대화가 이어집니다. 작업마다 스레드를 열면 세션이 분리됩니다.
- `!new` 새 대화 · `!stop` 진행 중 작업 중지 · `!status` 상태 · `!help`
- 작업은 한 번에 하나만 실행됩니다(화면이 하나라서).

## 알려진 문제: Claude Code 2.1.347+ 가 proot에서 `-p` 모드로 죽음
`panic: malloc: pointer is not the start of an allocated block` (Bun 1.5.0)으로 시작 1~2초 만에 종료됩니다. 대화형 실행은 정상이고, 2.1.346 이하는 `-p`도 정상입니다(2026-12-16 확인, 2.1.348도 재현).
봇 전용으로 이전 버전을 따로 설치해 고정하세요:
```
npm install --prefix /opt/claude-pinned @anthropic-ai/claude-code@2.1.346
echo "CLAUDE_BIN=/opt/claude-pinned/node_modules/.bin/claude" >> .env
echo "DISABLE_AUTOUPDATER=1" >> .env
```

## 보안
- `ALLOWED_USER_ID` 한 명의 메시지만 처리하고 나머지는 무시합니다.
- Claude Code에는 `mcp__phone` 도구만 허용합니다(`ALLOWED_TOOLS`). 셸·파일 도구는 비대화식 모드에서 자동 거부됩니다.
- 시스템 프롬프트로 결제·송금·보안 설정 변경을 금지하고, 메시지 전송 같은 되돌릴 수 없는 동작은 실행 전에 확인을 요청하게 합니다. 다만 프롬프트 지시는 완벽한 차단이 아니므로 공기계에는 결제 수단·중요 계정을 두지 마세요.
- 진행 표시에서 `type_text` 입력 내용은 길이만 보여줍니다.
- `.env`, `sessions.json`은 커밋하지 않습니다.
