# 명세: LG V50S 듀얼 스크린 타오바오 실시간 번역기 (1차 MVP)

앱이 지켜야 할 요구사항이다.

- 대상 기기: LG V50S (LM-V510N, 듀얼 스크린, 순정 Android 12, 비루팅)
- 오른쪽(메인 화면): 사용자가 타오바오 등 원본 중국어 앱을 평소대로 조작
- 왼쪽(듀얼 스크린): 번역기 앱을 독립 `Activity`로 띄우고, 메인 화면을 캡처해 중국어 OCR + 한국어 번역 + 원화 환산 가격 표시
- Android Studio 없이 Gradle CLI + adb로 빌드·설치·테스트

## 1. 프로젝트 설정
- Kotlin, Gradle Kotlin DSL, `compileSdk = 34`, `minSdk = 29`, `targetSdk = 33`
- 매니페스트에 `android:resizeableActivity="true"`
- `Presentation` 대신 일반 독립 `Activity`. 오른쪽에서 타오바오를 조작해도 번역기가 닫히지 않아야 한다.

## 2. 메인 화면 고정 캡처 (`MediaProjection` + `ForegroundService`)
- `foregroundServiceType="mediaProjection"` 선언, 상시 알림 유지
- 항상 `DisplayManager.getDisplay(Display.DEFAULT_DISPLAY)`에서 해상도와 density를 읽어 `VirtualDisplay` + `ImageReader`를 만들고 세션 유지
- 상단 상태바에 캡처 중인 해상도와 프레임 수신 상태(정상/대기)를 작게 표시(캡처 대상이 잘못 잡히는 예외 디버깅용)

## 3. 스크롤 정지 감지 자동 번역 (`FrameDiffMonitor`)
- 발열·배터리 절약을 위해 매초 OCR 금지
- 자동 번역 ON일 때 400~500ms 간격으로 프레임을 `64x64` 그레이스케일로 축소해 직전 프레임과 평균 픽셀 차이(MAD) 계산
- `IDLE` → (움직임 감지) `MOVING` → (약 600ms 이상 변화 없음) `SETTLING` → 딱 1회 OCR + 번역 → `IDLE`
- 자동 번역 OFF일 때도 [번역] 버튼으로 현재 화면을 번역할 수 있고, 연타 시 중복 실행 방지

## 4. OCR + 번역 엔진 + 용어 사전
- OCR: `com.google.mlkit:text-recognition-chinese`. 한자가 전혀 없는 순수 기호·숫자 블록은 제외하되 가격 패턴이 있는 블록은 유지
- `TranslatorEngine` 인터페이스 `suspend fun translateBatch(texts: List<String>): List<String>` (향후 Gemini/DeepL 교체용)
- 기본 구현 `MlKitTranslatorEngine` (`com.google.mlkit:translate`, ZH→KO, 오프라인 모델 자동 다운로드 및 진행률 표시)
- `assets/taobao_glossary.json`: 쇼핑 용어 25~30개 이상, 번역 전후 치환·보정. 필수 항목:
  包邮→무료배송, 拍下→주문하기, 券后→쿠폰적용가, 现货→즉시발송, 预售→예약판매, 均码→프리사이즈, 运费险→반품보험, 满减→금액대별할인, 官方立减→공식즉시할인, 定金→예약금, 尾款→잔금, 七天无理由→7일무조건반품, 领券→쿠폰받기, 已售→판매량, 好评→호평, 尺码→사이즈

