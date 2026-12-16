# Phone MCP (SubPhone_LLM_MCP)

안 쓰는 안드로이드 폰(공기계)을 **MCP 서버**로 만들어, 같은 네트워크(또는 Tailscale)에 있는 Claude Code·Claude Desktop이
폰 화면을 읽고 탭·입력·스크롤·앱 실행을 할 수 있게 하는 앱입니다. PC 연결이나 adb 없이 폰 앱 하나로 동작합니다.

```
Claude Code / Desktop ──HTTP POST /mcp (Bearer 토큰)──▶ 폰 앱(Ktor 서버) ──▶ 접근성 서비스 ──▶ 화면 읽기·조작
```

- 대상: Galaxy S22+ 이상 (Android 14~16). 최소 Android 11(API 30).
- 전송: MCP Streamable HTTP, `POST http://<폰IP>:8765/mcp`, JSON 응답. MCP 2026-07-28 스펙과 2025-11-25/06-18/03-26 클라이언트를 모두 지원합니다.

## MCP 도구

| 도구 | 설명 |
|---|---|
| `get_screen(include_bounds?)` | 현재 앱 패키지 + 번호가 붙은 압축 UI 트리 |
| `screenshot(max_width=720)` | JPEG 이미지 + 화면 좌표로 바꾸는 배율 |
| `tap(id \| x,y)` | 요소 클릭(안 되면 중앙 좌표 제스처) |
| `long_press(id \| x,y, duration_ms=800)` | 길게 누르기 |
| `type_text(text, id?, clear=true, submit=false)` | 텍스트 입력(한글 가능), submit이면 엔터/검색 |
| `swipe(x1,y1,x2,y2, duration_ms=300)` | 스와이프 |
| `scroll(direction, id?)` | up/down/left/right 스크롤 |
| `press_key(key)` | back, home, recents, notifications, quick_settings |
| `open_app(name_or_package)` | 앱 이름(한글·부분일치) 또는 패키지명으로 실행 |
| `list_apps(query?)` | 실행 가능한 앱 목록 |
| `wait(ms ≤ 10000)` | 대기 |
| `device_info()` | 배터리·화면 상태·해상도·안드로이드 버전·모델 |
| `lock_screen()` | 화면 끄고 잠금 (다음 화면 도구가 자동으로 다시 켬, 스와이프·잠금 없음일 때) |
| `keep_screen_on(on=true)` | 화면 켜고 꺼지지 않게 유지 / `on=false`로 해제 (`lock_screen`도 해제) |

조작 도구(tap~open_app)는 화면이 안정될 때까지 기다린 뒤 갱신된 화면을 함께 돌려줍니다(`return_screen=false`로 끌 수 있음).
`get_screen` 출력 예:
```
[package: com.google.android.youtube]
[keyboard: shown]
[1] EditText hint="검색" (focused)
[2] Button "검색"
[3] View "인기 동영상 | 조회수 120만회" (clickable)
```
번호는 `get_screen`을 부를 때마다 새로 매겨집니다. 좌표는 모두 실제 화면 픽셀 기준입니다.

## 1. 빌드와 설치

**APK만 받아서 쓰려면:** GitHub Releases의 `PhoneMCP-<버전>.apk`를 폰에서 받아 설치하세요("출처를 알 수 없는 앱 설치" 허용 필요). 직접 빌드하려면 아래 순서대로 합니다.

필요한 것: JDK 17+, Android SDK(platform 37, build-tools 36). Windows 기준입니다.

```powershell
git clone https://github.com/Kim-qjaJ/SubPhone_LLM_MCP
cd SubPhone_LLM_MCP
# local.properties 에 SDK 경로 지정 (Android Studio 기본 위치 예시)
"sdk.dir=C\:\\Users\\<사용자>\\AppData\\Local\\Android\\Sdk" | Out-File -Encoding ascii local.properties
.\gradlew.bat assembleDebug
```

APK는 `app\build\outputs\apk\debug\app-debug.apk`에 생깁니다. 설치 방법은 둘 중 하나입니다.
- USB 디버깅을 켜고 `.\gradlew.bat installDebug` (또는 `adb install -r app-debug.apk`)
- APK를 폰으로 옮겨 파일 앱에서 설치("출처를 알 수 없는 앱 설치" 허용 필요)

## 2. 권한 설정 (앱의 "권한" 카드에서 바로가기 제공)

### 2-1. 제한된 설정 허용 → 접근성 켜기
Play 스토어 밖에서 설치한 앱은 접근성 스위치가 회색으로 막혀 있습니다. 순서대로 진행하세요.
1. 설정 > 애플리케이션 > **Phone MCP** > 우상단 **⋮** > **제한된 설정 허용**
   (메뉴가 안 보이면 접근성에서 Phone MCP를 한 번 눌러 "제한된 설정" 안내를 띄운 뒤 다시 시도)
