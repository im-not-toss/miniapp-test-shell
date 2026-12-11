# 쇼츠모아 #10·#11 셸 E2E 검증 보고서 (2026-12-11)

- 빌드: Worker `geugeomwoya b974cf98ae0e823e239b2269944d1027dc55fed6676157fc7982a314f43b27f8`
  (라이브 대조 완료), AIT deploymentId `01a2645e-736f-74e7-ba13-5535575dbb5a` (콘솔 CREATED, 검토 요청 안 누름)
- 기기: Note8 (127.0.0.1:15672, 셸 CDP 9311, 뷰포트 360x508 CSS) / Flip4 (127.0.0.1:15555, CDP 9312, 뷰포트 384x624 CSS)
- 방법: 셸 푸시로 신 번들 로드 → CDP DOM 실측 + adb 실스와이프 + 스크린샷. 동호 폰(S25) 미사용, 검토 요청 미제출.
- 코드 확인: 양 기기 모두 `igdots` 있음 / `igind` 없음 / `DONOR_SNAP_CLEAR` 있음.

## #10 도너 배너 겹침 — 전부 통과

| 시나리오 | Note8 | Flip4 |
|---|---|---|
| S1 첫 화면 배너 0 | scrollTop 0, banner offsetTop 6094, inViewport false | scrollTop 0, banner offsetTop 7497, inViewport false |
| S2 헤드라인·CTA 전부 노출 | banner 116–240, headline 153–185, CTA 188–203, fullyVisible true | banner 116–265, headline 153–204, CTA 207–227, fullyVisible true |
| S3 크롬과 간격 ≥8px | gap 8px (bannerTop 116 − 크롬 하단 108) | gap 8px |
| S4 스냅 정지 반쯤 걸침 0 | scrollTop 5978 = 6094−116 정확히 안착 | scrollTop 7381 = 7497−116 정확히 안착 |

- 프로그래밍 스크롤과 실스와이프(12회) 모두 같은 정지점(116px)에 안착.
- 시트 슬롯 배너(상품 시트 닫은 뒤 삽입, Note8): offsetTop 10788, scrollTop 10672 = 10788−116, top 116, gap 8, 헤드라인·CTA 전부 노출. 동일 클래스라 같은 수리 적용됨 확인.
- 측정 근거: topbar 하단 54, 소리 버튼 하단 108 (스펙과 일치).

## #11 캐러셀 인디케이터 — 전부 통과

- 전수 대조: Note8 로드 720장(캐러셀 134, 다중 107) 위반 0건 / Flip4 로드 1080장(캐러셀 172, 다중 141) 위반 0건.
  위반 기준: 1장·일반 카드에 인디케이터 있음 / 다중 슬라이드에 인디케이터 없음 / 점 개수 ≠ min(슬라이드,10).
- 대화형(활성화 → 가로 스와이프 → 점·카운터 이동):

| 카드 | Note8 | Flip4 |
|---|---|---|
| 2장 | 1/2 → 2/2, 점 0→1 | 1/2 → 2/2, 점 0→1 |
| 3장 | 1/3 → 2/3, 점 0→1 | 1/3 → 2/3, 점 0→1 |
| 4장 | 1/4 → 2/4, 점 0→1 | 1/4 → 2/4, 점 0→1 |
| 10장 | 1/10 → 2/10, 점 10개 | 1/10 → 2/10, 점 10개 |
| 17장 | 1/17 (점 10개 cap) → 2/17 | 1/17 (점 10개 cap) → 2/17 |

- 캡션 펼침: `.cap.open` 상태에서 `.igdots` computed display `none` (양 기기).
- 검색 결과(Note8, '탄소매트' 4건): 9장 캐러셀 3건에 인디케이터 9점 + "1/9", 일반 카드 0개. 결과 카드 활성화 후 가로 스와이프 시 3/9로 이동(플링으로 2장 넘어감 — 인디케이터는 보이는 슬라이드와 일치).
- 1장 캐러셀·일반 카드 인디케이터 0개: 전수 대조로 확인.

## 콘솔 로그

- 양 기기 bridge log 400줄 수집 (`bridge-log-note8.json`, `bridge-log-flip4.json`).
- 앱 자체 ig_error 0건. yt_error 3건(동일 유튜브 카드 load_timeout)·tk_error 11건(server_error/play_stalled)은 P0에서 이미 확인된 서버 측 임베드 게이팅 범위(틱톡 0/20 별도 결정 건). 틱톡 서드파티 SDK 콘솔 에러(webmssdk.js Uncaught TypeError)는 앱 코드 밖.
- #10·#11 관련 에러 없음.

## 스크린샷 (~/workspace/tomato-check/2026-12-11/)

- `s1-first-screen-note8.png`, `s1-first-screen-flip4.png` — S1
- `s2-banner-landed-note8.png` (프로그래밍 스크롤), `s2-banner-swipe-note8.png`, `s2-banner-swipe-flip4.png` — S2/S3/S4
- `s2-sheet-banner-note8.png` — 시트 슬롯 배너
- `c2/c3/c4/c10/c17-slide1.png`, `c2/c3/c4/c10/c17-slide2.png` — Note8 #11 (c17은 점 10개 + 1/17 육안 확인)
- `f4-c2/c3/c4/c10/c17-slide1.png`, `f4-c2/c3/c4/c10/c17-slide2.png`, `f4-c4-caption-open.png` — Flip4 #11
- `c4-caption-open.png` — Note8 캡션 펼침 숨김
- `search-result-slide2-note8.png` — 검색 결과 인디케이터 3/9
- `e2e-11-note8.json`, `e2e-11-flip4.json` — 대화형 측정 원본
- `feed-live.json` — 라이브 피드 스냅샷(1,758장)

## 진행 중 사고·복구 기록

- 09:38경 VM/서비스 재시작으로 adb 터널(15555/15672) 사망 → 터널 프로세스가 09:42 자동 재기동됨 확인, `adb connect` 재연결 + CDP 포워드(9311/9312) 재설정 후 검증 재개. 셸 앱(pid 8644/22493)은 재시작 없이 생존, 신 번들 유지됨.
- 첫 스와이프 시도 실패 원인: 스와이프 y=1700이 셸 하단 디버그 패널 영역이라 피드가 안 움직임. 앱 영역(y 200–1560/2050) 안으로 좌표 교정 후 정상 동작.
- 스티커 썸네일 탭은 상품 외부 링크(안드로이드 연결 프로그램 선택기)가 열림. 상품 시트는 +N 버튼(`.railmore`, 상품 2개 이상 카드만)으로 여는 것이 정본 경로.
