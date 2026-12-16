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

## 자동 설치 (권장)
Phone MCP 앱의 **PC 없이 쓰기** 카드에서 순서대로 진행하면 됩니다. Termux에서 아래 한 줄을 실행해도 같습니다.
```
curl -fsSL https://raw.githubusercontent.com/Kim-qjaJ/SubPhone_LLM_MCP/main/setup/install.sh -o ~/phone-setup.sh && bash ~/phone-setup.sh
```
`setup/install.sh`가 하는 일:
- Ubuntu(proot-distro), Node.js, Claude Code 2.1.350(고정, 자동 업데이트 끔)을 설치합니다.
- 봇과 실행·부팅 스크립트를 설치합니다.
- 디스코드 봇 토큰과 MCP 토큰을 묻고 MCP 서버를 등록합니다. 토큰은 서버에 실제로 연결해서 확인합니다.

다시 실행해도 기존 설정(.env, 등록, 로그인)은 유지됩니다. 끝나면 Claude 로그인(`proot-distro login ubuntu -- claude`)만 직접 하면 됩니다.

## 수동 설치 (Ubuntu 안에서)
```
apt-get install -y nodejs npm
cd /root/phone-agent-bot && npm install && npm test
bash configure.sh      # 토큰·사용자 ID 입력 → .env (권한 600)
npm start
```
### 재부팅 후 자동 실행 (Termux:Boot)
1. [Termux:Boot](https://github.com/termux/termux-boot/releases)를 Termux와 같은 출처(GitHub)에서 받아 설치하고, **한 번 실행**합니다(서명이 Termux와 같아야 함).
2. Ubuntu 안에서 `cp start-termux.sh termux-boot/start-phone-agent /sdcard/Download/` 후, Termux(Ubuntu 밖)에서
   ```
   cp /sdcard/Download/start-termux.sh ~/start-phone-agent.sh
   mkdir -p ~/.termux/boot && cp /sdcard/Download/start-phone-agent ~/.termux/boot/ && chmod +x ~/.termux/boot/start-phone-agent
   ```
3. Phone MCP 앱에서 **부팅 시 자동 시작**을 켭니다.
4. **Termux와 Termux:Boot 둘 다** 배터리 **제한 없음**으로 둡니다. 새로 설치한 Termux:Boot는 대기 버킷이 NEVER라서, 부팅 스크립트를 실행해도 Termux 서비스 시작이 막힙니다(실기기에서 확인). adb로는:
   ```
   adb shell dumpsys deviceidle whitelist +com.termux +com.termux.boot
   adb shell cmd appops set com.termux.boot RUN_ANY_IN_BACKGROUND allow
   adb shell am set-standby-bucket com.termux.boot active
   ```

One UI는 부팅 완료 신호를 1~2분 늦게 보내므로, 부팅 후 약 2분 뒤 봇이 뜹니다(S22+ 실측). 봇이 종료되면 10초 뒤 재시작합니다. 이미 실행 중이면 새로 띄우지 않습니다. 로그: `~/phone-agent-boot.log`.
손으로 띄울 때도 `bash ~/start-phone-agent.sh`를 쓰면 중복 실행이 막힙니다.

## 사용
- 아무 메시지: 작업 지시. 같은 채널(스레드)에서는 이전 대화가 이어집니다. 작업마다 스레드를 열면 세션이 분리됩니다.
- `!new` 새 대화 · `!stop` 진행 중 작업 중지 · `!status` 상태 · `!help`
- `!ai claude` / `!ai gemini` / `!ai codex`: 사용할 AI 바꾸기 (아래 "다른 AI 쓰기")
- `!mention on` / `!mention off`: 서버 채널에서는 봇을 멘션(또는 봇 메시지에 답장)한 메시지에만 반응 (기본 꺼짐). `!` 명령어와 DM은 멘션 없이도 받습니다.
- `!shot on` / `!shot off`: 작업이 끝날 때 화면 스크린샷 첨부 (기본 꺼짐, 설정은 `settings.json`에 저장) · `!screen`: 지금 화면 한 장
  - 스크린샷은 봇이 폰 MCP 서버를 직접 호출합니다. URL과 토큰은 Claude Code의 `phone` 등록(`~/.claude.json`)에서 읽고, `PHONE_MCP_URL`·`PHONE_MCP_TOKEN`으로 바꿀 수 있습니다. 은행 앱 같은 보안 화면은 찍히지 않습니다.
- `!autooff on` / `!autooff off`: 작업(또는 `!screen`)이 끝난 뒤 화면이 켜져 있으면 봇이 직접 끕니다 (기본 켜짐). 스크린샷을 첨부한 다음에 끕니다.
- `!awake on` / `!awake off`: 화면을 켜고 시간이 지나도 꺼지지 않게 둡니다. 켜 둔 동안에는 자동 끄기를 하지 않습니다. 봇이나 앱이 재시작되면 해제됩니다.
- `!steps on` / `!steps off`: 진행 메시지에 사용 중인 도구(🔧 tap…)를 표시할지 (기본 켜짐). 끄면 `⏳ 작업 중… (12초 · 3단계)`만 보입니다.
- `!model`: 지금 AI(`!ai`)가 쓸 수 있는 모델 목록을 번호와 함께 보여 줍니다 (Gemini는 `agy models`, GPT는 `codex debug models`에서 받아옴). `!model 3`처럼 번호로, 또는 `!model opus`처럼 이름으로 바꾸고, `!model default`로 되돌립니다. AI마다 따로 저장됩니다.
- 대화·질문처럼 폰 조작이 필요 없는 요청은 화면을 켜지 않고 답합니다.
- 작업은 한 번에 하나만 실행됩니다(화면이 하나라서).

## 다른 AI 쓰기: Gemini (Antigravity CLI), GPT (Codex CLI)
디스코드에서 `!ai gemini` / `!ai codex` / `!ai claude`로 바꿉니다(설정 유지, 대화는 AI마다 따로 이어짐). Gemini CLI는 2026-06에 Antigravity CLI(`agy`)로 대체되어 `agy`를 씁니다.

설치·등록 (Ubuntu 안에서, 한 번만):
```
curl -fsSL https://antigravity.google/cli/install.sh | bash      # → /root/.local/bin/agy
npm install -g @openai/codex
node register-other-clis.mjs     # Claude Code의 phone 등록(URL·토큰)을 agy와 codex에 복사
```
로그인 (직접 해야 함):
- Gemini: `agy` 를 한 번 실행 → 나온 구글 로그인 URL을 브라우저에서 열고 코드를 붙여넣기
- GPT: `codex login --device-auth` → 안내된 페이지에서 코드 입력 (ChatGPT 계정)

봇이 넘기는 옵션 (`.env`로 바꿀 수 있음):
| AI | 실행 파일 | 기본 추가 옵션 |
|---|---|---|
| gemini | `GEMINI_BIN` (기본 `agy`) | `GEMINI_ARGS="--dangerously-skip-permissions --sandbox"` |
| codex | `CODEX_BIN` (기본 `codex`) | `CODEX_ARGS="--sandbox read-only -c mcp_servers.phone.default_tools_approval_mode=\"approve\" -c features.shell_tool=false"` |

- `agy`는 도구별 허용 목록 옵션이 없어 권한 확인을 끄고(`--dangerously-skip-permissions`) 터미널 제한(`--sandbox`)을 켭니다. Claude처럼 폰 도구만 허용하는 강제 장치가 아니므로, 공기계에는 중요한 데이터를 두지 마세요.
- Codex 옵션의 `default_tools_approval_mode`, `features.shell_tool`은 문서 요약 기준이며 아직 실기기에서 확인하지 못했습니다. 동작이 다르면 `CODEX_ARGS`를 조정하세요.
- 시스템 지시(결제 금지 등)는 두 CLI 모두 별도 옵션이 없어 첫 메시지 앞에 붙여 보냅니다.
- 로그인 전에 `agy`를 고르면 로그인 대기로 멈춰 있다가 시간 초과(기본 10분)로 끝납니다. 그럴 땐 `!stop`.
- 공기계(proot)에서 `agy` 1.5.31, `codex` 0.177.4 모두 실행됨을 확인(2026-12-16, 로그인 전 단계까지).

## Claude Code 버전 고정
proot에서는 Claude Code 업데이트가 봇을 갑자기 멈추게 할 수 있습니다. 2.1.347~2.1.348은 `-p` 모드에서
`panic: malloc: pointer is not the start of an allocated block` (Bun)으로 시작 1~2초 만에 죽었고, 2.1.349부터 다시 정상입니다
(공기계 S22+, proot 5.1.107.105에서 2026-12-17 확인: 2.1.350으로 stream-json + 폰 도구 호출까지 정상).
그래서 확인한 버전을 봇 전용으로 따로 설치하고 자동 업데이트를 끕니다. 새 버전은 시험해 본 뒤 올리세요:
```
npm install --prefix /opt/claude-pinned --save-exact @anthropic-ai/claude-code@2.1.350
echo "CLAUDE_BIN=/opt/claude-pinned/node_modules/.bin/claude" >> .env
echo "DISABLE_AUTOUPDATER=1" >> .env
```

## 보안
- `ALLOWED_USER_ID` 한 명의 메시지만 처리하고 나머지는 무시합니다.
- Claude Code에는 `mcp__phone` 도구만 허용합니다(`ALLOWED_TOOLS`). 셸·파일 도구는 비대화식 모드에서 자동 거부됩니다.
- 시스템 프롬프트로 결제·송금·보안 설정 변경을 금지하고, 메시지 전송 같은 되돌릴 수 없는 동작은 실행 전에 확인을 요청하게 합니다. 다만 프롬프트 지시는 완벽한 차단이 아니므로 공기계에는 결제 수단·중요 계정을 두지 마세요.
- 진행 표시에서 `type_text` 입력 내용은 길이만 보여줍니다.
- `.env`, `sessions.json`, `settings.json`은 커밋하지 않습니다.
