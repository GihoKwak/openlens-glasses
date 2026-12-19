<p align="center">
  <img src="docs/banner.png" alt="OpenLens 배너" width="100%" />
</p>

<p align="center">
  <a href="README.md">English</a> · <strong>한국어</strong>
</p>

<h1 align="center">OpenLens — HeyCyan 연동 AI 스마트 안경용 Gemini Live 앱</h1>

<h3 align="center">폰을 꺼내지 마세요. 지금 보고 있는 걸 그대로 묻고 귀로 바로 답을 듣습니다.</h3>

<p align="center">
  <strong>OpenLens</strong>는 <strong>HeyCyan 연동 AI 스마트 안경</strong>(BLE 제어 + Wi-Fi 카메라 듀얼칩)을 본인 <strong>Gemini Live API</strong>에 바로 물리는 오픈소스 안드로이드 앱입니다.<br/>
  중간 서버도, 월 구독료도 없습니다. 폰을 주머니에 둔 채 눈앞 질문, 1fps 실시간 시야, 동시통역, 폰 제어까지 바로 씁니다. (제작: <strong>나아가자 · Hyeok Yoo</strong>)
</p>

<p align="center">
  <a href="https://github.com/hyeok-yoo/openlens-glasses/releases"><img src="https://img.shields.io/github/v/release/hyeok-yoo/openlens-glasses?style=for-the-badge&color=007AFF" alt="Release" /></a>
  <img src="https://img.shields.io/badge/Android-10%2B-34C759?style=for-the-badge&logo=android&logoColor=white" alt="Android 10+" />
  <img src="https://img.shields.io/badge/Kotlin-Compose-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin Compose" />
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache_2.0-blue?style=for-the-badge" alt="Apache-2.0" /></a>
  <a href="https://github.com/hyeok-yoo/openlens-glasses/stargazers"><img src="https://img.shields.io/github/stars/hyeok-yoo/openlens-glasses?style=for-the-badge&color=F59E0B" alt="Stars" /></a>
  <a href="https://github.com/sponsors/hyeok-yoo"><img src="https://img.shields.io/badge/Sponsor-hyeok--yoo-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white" alt="Sponsor" /></a>
</p>

<p align="center">
  <a href="#ai-안경-실제로-어디에-쓰나요">어디에 쓰나요</a> ·
  <a href="#만든-이유">만든 이유</a> ·
  <a href="#주요-기능">주요 기능</a> ·
  <a href="#1분-시작하기">1분 시작하기</a> ·
  <a href="#동작-방식">동작 방식</a> ·
  <a href="#개인정보-및-api-데이터-안내">개인정보 · API 안내</a> ·
  <a href="#자주-묻는-질문">FAQ</a>
</p>

---

## AI 안경, 실제로 어디에 쓰나요?

*"그냥 폰 꺼내서 Gemini 켜면 되는 거 아닌가요?"* 스마트 안경을 보여 주면 만나는 사람마다 이 질문부터 합니다.

차이는 기능 목록보다 **마찰**에 있습니다. 주머니에서 폰을 꺼내 잠금을 풀고 카메라를 띄워 화면을 내려다보는 그 몇 초가 귀찮아서 하루에 열 번 궁금해도 아홉 번은 그냥 넘깁니다. 안경은 고개를 든 채 두 손을 계속 쓰면서 다리 버튼 한 번이나 말 한마디로 바로 묻고 오픈이어 스피커로 답을 듣습니다. 이어폰처럼 귀를 막지 않아 주변 소리도 그대로 들립니다.

