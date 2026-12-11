# 이슈모아 MVP E2E 결과 (S1~S12)

- 번들: `issuemoa.ait` deploymentId `01a26527-4358-79dd-a435-4f4d325c792f`, SHA256 `9cfe0581…dbb0` (대조 일치), SDK 3.9.0, appName `issuemoa`, 브랜치 `issuemoa/mvp` 커밋 `452a7d17`
- 서버: https://issuemoa.k45414254.workers.dev/ — `/api/config` → `{"ads_enabled":false}`, `/api/feed` 30건 (E2E 중 VM curl 기준 정상)
- 셸: `miniapp-test-shell-public` HEAD `eda80d2`, 버전 0.4.1 + intoss:// 라우팅
- 기기: 노트8(SM-N950N, 127.0.0.1:15672), 플립4(SM-F721N, 127.0.0.1:15555). S25 미사용.
- 방법: CDP(WebView DevTools) + 실제 adb 탭(uiautomator 화면 좌표) + CDP Network + 브릿지 로그. 노트8은 피드 없이 판정 불가한 항목을 캐시 시드 우회로 추가 확인했다.
- 스펙: `~/workspace/issuemoa/spec-9-full.md` §11

## 판정표

| ID | 노트8 | 플립4 | 합성 |
|---|---|---|---|
| S1 콜드 스타트 | 실패 | 실패 | **실패 (CORS 피드 미렌더)** |
| S2 카테고리 칩 | 미실행(피드 실패) / 우회 시 통과 | 미실행(피드 실패) | 미실행 |
| S3 상세 진입·복귀 | 미실행(피드 실패) / 우회 시 스크롤 유지 실패 | 미실행(피드 실패) | 미실행 + 코드 결함 1건(우회 확인) |
| S4 3건 게이트 | 미실행 / 우회 시 게이트 시트 통과, 광고 재생 미확인 | 미실행 | 미실행 |
| S5 광고 실패 fail-open | 미실행 / 우회 시 fail-open 통과 | 미실행 | 미실행 |
| S6 광고 OFF | 미실행 / 우회 시 통과 | 미실행 | 미실행 |
| S7 원문 보기 | 미실행 / 우회 시 폴백 확인, 외부 열림 미확인 | 미실행 | 미실행 |
| S8 AI 고지 | 미실행 / 우회 시 통과 | 미실행 | 미실행 |
| S9 오프라인·서버 오류 | 부분 | 부분 | **부분** |
| S10 뒤로가기 | 부분 | 부분 | **부분** |
| S11 화면 크기 | 통과 | 부분 | **부분** |
| S12 정책 화면 | 통과 | 통과 | **통과** |

## 블로커 — 워커 CORS 미구현 (서버/코드 결함, S1~S8 직접 원인)

- 콘솔 원문 (양 기기 동일): `Access to fetch at 'https://issuemoa.k45414254.workers.dev/api/feed' from origin 'http://127.0.0.1:<포트>' has been blocked by CORS policy: No 'Access-Control-Allow-Origin' header is present on the requested resource.` (`/api/config` 동일)
- VM curl 대조: `/api/feed` 200·30건·22,994B, `/api/config` `{"ads_enabled":false}` 정상. 단 두 응답 모두 ACAO 헤더 없음. Origin 헤더를 보내도 ACAO가 아예 없고, OPTIONS 프리플라이트는 404 `{"error":{"code":"BAD_REQUEST","message":"없는 요청이에요."}}` — 워커에 CORS 처리가 없다. Worker 코드(`issuemoa-mvp/lib.js` `json()`)에 CORS 처리 0건 확인.
- 셸은 번들을 로컬 `http://127.0.0.1:<랜덤포트>`로 서빙하는 정상 동작이라 셸 결함이 아니다. 실제 토스 오리진도 workers.dev와 크로스 오리진이라 동일 차단이 예상된다.
- 수정: Worker 응답에 `Access-Control-Allow-Origin: *` 추가. 재현: 셸에서 이슈모아 실행 → "이슈를 불러오지 못했어요. 잠시 뒤 다시 시도해 주세요." + `다시 시도`만 표시, 카드 0개. 재현 100% (양 기기 동일). `다시 시도` 탭 → 재fetch도 동일 CORS 에러로 실패.
- 부수 발견 (S1): h1 상단 여백 20px로 실측돼 기준 16px과 다름. 피드 렌더 후 재확인 필요.

## 코드 결함 — S3 상세 복귀 시 스크롤 위치 미복원 (우회 확인)