## 5. 선택형 AI 번역 (기본 꺼짐)
- **AI 고품질 번역** 스위치는 기본 꺼짐입니다. 서비스를 고르고 API 키를 저장한 뒤 **동의**를 눌러야 켜지며, 동의 전에는 스위치가 켜지지 않습니다 (`SettingsDialog.kt`, `SettingsStore.kt`의 `aiEnabled` 기본 `false`).
- 서비스는 Gemini, Claude, DeepSeek, OpenAI, OpenRouter, Qwen, Mistral, Groq 중 고르고, API 키는 Android Keystore의 AES-256-GCM으로 암호화해 폰에 저장하며 모델은 설정별로 저장합니다 (`SettingsDialog.kt`, `SecretStore.kt`). **[연결 시험]** 으로 연결과 키를 확인합니다.
- **보내는 것은 OCR로 읽은 글자뿐**입니다. 캡처 이미지나 스크린샷 파일은 보내지 않습니다. 원문에서 전화번호·카드번호·이메일·주문번호 같은 개인정보를 `⟦1⟧` 같은 자리표시자로 가린 뒤 보내고, 응답에서 원래 값으로 되돌립니다 (`AiProtocol.kt`, `PiiMasker.kt`). 띄어쓰기나 줄표가 특이한 번호는 가리지 못할 수 있습니다. 요청 본문에는 번역할 항목, 같은 화면의 주변 문맥, 앞서 쓴 주제, 매칭된 용어집 짝만 담고 이미지 필드는 두지 않습니다 (`AiProtocol.kt`).
- 폰 기본 번역이 먼저 나오고 AI 답이 오면 그 문구로 바뀝니다. 키 오류·한도 초과·연결 실패면 폰 번역이 그대로 보입니다. **자동 번역에도 사용**을 끄면 [번역]을 누를 때만 AI를 씁니다 (`AiTranslationCoordinator.kt`, `SettingsDialog.kt`).
- 서비스에 따라 쓴 만큼 요금이 나올 수 있습니다.

## 6. CNY → KRW 환산 배지
- `¥128`, `￥99.5`, `128元`, `RMB 50` 등을 정규식으로 추출
- 환율은 설정에서 변경(`SharedPreferences`, 기본 `195.0`원/위안). 번역문 옆에 `(약 24,960원)` 형태로 표시

## 7. UI
- 화면 위에 떠 있는 둥근 **[번역]** 버튼 하나가 시작점입니다. 짧게 누르면 번역을 시작하고, 길게 누르면 설정이 열립니다. 버튼은 끌어서 옮길 수 있습니다. 상단 컨트롤 바는 없습니다 (`MainActivity.kt`의 `setupFloatingButton()`).
- 버튼 글자와 테두리 색은 상태를 보여 줍니다. 글자는 **번역**(아직 번역한 화면 없음), **폰 번역**(폰 기본 번역 완료), **Gemini 번역** 등(AI 번역 완료)이고, 테두리는 주황(메인 화면 대기), 초록(캡처 중), 파랑(AI 대기)입니다. 번역 결과가 나온 뒤 3초 동안 만지지 않으면 투명도 0.45로 흐려지고, 만지면 1.0으로 돌아옵니다. 설정 창이 열려 있거나, 번역 중이거나, AI를 기다리는 동안에는 흐려지지 않습니다 (`MainActivity.kt`).
- 설정 대화상자에는 캡처 시작/중지, 자동 번역(스크롤 정지), 보기(오버레이/목록), **번역 글자 크기(작게/보통/크게, 기본 보통)**, 위안화 환율, 오프라인 모델 상태/재다운로드, AI 서비스·키·모델·동의·연결 시험이 있습니다 (`SettingsDialog.kt`, `SettingsStore.kt`).
- 오버레이 모드 `ZoomableOverlayView`: 캡처 비트맵 위에 고대비 라운드 박스로 한국어 표시. 인접 라인을 문단 단위로 병합. 좁은 박스도 최소 가독 폰트 크기를 보장하도록 너비 보정. `ScaleGestureDetector` + `GestureDetector`로 핀치 줌 1x~4x, 드래그 이동, 더블 탭 원배율 복구. 박스 탭 시 [원문 / 번역문 / 환산 가격 / 클립보드 복사] 팝업
- 목록 모드: 카드 리스트. 가격 항목은 원화 배지 강조, 카드 탭 시 한국어/중국어 복사

## 8. 완료 절차
1. 환경 점검·설치 2. 프로젝트 생성 3. `scripts/gw.sh assembleDebug` 성공까지 수정
4. `adb devices` 확인 후 연결되어 있으면 `adb install -r app/build/outputs/apk/debug/app-debug.apk`
5. 최초 테스트 조작 순서를 4~5줄로 정리