- **두 손이 묶여 있을 때 (요리 · 조립 · 작업):** 양손에 양념이나 기름이 묻은 채 프라이팬을 보며 *"이 정도면 뒤집어도 돼? 3분 타이머 맞춰 줘"*라고 말합니다. 가구 조립이나 PC·자전거 정비 중에 헷갈리는 부품이 나오면 *"실시간 화면 켜 줘"* 한마디로 시야를 공유하며 바로 안내를 받습니다.
- **해외여행과 외국어 식당:** 메뉴판에 번역 앱 카메라를 들이대는 대신 그냥 바라보며 *"여기서 안 맵고 대표 메뉴가 뭐야?"*라고 묻습니다. 현지 가이드나 점원 말을 들을 때는 동시통역 모드를 켜 두면 귀로 한국어가 바로 흘러들어옵니다. 양손에 짐을 든 채 *"숙소까지 걸어가는 길 안내해 줘"*라고 하면 주머니 속 폰에서 지도가 열립니다.
- **마트 · 약국 · 쇼핑:** 성분표 글씨가 작거나 비슷한 제품 두 개를 양손에 들고 고민될 때 *"둘 중에 당류 적고 가성비 좋은 게 뭐야? 온라인 가격도 찾아봐"*라고 묻습니다. 눈앞 사진을 보고 실시간 웹 검색까지 한 번에 이어서 답합니다.
- **전시회 · 박물관 · 낯선 동네 산책:** 오디오가이드를 빌리거나 QR을 찍을 필요 없이 작품이나 건물 앞에서 *"저 작가 특징이 뭐야? 왜 저렇게 그렸어?"* 하고 궁금한 만큼 꼬리 질문을 던집니다. 기억해 두고 싶은 장면이나 안내판은 *"이 사진 보관해 줘"* 한마디로 갤러리에 저장합니다.
- **강의실 · 회의실 · 이동 중 메모:** 화이트보드나 포스터 일정표를 보며 *"저 날짜 캘린더에 넣어 줘"*, *"핵심만 메모해 둬"*라고 시킵니다. 우산을 쓰거나 짐을 든 날에는 *"다음 곡 넘겨"*, *"손전등 켜 줘"*, *"집까지 네이버지도 켜 줘"*처럼 폰 조작도 말로 끝냅니다. 걸으면서 정리한 생각은 앱 기록 탭에 텍스트와 사진으로 남아 나중에 그 대화방을 열어 이어서 대화할 수 있습니다.

---

## 만든 이유

안경 하드웨어는 가볍고 쓸 만한데 기본 앱은 음성과 사진이 제조사 서버를 거치고 AI 모델도 고정돼 있어 대화 호흡이 자주 끊깁니다. 길 안내나 타이머 같은 폰 기능과도 따로 놀고요. 직접 써 보면서 *"안경에 내 Gemini Live 키를 바로 물려 쓰면 딱 원하는 대로 굴러가겠다"*는 생각에서 만들었습니다.

| | 기본 안경 앱 | OpenLens (BYOK) |
|---|---|---|
| **데이터 경로** | 안경 → 폰 → 제조사 서버 | 안경 → 폰 → 본인 Gemini API 직결 |
| **음성 대화** | 단발 질의 위주 | `gemini-live-1` / `gemini-4-live` 양방향 실시간 대화 |
| **시각 질문** | 수동 촬영·대기 | 말로 자동 스냅샷 + 필요할 때만 1fps 실시간 화면 |
| **동시통역** | 별도 진입 | `gemini-4-live-translate`로 귀에 바로 통역 |
| **폰 제어** | 미지원 | 길 안내·타이머·알람·손전등·미디어·메모·전화/문자 |
| **대화 기록** | 계정 종속 | 폰 내부 로컬 저장, 이전 대화방 이어서 대화 가능 |

> **기본 안경 앱과의 공존:** OpenLens는 초기 페어링이나 펌웨어 업데이트(OTA), 제조사 인증을 대체하지 않습니다. 전원 켤 때마다 잠금 해제가 필요한 최신 펌웨어에서는 기본 안경 앱을 한 번 연결해 잠금을 푼 뒤 최근 앱에서 닫고 OpenLens를 쓰면 충돌 없이 그대로 동작합니다.

---

## 주요 기능