2. 설정 > 접근성 > 설치된 앱 > **Phone MCP** > 사용

### 2-2. 알림
서버 실행 중 상주 알림(IP와 중지 버튼)을 보려면 허용합니다.

### 2-3. 배터리 최적화 제외 (삼성 필수)
삼성은 백그라운드 앱을 적극적으로 종료합니다. 아래를 모두 해 두세요.
- 앱의 "제외 요청" 버튼으로 배터리 최적화 제외
- 설정 > 애플리케이션 > Phone MCP > 배터리 > **제한 없음**
- 설정 > 배터리 > 백그라운드 사용 제한 > **절전 예외 앱**에 Phone MCP 추가 ("사용하지 않는 앱을 절전 상태로 전환"도 끄는 것을 권장)

### 2-4. 근처 기기(로컬 네트워크)
Android 16부터 단계적으로 도입되는 로컬 네트워크 보호가 적용되면, LAN·Tailscale에서 들어오는 연결을 받는 데 이 권한이 필요합니다. 미리 허용해 두세요.

### 2-5. 상시 구동 권장 설정
- 화면은 꺼 두어도 됩니다: 화면을 읽거나 조작하는 도구가 호출되면 앱이 화면을 켜고 잠금 화면을 넘깁니다. 화면을 계속 켜 두면 OLED 번인 위험이 있으니 "충전 중 화면 켜짐 유지"는 권하지 않습니다.
- 배터리 > **배터리 보호**(최대 충전 80~85%): 상시 충전 시 배터리 수명 보호. One UI 버전에 따라 메뉴 이름이 다릅니다.
- 화면 잠금 방식 **스와이프** 또는 **없음**: PIN·패턴·비밀번호 잠금은 자동으로 해제할 수 없습니다(안드로이드 보안 정책).

## 3. 서버 켜기
앱에서 서버 스위치를 켜면 `0.0.0.0:8765`가 열립니다(포트는 앱에서 변경 가능, 서버가 꺼져 있으면 포트를 열지 않음).
연결 정보 카드에 Tailscale(100.x)·Wi-Fi 주소, 인증 토큰(기본 가림), `claude mcp add` 명령 복사 버튼이 있습니다.
"부팅 시 자동 시작"을 켜면 재부팅 후 잠금 해제될 때 서버가 다시 켜집니다.

## 4. Claude Code 등록

```bash
claude mcp add --transport http phone http://<폰IP>:8765/mcp --header "Authorization: Bearer <토큰>"
```
앱의 "claude mcp add 명령 복사" 버튼으로 IP와 토큰이 채워진 명령을 그대로 복사할 수 있습니다. 확인은 `claude mcp get phone`으로 합니다.

## 5. Claude Desktop 등록 (mcp-remote 브리지)

