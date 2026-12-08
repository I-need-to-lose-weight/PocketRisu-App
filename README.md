# PocketRisu App (Android & iOS / iPadOS)

셀프호스팅 [PocketRisu](https://github.com/kwaroran/RisuAI) 웹앱을 모바일·태블릿에서 안정적으로 쓰기 위한 네이티브 래퍼 앱입니다.

브라우저에서 다른 앱으로 전환할 때 생성이 끊기는 문제를 해결하고, **Android 실시간 알림(Live Updates / One UI Now Bar)** 과 **iOS/iPadOS 라이브 액티비티(Live Activity / Dynamic Island)** 로 생성 진행 상황을 실시간으로 보여 줍니다.

---

## 주요 기능

- **백그라운드 생성 유지**:
  - **Android**: 생성 중에만 Foreground Service + Partial WakeLock + 렌더러 우선순위 유지 + Web Audio 강력 유지 모드
  - **iOS / iPadOS**: 생성 중에만 무음 오디오 백그라운드 모드(`audio`) + `UIBackgroundTask` + Web Audio 강력 유지 모드
  - 백그라운드에서 렌더러가 종료돼도 25초 유예 동안 유지하며 자동 재연결
- **PocketRisu 4단계 컬러 그대로 연동**:
  - 🔵 **1단계 (`#60A5FA` 파랑)**: 프롬프트·로어북 준비 중
  - 🔴 **2단계 (`#DB2777` 빨강/로즈)**: 메모리 처리 (HypaV3)
  - 🟢 **3단계 (`#34D399` 청록)**: AI 응답 대기 · 생각 중 · 생성 중
  - 🟣 **4단계 (`#8B5CF6` 보라)**: 후처리 중 (Lightboard / 스크립트)
- **실시간 알림 & 완료 푸시**:
  - 경과 시간, 글자 수, 생성 속도(`자/초`), 최신 응답 프리뷰, 알림/잠금화면에서 바로 **중지** 버튼
  - 앱이 백그라운드에 있을 때 응답이 완료/실패하면 푸시 알림
- **파일 입출력 지원**: `.charx`, `.risum`, `.risup`, `.json` 등 커스텀 확장자 파일 선택 및 내보내기(`blob:`)·서버 백업 다운로드 지원
- **iPadOS 최적화**: 데스크톱 Safari UA 자동 적용, Liquid Glass 네이티브 초기 설정 화면, 홈 화면 아이콘 길게 누르기 / `Cmd+,` 설정, `Cmd+R` 새로고침

---

## 순정 PocketRisu 지원 & 선택적 서버 패치

**순정 PocketRisu 서버를 수정하지 않아도 바로 사용할 수 있습니다!**
앱이 3단계 감지 방식으로 서버 환경에 맞춰 자동 동작합니다:

| 기능 | 순정 PocketRisu (수정 없음) | 서버 패치 적용 시 (`server-patch/`) |
|---|:---:|:---:|
| 백그라운드 생존 & 생성 유지 | ✅ | ✅ |
| 모델 프리셋(서버 작업) 추적 | ✅ (`/api/model-jobs`) | ✅ |
| 플러그인 프로바이더 / 클래식 모델 추적 | ✅ (DOM 감시) | ✅ |
| 4단계 컬러 · 실시간 프리뷰 · 중지 · 완료 푸시 | ✅ | ✅ |
| 생성 중 앱 내 다른 화면/캐릭터로 이동 시 추적 | 모델 프리셋만 ✅ | 모든 프로바이더 ✅ |
| 정확한 `<Thoughts>` 생각 중 구분 · 모델명 · 채팅 딥링크 | 제한적 | ✅ 완벽 지원 |
| 웹앱 자체 "소리로 세션 유지" 중복 자동 방지 | 수동 끄기 권장 | ✅ 자동 비활성화 |

> 더 완벽한 연동을 원하시면 [`server-patch/`](./server-patch/README.md)의 미니 패치를 본인 PocketRisu 서버에 적용하세요 (`git apply` 한 줄).

---

## 설치 방법

[Releases](../../releases) 페이지에서 최신 `PocketRisu-Android.apk` 또는 `PocketRisu-iOS.ipa`를 받으세요.

### Android (Android 10 이상, Live Update / Now Bar는 Android 16 / One UI 8 이상)
1. `PocketRisu-Android.apk` 설치 (출처를 알 수 없는 앱 허용 필요)
2. 앱 실행 후 본인 PocketRisu 서버 주소 입력 (예: `https://risu.example.com` 또는 `http://192.168.0.10:6001`)
3. **Samsung One UI 8+에서 Now Bar가 안 보일 때**:
   - **설정 › 개발자 옵션 › 모든 앱에 실시간 알림 표시(Live notifications for all apps)** 를 켜세요.
   - 앱 아이콘 길게 누르기 › **설정**에서 알림·실시간 알림·배터리 최적화 제외 상태를 확인할 수 있습니다.

### iOS / iPadOS (iOS / iPadOS 17 이상)
> 백그라운드 유지를 위해 무음 오디오 모드를 사용하므로 App Store 대신 서명 안 된 `.ipa`로 배포합니다.

1. [Sideloadly](https://sideloadly.io/), AltStore, SideStore 등으로 `PocketRisu-iOS.ipa`에 본인 Apple ID로 서명해 설치합니다.
2. 앱 실행 후 본인 PocketRisu 서버 주소를 입력합니다.
3. 이후 설정을 바꾸고 싶을 때는 **홈 화면 앱 아이콘 길게 누르기 › 설정**, 외장 키보드 **`Cmd+,`**, 또는 iOS **설정 앱 › PocketRisu**를 사용하면 됩니다. **`Cmd+R`** 로 새로고침할 수 있습니다.

---

## 소스에서 빌드

### Android
Android SDK(Platform 36)와 JDK 17 이상이 필요합니다.
```bash
cd android
./gradlew assembleDebug
# 릴리스 서명 시 android/keystore.properties 작성 후:
./gradlew assembleRelease
```

### iOS / iPadOS
Xcode에서 `ios/PocketRisuApp.xcodeproj`를 열고 `PocketRisu`, `PocketRisuWidget` 타깃의 Signing Team을 본인 Apple ID로 선택한 뒤 실행합니다.
`ios/project.yml` 수정 시 `xcodegen generate`로 프로젝트를 재생성할 수 있습니다.
