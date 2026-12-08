# 선택적 서버 패치 (`pocketrisu-native-events.patch`)

순정 PocketRisu 서버를 그대로 써도 PocketRisu App의 핵심 기능(백그라운드 유지, 실시간 알림, 4단계 컬러, 프리뷰, 중지, 완료 푸시)은 모두 동작합니다.

이 패치를 본인 PocketRisu 서버에 적용하면 웹앱이 내부 생성 상태를 `pocketrisu:generation` 이벤트로 직접 알려 주어 다음이 추가로 개선됩니다:

- **플러그인 프로바이더 / 클래식 모델** 생성 도중 앱 안에서 설정이나 다른 캐릭터로 이동해도 추적이 끊기지 않음
- 추론 모델의 `<Thoughts>` 블록을 정확히 분리해 **"생각 중"** 상태 표시 및 프리뷰에서 CoT 숨김
- 정확한 **캐릭터명 · 모델명(프리셋명)** 표시
- 다중 채팅방 동시 생성 분리 및 알림 탭 시 **해당 채팅방으로 바로 이동(딥링크)**
- 네이티브 앱 실행 시 웹앱 자체 "소리로 세션 유지" 오디오 중복 재생 자동 방지

> 일반 웹 브라우저로 접속할 때는 아무 타이머도 돌지 않으며 기존 동작에 영향을 주지 않습니다.

## 적용 방법

PocketRisu 서버 레포지토리 루트에서:

```bash
git apply /path/to/pocketrisu-native-events.patch
```

그다음 평소대로 프론트엔드를 다시 빌드하고 서버를 재시작하면 됩니다.

## 변경되는 파일 (5개)
- `src/ts/generationEvents.ts` (신규): 생성 시작/진행/단계/종료 이벤트 송신 및 `stop`/`open-chat` 수신
- `src/ts/generationEvents.test.ts` (신규): 단위 테스트
- `src/ts/process/generationState.ts`: 채팅별 현재 `stage`(1~4) 보관
- `src/main.ts`: `initGenerationEvents()` 초기화 호출 2줄
- `src/App.svelte`: `window.__pocketRisuNative === true`일 때 웹 무음 오디오 생략 3줄