Claude Desktop의 커스텀 커넥터는 LAN의 `http://` 주소에 바로 붙지 못할 수 있습니다. 그럴 때는 stdio 브리지인
[mcp-remote](https://github.com/geelen/mcp-remote)를 씁니다(Node.js 필요).
Claude Desktop > 설정 > 개발자 > 구성 편집(`claude_desktop_config.json`)에 다음을 추가합니다.

```json
{
  "mcpServers": {
    "phone": {
      "command": "npx",
      "args": [
        "-y", "mcp-remote",
        "http://<폰IP>:8765/mcp",
        "--allow-http",
        "--transport", "http-only",
        "--no-oauth",
        "--header", "Authorization:${AUTH_HEADER}"
      ],
      "env": { "AUTH_HEADER": "Bearer <토큰>" }
    }
  }
}
```
각 옵션의 이유는 다음과 같습니다.
- `--allow-http`: https가 아닌 주소를 허용합니다. 신뢰하는 사설망(Tailscale·집 Wi-Fi)에서만 쓰세요.
- `--transport http-only`: 이 서버는 SSE를 지원하지 않습니다.
- `--no-oauth`: 고정 토큰 서버이므로, 401을 받았을 때 OAuth 브라우저 창이 뜨지 않게 합니다.
- **Windows 헤더 공백 문제:** Claude Desktop(Windows)은 `args` 안의 공백을 제대로 넘기지 못합니다. 그래서 `Authorization:${AUTH_HEADER}`처럼 콜론 뒤에 공백 없이 쓰고, 공백이 들어간 값(`Bearer ...`)은 `env`에 넣습니다.

## 6. 동작 확인 (curl)

```bash
TOKEN=<토큰>; URL=http://<폰IP>:8765/mcp
# 구버전 방식 initialize
curl -s $URL -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"curl","version":"1"}}}'
# 도구 목록
curl -s $URL -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -H "MCP-Protocol-Version: 2025-11-25" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'
# 2026-07-28 방식
curl -s $URL -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -H "MCP-Protocol-Version: 2026-07-28" -H "Mcp-Method: server/discover" \
  -d '{"jsonrpc":"2.0","id":3,"method":"server/discover","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}}}'
```
토큰이 없거나 틀리면 401, 브라우저에서 온 낯선 도메인 Origin은 403, GET은 405를 돌려줍니다.

## 7. PC 없이 쓰기: 공기계 안의 Claude Code + 디스코드 봇
공기계의 Termux 안에 Ubuntu(proot-distro)와 Claude Code를 설치하면, `http://127.0.0.1:8765/mcp`로 이 서버에 붙어 폰 혼자 동작합니다(Termux는 GitHub 버전 사용, Android 공식 지원 환경은 아님).
앱의 **PC 없이 쓰기** 카드가 Termux 설치부터 안내하고, Termux에 붙여넣을 설치 명령(`setup/install.sh`)을 복사해 줍니다. 스크립트가 Ubuntu, Claude Code, 봇, 부팅 자동 실행까지 설치합니다.
메인폰 디스코드에서 지시를 보내는 봇은 [`bot/`](bot/README.md)을 참고하세요.

## 8. 다른 MCP 클라이언트 (Gemini·GPT)
서버는 표준 Streamable HTTP + Bearer 토큰이라 Claude 외 클라이언트도 붙습니다.
- **Antigravity CLI (Gemini)**: `agy mcp add --type http --header "Authorization: Bearer <토큰>" phone http://<폰IP>:8765/mcp`
- **Codex CLI (GPT)**: `codex mcp add phone --url http://<폰IP>:8765/mcp --bearer-token-env-var PHONE_MCP_TOKEN` 후 환경 변수 `PHONE_MCP_TOKEN`에 토큰
- **Gemini CLI**(구버전, Antigravity로 대체됨): `~/.gemini/settings.json`의 `mcpServers.phone = {"httpUrl": "...", "headers": {"Authorization": "Bearer $PHONE_MCP_TOKEN"}}`
디스코드 봇에서 AI를 바꾸는 방법은 [`bot/README.md`](bot/README.md)의 "다른 AI 쓰기"를 참고하세요.

## 보안
- **Tailscale 사용을 권장합니다.** 폰과 PC를 같은 tailnet에 넣고 100.x 주소로 접속하세요.
- **포트를 인터넷에 직접 열지 마세요**(공유기 포트포워딩 금지). 이 서버는 폰 전체를 조작할 수 있고, 통신은 암호화되지 않은 HTTP입니다.
- 모든 요청은 Bearer 토큰(32바이트 난수, Android Keystore AES-GCM으로 암호화 저장, 상수 시간 비교)이 필요합니다. 유출이 의심되면 앱에서 재생성하세요.
- Origin 헤더가 있으면 IP 주소나 localhost일 때만 허용합니다(DNS rebinding 방지).
- 요청 로그에는 `type_text` 입력 내용을 남기지 않고 길이만 기록합니다.

## 알려진 제한
- **FLAG_SECURE 화면**(은행·결제·DRM 영상·일부 비밀번호 화면)은 스크린샷이 거부되거나 검게 나옵니다.
- **게임, 캔버스, 일부 WebView·Flutter 앱**은 접근성 트리가 빈약합니다. `screenshot`과 좌표 `tap(x,y)`를 쓰세요.
- **삼성 인터넷(브라우저)은 웹페이지 본문을 접근성 서비스에 노출하지 않습니다**(툴바만 보임). 웹 작업은 **Chrome**을 권장합니다. Chrome은 페이지 내용이 트리에 모두 나옵니다.
- PIN·패턴·비밀번호 잠금은 해제할 수 없습니다. 꺼진 화면과 스와이프 잠금은 자동으로 깨워서 넘깁니다. 작업 중 화면 꺼짐 시간이 지나 꺼지면 다음 도구 호출 때 다시 켭니다.
- 시스템이 스크린샷 간격을 제한하므로, 연속 호출은 최소 1초 간격으로 처리됩니다.
- 삼성 기기에서 절전 예외 설정이 없으면 서버가 종료될 수 있습니다(2-3 참고).

## 개발
빌드·테스트 명령과 패키지 구조는 [CLAUDE.md](CLAUDE.md)를 참고하세요.
```powershell
.\gradlew.bat testDebugUnitTest   # JVM 단위 테스트
.\gradlew.bat lintDebug
.\gradlew.bat assembleRelease     # 배포용 APK. 서명은 루트의 keystore.properties(커밋 안 함)에서 읽음
```
`keystore.properties` 형식: `storeFile=`, `storePassword=`, `keyAlias=`, `keyPassword=`. 이 파일과 키스토어를 잃어버리면 같은 앱으로 업데이트를 배포할 수 없으니 따로 백업하세요.
