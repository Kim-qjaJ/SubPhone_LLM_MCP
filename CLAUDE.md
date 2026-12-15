# Phone MCP — 작업 가이드

안드로이드 폰 자체가 MCP 서버(Streamable HTTP, `POST /mcp`)가 되어 LLM이 접근성 서비스로 화면을 읽고 조작하는 앱.
대상 기기: Galaxy S22+ 이상 (Android 14~16, One UI). minSdk 30, compile/targetSdk 37.

## 빌드 / 테스트 (Windows, PowerShell)
```
.\gradlew.bat assembleDebug          # APK: app\build\outputs\apk\debug\app-debug.apk
.\gradlew.bat testDebugUnitTest      # JVM 단위 테스트 (기기 불필요)
.\gradlew.bat lintDebug
.\gradlew.bat installDebug           # adb 연결 기기에 설치
```
SDK 경로는 `local.properties`(커밋 안 함). JDK 17+ 필요(현재 21).

## 패키지 구조 (`com.github.kimqjaj.phonemcp`)
- `core/` — **안드로이드 import 금지**, 전부 JVM 테스트 대상
  - `jsonrpc/` 에러 코드·응답 빌더 · `mcp/` McpProtocol(버전 협상·헤더 검증·디스패치), 모델
  - `tools/` 도구 스키마(ToolSchemas), 인자 파서(Args), PhoneTools(도구 → DeviceController), DeviceController 인터페이스
  - `tree/` UiNode 인터페이스, TreeSerializer(압축 트리), SnapshotRegistry(번호→노드)
  - `apps/` AppMatcher · `security/` 토큰 비교, Origin 검증 · `log/` RequestLog · `net/` IP 분류
- `server/` Ktor CIO 라우팅(인증 401 → Origin 403 → 405 → 프로토콜)
- `accessibility/` PhoneAccessibilityService(얇은 서비스) + AccessibilityBridge(싱글턴) + AndroidDeviceController(실제 조작)
- `service/` McpServerService(FGS specialUse, 락, 알림), BootReceiver
- `data/` TokenStore(Keystore AES-GCM), AppSettings · `ui/` Compose 메인 화면 · `PhoneMcpApp` AppGraph(싱글턴 묶음)

## MCP 프로토콜 메모
- dual-era: `_meta["io.modelcontextprotocol/protocolVersion"]`가 있으면 2026-07-28 규칙(무상태, `MCP-Protocol-Version`/`Mcp-Method`/`Mcp-Name` 헤더 필수, `server/discover`, `resultType`),
  없거나 `initialize`면 구버전(2025-11-25/06-18/03-26). 세션 ID는 발급하지 않음. 응답은 항상 `application/json`, GET/DELETE는 405.
- 도구 실행 오류는 JSON-RPC 에러가 아니라 `isError: true` 결과로. 사용자에게 보일 오류는 `ToolException`을 던진다.

## 작업 규칙
- 순수 로직은 `core/`에 두고 테스트를 함께 추가. 새 도구 = ToolSchemas + PhoneTools + DeviceController(+ Fake) + 테스트.
- `type_text`의 입력 내용은 로그·결과 메시지에 남기지 않는다(길이만).
- 커밋은 기능 단위, 메시지는 한국어로 짧게. 빌드/테스트가 깨진 상태로 커밋하지 않는다. push는 사용자 확인 후.
- PowerShell 5.1의 `Get-Content`/`Set-Content`는 BOM 없는 UTF-8을 깨뜨린다(한글 소스). 파일 편집은 에디터 도구로.