- 재현 (노트8, 캐시 시드 우회): 목록 600px 스크롤 → 카드 탭 → 뒤로 → 스크롤 0. 900px에서도 동일 (2회 재현).
- 유력 원인: `history.scrollRestoration` 기본값 `auto`가 popstate 후 목록 엔트리 스크롤을 0으로 복원. 수정 후보: 진입 시 `history.scrollRestoration='manual'`.
- 플립4는 피드 없이 미실행이라 교차 확인 안 됨. CORS 수정 후 정식 재실행 필요.

## 스펙·코드 불일치 — S5 기록 위치

- 스펙 §11 S5 기준은 "`issuemoa_ad_result`에 failed 기록"이나, 코드는 toss eventLog로만 기록하고 localStorage에는 남기지 않는다. 소스 대조 확인. 스펙 문구 또는 코드 중 어느 쪽을 정본으로 할지 결정 필요.

## 시나리오별 상세

### S1 콜드 스타트 — 실패 (양 기기)
카드 0개, 콘솔 CORS 에러 다수, 피드 미렌더. 오류 상태만 뜬다.

### S2 카테고리 칩 — 미실행 (우회 시 통과, 노트8)
- 우회(캐시 시드) 시 통과: 스포츠 10건·전체 30건·칩 선택 상태 유지·스크롤 상단 복귀.
- 플립4는 피드 없이 미실행.

### S3 상세 진입·복귀 — 미실행 + 코드 결함 (우회 확인, 노트8)
- 우회 시 상세 렌더 통과(제목·요약·출처·시각·관련 보도). 단 스크롤 위치 유지 실패 (위 코드 결함 절 참조).
- 플립4는 피드 없이 미실행.

### S4 3건 게이트 — 미실행
- 피드·config 차단: config CORS 차단 → adsEnabled=false 고정, 게이트 도달 불가. 소스상 테스트 ID 경로(`ait-ad-test-rewarded-id`, `TEST_AD_FALLBACK=true`)는 존재.
- 우회(광고 강제 ON, 노트8) 시 4번째 탭에 게이트 시트 노출 통과. 단 테스트 광고 재생 미확인: 셸에 광고 브릿지가 없어 즉시 fail-open으로 간다. 7번째 미실행.

### S5 광고 실패 fail-open — 미실행
- 게이트 도달 불가. 우회(노트8) 시 fail-open 동작 통과(토스트 1회·상세 열림·게이트 미소모). `issuemoa_ad_result` 기록은 셸에 eventLog가 없어 미확인 (위 스펙·코드 불일치 참조).

### S6 광고 OFF — 미실행 (우회 시 통과, 노트8)
- 우회 시 통과: 10건 연속 열람 → 게이트 0회, 카운터만 증가, 광고 브릿지 호출 0회(브릿지 로그 대조). 소스상 adsEnabled=false면 카운터만 증가, 게이트·브릿지 호출 없음.
- 플립4는 피드 없이 미실행.

### S7 원문 보기 — 미실행
- 소스 체인: `Device.openURL` → `AppsInToss.Device.openURL` → `window.open` → 텍스트 폴백.
- 우회(노트8) 시 폴백 확인(URL 텍스트 + 토스트). 외부 브라우저 열림은 셸에 `Device`가 없어 미확인 — 실토스에서 재확인 필요.
- 플립4는 상세 없이 미실행.

### S8 AI 고지 — 미실행 (우회 시 통과, 노트8)
- 우회 시 통과: 첫 렌더 고지 표시·확인 후 재실행 미표시·AI 배지 20/20.
- 플립4는 피드 없이 미실행. 고지는 `applyFeed` 후만 표시되며 현재 hidden. 셸은 실행마다 오리진 포트가 바뀌어 재실행 미표시 판정 자체가 셸에서 불안정하다.

### S9 오프라인·서버 오류 — 부분 (양 기기)
- 오류 문구 + `다시 시도` 렌더, 재시도 시 재fetch 후 동일 실패, 무한 로딩 0, 캐시 없음(정합). 캐시 있으면 표시 확인(노트8 시드 경유).
- 진짜 전파 차단(비행기 모드·WiFi 차단) 변형은 미실행. 사유는 아래 사고 참조 — WiFi 차단은 adb 터널을 끊는다.