- **실시간 음성 AI (`gemini-live-1` · `gemini-4-live`):** 안경 BLE Opus 마이크와 오픈이어 스테레오(A2DP) 출력을 유지하면서 말 끊기·울림 방지까지 처리합니다. `gemini-live-1`을 기본으로 쓰고 연결이 막히면 `gemini-4-live`로 자동 전환합니다.
- **눈앞 보고 묻기:** *"지금 내 앞에 뭐야?"*라고 묻거나 안경 뒤 버튼을 2번 누르면 스냅샷(`960×720`)을 찍어 바로 답해 줍니다. 방금 본 사진은 *"이 사진 보관해 줘"*로 갤러리에 영구 저장할 수 있습니다.
- **실시간 화면 함께 보기 (1fps 고화질):** *"실시간 화면 켜 줘"*라고 말하면 Wi-Fi Direct로 `1600×1200` 영상을 받아 보면서 대화합니다. *(펌웨어 제약으로 실시간 영상 중에는 안경 마이크가 잠겨 폰 마이크를 사용합니다. 안경 마이크를 유지하고 싶으면 고급 설정에서 연속 사진 모드로 바꿀 수 있습니다.)*
- **실시간 동시통역 (`gemini-4-live-translate`):** 홈 상단에서 `실시간 통역`만 고르면 외국어를 귀로 바로 들려줍니다.
- **주머니 속 폰 제어:** 네이버지도·구글맵 길 안내, 타이머·알람, 손전등, 음악 재생/일시정지/볼륨, 메모·일정, 앱 열기, 전화·문자 작성 화면 열기까지 말로 실행합니다.
- **말로 대화 종료 & 조용한 모드:** 끝낼 때 *"대화 끝"*이라고 말하면 자연스럽게 종료됩니다. 도서관·지하철에서는 조용한 모드로 자막만 볼 수 있습니다.
- **안경 사진·영상 가져오기:** 안경에 찍어 둔 사진·영상·녹음을 갤러리(`Pictures/OpenLens`, `Movies/OpenLens`)로 바로 불러옵니다.
- **대기 배터리 0% 지향 & 무음 알림:** `CompanionDeviceManager`로 평소엔 꺼져 있다가 안경 전원이 켜질 때만 자동으로 연결됩니다. 상태바 알림을 조용히 숨기는 옵션도 지원합니다.
- **1분 첫 설정 & 앱 내 업데이트:** 첫 실행 시 안경 선택 → 구글 AI 스튜디오 원클릭 키 발급·붙여넣기 → 버튼 사용법까지 3단계로 안내합니다. 새 GitHub 릴리스가 나오면 앱 안에서 바로 확인하고 업데이트할 수 있습니다.

---

## 1분 시작하기

