# OpenLens

호환 듀얼칩 AI 스마트 글래스(BLE 제어 + Wi-Fi 카메라 아키텍처)를 위한 **무서버(BYOK) 오픈소스 컴패니언 앱**입니다.

사용자가 본인의 실시간 멀티모달 AI API 키를 직접 연결해, 폰을 주머니에서 꺼내지 않고 음성 대화·단발 스냅샷 시각 질의·온디맨드 연속 비전·실시간 동시통역·로컬 대화 기록을 사용할 수 있도록 설계했습니다.

> **비공식 프로젝트 고지:** 이 저장소는 독립 오픈소스 프로젝트이며 특정 스마트 글래스 제조사, 유통사 또는 AI 모델 제공사와 제휴·보증 관계가 없습니다. 모든 상표는 각 소유자에게 귀속됩니다.

---

## 아키텍처 (Android 우선, iOS 전환 대비)

```text
openlens-glasses/
├── docs/
│   └── protocol.md          # 실측 기반 클린룸 BLE/미디어 프로토콜 명세
├── core/                    # 순수 Kotlin (Android SDK 의존 0% — 추후 KMP/Swift 이식 대비)
│   ├── protocol/            # 0xBC 프레이밍, CRC-16/MODBUS, 패킷 빌더·파서
│   ├── auth/                # TicketProvider 인터페이스, 인증·시각 동기화 핸드셰이크
│   ├── session/             # 버튼·호출어 상태 머신, 리맵 엔진
│   └── realtime/            # RealtimeProvider 인터페이스, Live API WebSocket 클라이언트
├── android/                 # Android 네이티브 서비스(Foreground Service, BLE, Opus, RTSP, UI)
└── ios/                     # (예정) Swift 어댑터 + watchOS 리모컨
```

- **데이터 경로:** 음성·이미지·대화 기록은 벤더 서버를 거치지 않고 사용자 기기와 사용자가 지정한 AI API(BYOK) 사이에서만 직접 통신합니다.
- **인증 추상화:** 펌웨어 BLE 인증이 필요한 기기는 `TicketProvider` 인터페이스를 통해 사용자가 보유한 티켓 또는 공식 SDK 제공자를 주입합니다.

---

## 안전 및 법적 책임 고지

- **촬영 LED 유지:** 본 프로젝트는 기기의 촬영 표시 LED를 끄거나 우회하는 기능을 제공하지 않습니다.
- **촬영·녹음 책임:** 타인의 동의 없는 촬영, 대화 당사자가 아닌 제3자 간 대화 녹음(통신비밀보호법 등 관련 법령 위반)에 대한 책임은 전적으로 사용자에게 있습니다.
- **외부 AI 전송:** 시각 질의·음성 대화 시 촬영된 스냅샷과 음성이 사용자가 설정한 외부 AI API로 전송됩니다.

---

## 라이선스

Apache License 2.0 ([LICENSE](LICENSE))