### S10 뒤로가기 — 부분 (양 기기, 관찰 상이)
- 공통 통과: 정보 → 목록, 방침 → 목록 복귀. 인앱 back(히스토리): 상세→목록·게이트 닫힘·방침→목록 모두 통과 (노트8).
- 상이한 관찰: 노트8은 목록 루트 안드로이드 백 → 셸 홈 종료 확인. 플립4는 목록에서 안드로이드 백(keyevent 4)을 눌러도 셸이 안 꺼지고 목록에 그대로 있음 (history.length=25, 공용 히스토리 소모만 함). 노트8은 상세/게이트 열린 상태 안드로이드 백 시 셸이 WebView 히스토리를 안 태우고 앱 종료 (셸 한계).
- 판정은 부분으로 동일하나, 종료 동작이 기기·히스토리 길이에 따라 갈리는 것은 셸 백 처리의 미확인 동작으로 남는다.

### S11 화면 크기 — 노트8 통과 / 플립4 부분
- 노트8: 실측 폭 411 기준 가로 스크롤 0·카드 잘림 0 (카드 폭 379.4, 우단 395.4 < 411). 단 스펙 기준 360×740은 이 노트8 WebView 실측 폭(411)과 다르다.
- 플립4: 펼침 innerWidth 384 = scrollWidth 384, 가로 스크롤 0 (오류 화면 기준). 접힘 미실행, 카드 잘림은 피드 없이 판정 불가.

### S12 정책 화면 — 통과 (양 기기)
- 정보 뷰 인앱 렌더, 개인정보처리방침이 앱 안에서 동일 WebView로 열림, 삭제 요청 경로(`contact@enghyu.com`, 24시간 내 제거) 노출, 외부 이탈 0.

## 셸 결함 vs 코드 결함 분리

- 코드/서버 결함: 워커 CORS ACAO 누락(S1 블로커), S3 스크롤 미복원.
- 셸 한계(코드 결함 아님): 광고 브릿지·`Device.openURL`·eventLog 없음(S4 재생·S5 기록·S7 외부 열림은 실토스에서 재확인 필요), 안드로이드 백이 WebView 히스토리를 안 태움(S10), 실행마다 오리진 포트 변경으로 S8 재실행 판정 불안정.
- 셸/하네스 특이 (결함 아님, 기록용): 백그라운드 WebView에서 `Page.captureScreenshot` 프로브 1회 ~340초 행 후 종료 (DOM 영향 없음), adb 탭 1회당 왕복 ~1.3초, CDP 좌표는 WebView 뷰포트 기준이라 adb 탭에는 네이티브 헤더 오프셋(노트8 top 182, 플립4 top 221)과 dpr을 더해야 함.

## 사고 — 플립4 adb 두절 (복구 필요)

- S9 오프라인 단계에서 플립4에 `adb shell svc wifi disable`을 실행했더니 adb가 끊겼다. 이 기기의 adb는 Tailscale 터널(`adb_tunnel.py 15555 → 100.113.85.91:5555`) 경유인데, 그 언더레이가 폰 WiFi였고 비행기 모드가 ON이라 셀룰러 폴백도 없다. `adb devices`에서 127.0.0.1:15555 offline 확인.
- 원격으로 WiFi를 다시 켤 방법이 없어 **플립4를 직접 만져서 WiFi를 켜야 복구된다.** 마지막 확인 시점 앱 상태는 셸 WebView에 이슈모아 목록 오류 화면이 떠 있던 상태. S25는 건드리지 않았다.
- 노트8은 같은 실수를 막기 위해 WiFi 차단·비행기 모드를 쓰지 않았고, S9 진짜 전파 차단 변형은 미실행으로 적었다.

## 증거

- 결과 문서: `verification/ISSUEMOA-E2E-RESULT.md` (이 문서)
- 측정·콘솔 발췌: `verification/issuemoa-measurements-note8.json`, `verification/issuemoa-measurements-flip4.json`
- 스크린샷 (`verification/`, 18장): `issuemoa-s1-{note8,flip4}-home.png`, `issuemoa-s1-note8-retry.png`, `issuemoa-s1-note8-cache-feed.png`, `issuemoa-s2-note8-sports.png`, `issuemoa-s3-note8-detail.png`, `issuemoa-s4-note8-gate.png`, `issuemoa-s7-note8-after-openurl.png`, `issuemoa-s7-note8-detail-after.png`, `issuemoa-s9-flip4-retry.png`, `issuemoa-s10-{note8,flip4}-*.png` (4장), `issuemoa-s12-{note8,flip4}-{info,privacy}.png` (4장)