1. **APK 설치:** [Releases](https://github.com/hyeok-yoo/openlens-glasses/releases)에서 최신 APK를 받아 안드로이드 10 이상 기기에 설치합니다.
2. **앱 안의 3단계 가이드 따라 하기:**
   - **1단계:** 폰 블루투스 설정에서 안경을 연결한 뒤 목록에서 내 안경 선택
   - **2단계:** **구글에서 무료 API 키 받기**([Google AI Studio](https://aistudio.google.com/apikey)) → 키 복사 → 앱으로 돌아와 **붙여넣기**
   - **3단계:** 버튼 1번·2번·음성 명령 확인 후 시작
3. **최신 펌웨어(전원 켤 때 잠금 해제 필요) 사용 시:**
   - 안경 전원을 켠 뒤 **기본 안경 앱**을 열어 `연결됨` 확인
   - 최근 앱 목록에서 **기본 안경 앱을 위로 밀어 닫기** (안경 전원은 유지, 버튼 중복 반응 방지)
   - **OpenLens** 실행 → 안경 전원을 끌 때까지 하루 종일 그대로 사용

---

## 동작 방식

```mermaid
flowchart LR
    G["스마트 안경<br/>(BLE Opus + 카메라)"] <-->|"BLE GATT &<br/>Wi-Fi Direct P2P"| A["OpenLens Android<br/>(:core + Foreground Service)"]
    A <-->|"WSS (내 API 키 직결)"| L["Google Gemini Live API<br/>(gemini-live-1 / 4-live / translate)"]
    A --> D["로컬 대화 기록 &<br/>안드로이드 갤러리"]
```

- **클린 아키텍처 (`:core` + `:android`):** BLE 프레이밍(`0xBC` + CRC-16/MODBUS), 상태 머신, Live WebSocket 클라이언트는 안드로이드 의존성 없는 순수 Kotlin(`:core`)으로 분리했습니다. 프로토콜 명세는 [docs/protocol.md](docs/protocol.md)에 정리해 두었습니다.
- **독점 바이너리 미포함:** 제조사 `.aar`/`.so` 없이 안드로이드 표준 `MediaCodec`으로 RFC 6716 Opus 오디오를 디코딩합니다.
- **공식 파트너 확장 인터페이스:** 공개 저장소에는 어떤 벤더 서버 주소나 비공식 인증 코드도 포함하지 않고 추후 제조사 공식 파트너 SDK가 제공될 경우를 대비한 `TicketProvider` 인터페이스만 열어 두었습니다.

---

## 개인정보 및 API 데이터 안내

OpenLens는 **개발자 서버가 전혀 없습니다.** API 키는 Android Keystore(AES-256-GCM)로 기기 안에만 암호화 저장되고 대화 기록도 폰 내부에만 남습니다. 다만 대화 시 음성과 사진은 사용자가 입력한 본인 **Google Gemini API**로 직접 전송됩니다.

- **무료 API 티어 (Free Tier):** ZDR(데이터 미보관) 정책이 적용되지 않습니다. Google 약관상(유럽 EEA·영국·스위스 제외) 무료 티어로 보낸 **음성·사진·대화 내용이 Google 모델 개선 및 학습에 사용**되고 검토자가 열람할 수 있습니다. 주민번호·비밀번호·기밀 문서 등 민감한 정보는 비추거나 말하지 마세요.
- **유료 API 티어 (결제 수단 연결, Tier 1 이상):** Google 유료 서비스 약관이 적용되어 **모델 학습에 사용되지 않습니다.** 다만 악용 방지용 단기 로깅은 남을 수 있고 완전한 ZDR(Zero Data Retention)은 Google Cloud에서 별도 승인을 받은 프로젝트가 필요합니다.
- **촬영 LED 및 법적 책임:** 본 앱은 촬영 표시 LED를 끄거나 우회하는 기능을 제공하지 않습니다. 타인의 동의 없는 촬영, 대화 당사자가 아닌 제3자 대화 녹음(통신비밀보호법 등)에 대한 책임은 전적으로 사용자에게 있습니다.

---

## 자주 묻는 질문

**기본 안경 앱을 꼭 깔아 둬야 하나요?**
전원 부팅 인증 게이트가 없는 구형 펌웨어에서는 OpenLens만 단독으로 바로 쓸 수 있습니다. 최신 펌웨어에서는 안경 켤 때 기본 앱을 한 번 연결해 잠금을 푼 뒤 닫고 사용해야 합니다.

**안경 다리 버튼을 다시 눌러도 대화가 안 멈춰요.**
연속 음성 모드(`0x41 [02,01,07,01]`)가 켜진 동안에는 펌웨어가 물리 AI 버튼 1회 입력을 BLE로 보내지 않습니다. 대화를 끝낼 때는 **"대화 끝"** 또는 **"그만할게"**라고 말하거나 앱 화면의 정지 버튼을 눌러 주세요.

**무료 API 키로도 날씨나 최신 뉴스 검색이 되나요?**
네. 무료 키에서 네이티브 Live 검색이 거절(`1011`)되면 OpenLens가 같은 키의 무료 REST 검색 브리지(`web_search`)로 자동 전환해 최신 정보를 찾아 답합니다.

---

## 후원 및 참여

스마트 안경을 더 편하게 쓰는 데 도움이 되셨다면 리포지토리 우측 상단 **Star** 한 번 눌러 주시면 개발을 이어가는 데 큰 힘이 됩니다.

- 후원: [GitHub Sponsors](https://github.com/sponsors/hyeok-yoo)
- 버그 제보·기능 제안: [Issues](https://github.com/hyeok-yoo/openlens-glasses/issues)

---

<p align="center">
  Made by <strong>Hyeok Yoo (나아가자)</strong> · Apache License 2.0<br/>
  <sub>독립 오픈소스 프로젝트입니다. 특정 스마트 안경 제조사·유통사 또는 AI 제공사와 제휴·보증 관계가 없고 모든 상표는 각 소유자에게 귀속됩니다.</sub>
</p>
