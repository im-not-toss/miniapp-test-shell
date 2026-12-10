# intoss:// 앱 간 이동 라우팅 — 구현·실측 결과

날짜: 2026-12-11 (KST). 기준 커밋: 39d0e24 (0.4.1 + 실동작화 8건).
S25 미사용. 노트8(127.0.0.1:15672)·플립4(127.0.0.1:15555)에서만 실측했다.

## 구현

`android/src/dev/miniappshell/MainActivity.java`만 변경했다.

- `setupWebView()`의 WebViewClient에 `shouldOverrideUrlLoading(WebView, WebResourceRequest)` 추가.
  메인 프레임 이동만 보고, `intoss` 스킴이 아니면 false를 돌려줘 WebView 기본 동작을 유지한다.
- `handleIntossNavigation(url)`:
  - `intoss://<앱이름>[/...]`에서 앱 이름을 뽑아 `AppCatalog.scan()`을 매번 새로 돌려
    `bundle.json config.appName`이 일치하는 번들을 찾는다. 정확 일치 후 표시 이름 일치 순.
    찾으면 `runEntry()`로 해당 번들을 연다. 브릿지 로그 `intoss-route: <앱> → <deploymentId>`.
  - 없으면 `intoss-not-found`를 브릿지 로그에 남기고 styledDialog 안내를 띄운다.
    문구: `이동할 앱이 셸에 없습니다: <앱이름>` (앱 이름이 없으면 이름 부분 생략).
  - `intoss-private://`은 다른 스킴이라 건드리지 않는다.
- `parseIntossAppName(uri)`: 호스트가 앱 이름이다. `intoss://miniapp/<앱이름>` 형태도
  받아 첫 경로 조각을 앱 이름으로 쓴다 (방어적 파싱, 아래 한계 참조).
- `showIntossNotFound(appName)`: 애플 문법 토큰의 기존 `styledDialog` 재사용
  (흰 카드 20dp, 굵은 제목 `앱 간 이동`, 헤어라인 아래 `확인` 텍스트 버튼).

카탈로그 `docs/CATALOG.md` 3.0 호스트 표면에 H6 행을 추가했다.
97행 SDK 인벤토리 총계(실동작 55 · 목업 39 · 로그만 3)는 호스트 표면이라 건드리지 않는다.

## 테스트 번들 (재현용, `verification/intoss-test/`에 untracked 보관)

- `intoss-test-a` (출발): `bundle.json`은 deploymentId `intoss-test-a`, sdk 3.9.0,
  config.appName `intoss-test-a`. `sources/index.html`에 큰 링크 3개:
  `intoss://intoss-test-b`, `intoss://no-such-app-xyz`, `https://example.com`.
- `intoss-test-b` (도착): appName `intoss-test-b`, `TARGET B — 도착` 표시.
- `intoss-test-c` (https 자동 이동): 로드 1초 뒤 `location.href='https://example.com'`.
  탭 전달이 아니라 JS 이동으로 https 통과를 판정하는 용도.

## 실측 결과 — 6건 전부 통과

| # | 기기 | 시험 | 결과 (근거) |
|---|---|---|---|
| 1 | 노트8 | `intoss://intoss-test-b` 링크 탭 | 통과. `status.app=intoss-test-b`, 로그 `intoss-route: intoss-test-b → intoss-test-b` (01:34:32) |
| 2 | 노트8 | `intoss://no-such-app-xyz` 링크 탭 | 통과. 다이얼로그 `이동할 앱이 셸에 없습니다: no-such-app-xyz` 표시(캡처 intoss-note8-notfound.png), 로그 `intoss-not-found` (01:34:58). 출발 번들 화면은 그대로 유지 |
| 3 | 노트8 | https 이동 | 통과. JS 자동 이동으로 `page-finished: https://example.com/` (01:40:32), example.com 렌더링 확인 (캡처 intoss-note8-https-c.png) |
| 4 | 플립4 | `intoss://intoss-test-b` 링크 탭 | 통과. `status.app=intoss-test-b`, 로그 `intoss-route` (01:43:36) |
| 5 | 플립4 | `intoss://no-such-app-xyz` 링크 탭 | 통과. 동일 다이얼로그 표시(캡처 intoss-flip4-notfound.png), 로그 `intoss-not-found` (01:44:05) |
| 6 | 플립4 | https 이동 | 통과. JS 자동 이동으로 `page-finished: https://example.com/` (01:44:35) |

증거 캡처: `verification/intoss-note8-*.png`, `verification/intoss-flip4-*.png`
(untracked). 테스트 번들은 실측 후 양 기기에서 `run-as`로 제거했다
(`files/bundles/intoss-test-*` 없음 확인). 이전 배치 잔재
(anonkey/review-notif/servertime-pdf/share-test-*)는 건드리지 않았다.

## 실측 중 만난 환경 문제 (셸 버그 아님)

- 노트8 터널이 실측 중 한 번 `device offline`으로 떨어졌다가 스스로 복구됐다.
  포워더 프로세스(adb_tunnel.py)는 살아 있었고 `adb devices`에서 다시 `device`로 떴다.
  그 시간대의 탭 1회는 기기에 닿지 않아 무효였다.
- 플립4 `exec-out screencap -p` 출력이 깨진 PNG로 왔다. `shell screencap -p /sdcard/...`
  + `pull` 경로로 캡처하면 정상이다. 이후 캡처는 전부 pull 경로로 했다.
- 탭 좌표는 눈대중으로 잡지 말 것. 화면 캡처를 눈으로 보고 잡은 y좌표가
  실측과 100~480px 어긋났다. 이후로는 PIL로 파란 링크 텍스트 행을 재서
  탭했고, 다이얼로그 버튼은 `uiautomator dump`의 bounds 중심을 썼다.

## 남은 한계 (E2E 전에 알아둘 것)

1. **경로·쿼리 전달 없음.** `intoss://<앱>?x=1`처럼 와도 앱 이름만 보고 대상 번들을
   `index.html`로 연다. 경로·쿼리는 버린다. 실제 토스 앱이 대상 미니앱에
   딥링크 파라미터를 넘기는 방식(초기 URL 쿼리인지 브릿지 이벤트인지)은
   공개 출처로 확인된 바가 없어 이번에는 구현하지 않았다. 쇼츠모아 E2E에서
   파라미터가 필요하면 계약을 먼저 정해야 한다.
2. **URL 문법은 가정이다.** `intoss://<앱이름>` 형태는 지시 기준이고,
   `intoss://miniapp/<앱이름>` 폴백은 방어적 파싱이다. 실제 토스 앱의
   intoss:// 문법을 1차 출처로 대조한 적은 없다.
3. **돌아가기 경로 없음.** 라우팅은 현재 번들을 대상 번들로 교체한다.
   뒤로가기 스택이나 "이전 앱으로" 동작은 없다. E2E 시나리오가 돌아가기를
   쓰면 별도 작업이다.
4. **이름 매칭 범위.** 셸이 아는 번들(푸시된 번들 + `/sdcard/miniapp-shell/*.ait`)
   안에서만 찾는다. 콘솔에 있으나 셸에 없는 앱은 "없습니다" 안내가 뜬다.
   E2E 전에 이동 대상 앱 번들을 셸에 먼저 넣어 둘 것.
