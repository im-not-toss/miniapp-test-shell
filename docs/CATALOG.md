# 기능 전수 카탈로그 — miniapp-test-shell

## 클린룸 원칙

이 카탈로그에 없는 기능은 만들지 않는다. 셸이 재현하는 계약은 공개 출처뿐이다:
공개 npm 패키지 `@apps-in-toss/web-framework`의 타입 정의(`dist/index.d.ts`, 2,691줄)와
번들 코드(`dist/index.js`), 공개 문서, 공개 하네스, 그리고 자체 기기 실측.
특정 앱의 내부 구현을 복제하지 않으며, 카탈로그에 등재되지 않은 거동을 임의로 추가하지 않는다.

## 구현 상태 갱신 (2026-12-18 재감사·closest-real — 이 절이 정본이다)

2026-12-16 전수 재감사(HEAD 코드 실측)와 2026-12-18 closest-real 구현으로
재판정한 총계다. 이전 절의 "실동작 55 · 목업 39 · 로그만 3"은 행별 표가
낡아 생긴 오차(1-21 initialURL, 2-09 safeAreaInsets, 3-07 getDeclaredAgeRange
계열이 실동작인데 목업·미구현으로 적혀 있었다)를 바로잡은 값으로 대체한다.

| 구분 | 건수 | 비고 |
|---|---|---|
| 전체 (명세 인벤토리) | 97 | 변함없음. H6 intoss:// 이동과 H7 모의 tossBridge는 97 밖 별도 표면 |
| 실동작 | 58 | 기기에서 실제 효과 |
| 목업 응답 | 37 | 계약 형태 응답·콜백 재현. 가능한 항목은 closest-real(아래) |
| 로그만 | 2 | 2-19 setIosSwipeGestureEnabled(iOS 전용, no-op이 정답), 3-03 appsInTossSignTossCert(SDK가 await만 함) |
| 부분 | 0 |  |
| 미구현 | 0 | 카탈로그 밖 메서드는 UNIMPLEMENTED 로그 + Error 응답 |

실측 와이어: dispatch 라벨 62 (async 60 + 구독 관리 2), 구독 라벨 14,
고유 와이어 74. 부록 A async 60개와 dispatch는 양방향 완전 일치한다.
지원 상수 is*Supported 13개 전부에 대응 핸들러가 있고, 거짓 true 상수는 0건이다.

2026-12-18 closest-real 구현 (기기 로컬에서 할 수 있는 가장 가까운 실동작까지):
- 3-07 getDeclaredAgeRange — iOS 전용 API라 isGetDeclaredAgeRangeSupported를
  false로 정정했다. 직접 호출 시 핸들러는 UNSUPPORTED_OS(계약 status 유니온)를
  돌려준다.
- 1-13 showFullScreenAd·3-27 showAppsInTossAdmob — 계약 이벤트 순서대로
  requested를 첫 이벤트로 발화한다. clicked는 실광고가 없어 발화하지 않는다.
- 3-22 trackViral — eventLog와 같은 인메모리 스토어에 log_name="trackViral"로
  기록해 get_event_log로 대조할 수 있다 (로그만에서 목업으로 재판정).
- 2-09 safeAreaInsets — API 30+에서 WindowInsets(systemBars+displayCutout)
  실측값(dp)을 쓴다. API 26-29와 인셋 미수신 시에는 리소스 디멘션 근사로 폴백.
- 2-13 getNetworkStatus — deprecated getActiveNetworkInfo를 버리고
  NetworkCapabilities로 판정한다. 셀룰러 세대는 TelephonyManager로 읽되
  권한이 없으면 계약값 WWAN을 돌려준다.
- 3-30 submitGameCenterLeaderBoardScore — 점수를 기기 로컬 최고기록으로
  저장하고, 파싱 불가 점수는 계약 상태코드 UNPARSABLE_SCORE를 돌려준다.
  3-29 리더보드 패널은 로컬 최고기록을 서버 기록이 아님을 밝혀 표시한다.
- 3-19 contactsViral — 시스템 연락처 피커로 실선택을 받는다. 취소하면
  closeReason=clickBackButton, 선택하면 noReward로 분기한다. 초대 발송
  서버가 없어 보낸 보상은 항상 0(sentRewardsCount=0)이고, 선택한 연락처
  정보는 읽지 않는다 (개수만 브릿지 로그).
- 검증 하네스 — 내장 케이스를 8건으로 늘렸다(probe, storage-roundtrip,
  clipboard-roundtrip, network-status, constants-declared-age,
  safe-area-insets, leaderboard-local, track-viral-record).
  tools/verify-device.mjs가 페이지 쪽에서 상수·인셋·광고 이벤트 순서·
  trackViral 왕복을 확인한다. 공유 시트·카메라·피커·권한 다이얼로그처럼
  사람 조작이 필요한 항목은 자동 케이스가 아니라 수동 확인 범위다.

한계 — 실계정·호스트 백엔드 없이는 불가한 항목 (목업 표기 유지):
실광고 송출(1-08~1-13, 3-25~3-27), 실 eventLog 적재(1-01~1-04, 3-22),
실 공유 링크 발급(1-06), 실 로그인·인증 코드(3-01, 3-02, 3-04),
실 동의 데이터(3-06), 실 결제·구독(3-08~3-10), 실 인앱 구매(3-11~3-17,
셸은 사이드로드 앱이라 Play Billing 실구매 불가), 실 리워드 지급(3-18, 3-33),
초대 발송(3-19), 서버 캠페인·게임센터 데이터(3-20, 3-28, 3-29, 3-30 서버 기록),
게임 오버레이 트리거(3-31). 이 항목들은 프로필 주입·계약 순서 콜백·로컬
상태머신으로 앱 분기 로직만 검증할 수 있고, 서버 효과가 일어났다고 주장하지 않는다.

이전 실동작화 기록 (요약): 0.4.1 수리(2026-12-07) initialURL 주입,
authorizeSubscription 공유 와이어 확인, 지원 상수 정정, 구독 발화 연결.
2026-12-09 실동작화: 1-07·3-21 시스템 공유 시트, 3-05·3-32 로컬 익명 키,
2-14 HTTP Date 서버 시각, 2-15 PdfRenderer 뷰어, 3-23 Play Core 리뷰
(사이드로드에서는 다이얼로그 없이 조용히 완료되는 구조적 한계),
3-24 실 알림 권한 플로우.

아래 본문의 행별 "셸 구현 상태" 열은 2단계 시점 기록이라 현행과
어긋나는 행이 많다. 현행 상태는 BridgeRouter.java의 dispatch가 정본이다.

## 표지 통계 (실측 — 코드를 읽고 판정)

| 구분 | 건수 |
|---|---|
| 전체 (명세 인벤토리: 정본 API 92 + 호스트 주입 표면 5) | 97 |
| 구현됨 | 28 |
| 부분 | 1 |
| 미구현 | 68 |

판정 기준: BridgeRouter.java의 dispatch/onSubscribed에 핸들러가 있거나,
MainActivity.java의 bootstrapJs 상수·ADS_SHIM_JS에 실제 구현이 있으면 "구현됨".
전송 계층만 있고 해당 기능의 발화·응답이 없으면 "부분".
그 외 (BridgeRouter default 분기의 UNIMPLEMENTED 로그 + Error 응답)는 "미구현".

주의 — 이 표지 통계는 최초 감사 시점 기록이다. 당시 지적된 "상수는 true인데
핸들러 없음" 불일치는 이후 전부 해소됐다: 지원 상수 13개 전부에 핸들러가 있고,
iOS 전용인 isGetDeclaredAgeRangeSupported만 false가 정답이라 그렇게 주입한다.
현행 총계는 위 갱신 절(실동작 58 · 목업 37 · 로그만 2)이 정본이다.

## 와이어 추출 실측 (index.js)

| 추출법 | 호출 지점 | 고유 이름 |
|---|---|---|
| `callAsyncMethod("이름")` | 70 | 60 |
| `callEventMethod("이름")` | 11 | 11 |
| `getConstant("이름")` | 35 | 23 |

고유 이름 합계 94개. 명세 인벤토리 97건은 SDK API 단위(상수 6종·globals 등 포함)라
와이어 이름 수와 1:1로 대응하지 않는다. 전체 와이어 목록은 부록 A·B 참조.

별칭 (index.js에서 확인): `getUserKeyForGame = getAnonymousKey`,
`grantPromotionRewardForGame = grantPromotionReward`,
`clearItems -> clearStorage` (clearItems가 callAsyncMethod("clearStorage") 호출),
`createSubscriptionPurchaseOrder -> requestSubscriptionPurchase` (이벤트 와이어).

분류 열의 뜻: 실동작 = 기기 로컬에서 실제 효과, 목업 응답 = 계약 형태의 응답·콜백만 재현,
로그만 = 기록만 하고 미지원을 돌려주는 것이 정본인 항목.

## 3.0 호스트 주입 표면

| # | 기능명 (SDK API) | 와이어 메서드 | 분류 | 공개 출처 | 계약 요약 | 셸 구현 상태 | 검증 |
|---|---|---|---|---|---|---|---|
| H1 | window.ReactNativeWebView (postMessage 전송 객체) | (전송 계층) ReactNativeWebView.postMessage | 실동작 | 실측: 앱들의 tossBridge() | 페이지→호스트 {type:'bridge',body:{method,eventId,args},bridgeId} JSON 문자열 전송 | 구현됨 | 프로브 |
| H2 | 응답 채널 (nativeEmitterMap/nativeEmitter) | (응답) emitter.emit(method+'-'+eventId, data, throwOccurred) | 실동작 | 실측: tossBridgeCall | 성공 시 (data,false), 실패 시 (Error객체,true). Error 형태 {__instanceof:'Error',name,message} | 구현됨 | 프로브 |
| H3 | 이벤트 채널 | postMessage/appsInTossEvent | 실동작 | 실측: tossEventMethod | envelope {subscriptionId,kind:'event'\|'error',payload}. 구독은 __subscribeAppEvent/__unsubscribeAppEvent. 모의 tossBridge 심(mock-toss-bridge.js)이 이 채널 위에 tossBridge()/tossBridgeCall()을 얹는다 | 구현됨 | 프로브 |
| H4 | window.__appsInToss (ads 하위 포함) | (직접 객체) __appsInToss.ads.* | 실동작 | 실측: 자체 번들의 저장 헬퍼 | ads.initialize/attachBanner/destroy/destroyAll 직접 호출 객체. 아래 TossAds 항목과 동일 계약 | 구현됨 | 프로브 |
| H5 | window.__appsInTossConstants | (상수 객체) getConstant 전체 | 실동작 | 실측: 자체 번들의 뒤로가기 헬퍼 | 페이지 로드 전 주입되는 상수 객체. 개별 상수는 부록 B와 3.1 Environment 항목 참조 | 구현됨 | 프로브 |
| H6 | intoss:// 앱 간 이동 | (WebView 이동 가로채기) intoss://<앱이름> | 실동작 | 팩토리 E2E 요구 + 셸 자체 실측 (INTOSS-ROUTING-RESULT) | intoss://<앱이름> 이동을 가로채 셸 안 번들로 전환. 이름은 bundle.json config.appName 기준(표시 이름도 허용). 없는 앱이면 안내 다이얼로그 + 브릿지 로그. intoss-private://<앱이름>?_deploymentId=<uuid> 테스트 링크는 셸이 가로채 deploymentId로 기기 안 번들을 찾아 실행·판정한다. 번들 자체를 콘솔에서 받는 경로는 없다(다운로드 도구 없음, 실토스는 로그인 본인 계정으로 수신). 번들이 기기에 없으면 안내 다이얼로그 | 구현됨 | 수동 |
| H7 | 모의 tossBridge (window.tossBridge·tossBridgeCall·nativeEmitter) | (직접 객체) android/assets/mock-toss-bridge.js | 목업 응답 | 자사 앱 관측 — 공개 SDK 번들에는 tossBridge·nativeEmitter 문자열이 없다. 실호스트가 주입하는 내부 표면을 자사 미니앱의 직접 호출 관측으로 재현 | tossBridge(method,args)/tossBridgeCall 호출 표면과 emitter 이벤트 채널을 H1~H3 전송 계층 위에 얹는다. 광고 결과 주입(프로필 adLoadOutcome/adShowOutcome: loaded/failed/1005, shown/failed/1005)과 eventLog 인메모리 기록(get_event_log 대조)을 포함한다. 실광고 송출·실 eventLog 적재는 검증하지 않는다. 실호스트 1005 전달 형태는 미검증 | 구현됨 | 프로브 |

## 3.1 순서 1 — 실사용

| # | 기능명 (SDK API) | 와이어 메서드 | 분류 | 공개 출처 | 계약 요약 | 셸 구현 상태 | 검증 |
|---|---|---|---|---|---|---|---|
| 1-01 | Analytics.log | eventLog | 목업 응답 | SDK d.ts EventLogParams | (params:{log_name,logData?})=>Promise<void>. sandbox에서는 전송 없이 콘솔 출력만. eventLog 호출은 인메모리로 기록(상한 500건)해 get_event_log로 대조 가능 | 구현됨 | 프로브 |
| 1-02 | Analytics.screen | eventLog | 목업 응답 | SDK d.ts | screen 타입 로그 파라미터 => Promise<void>. 전송 없음이 sandbox 정본 거동 | 구현됨 | 프로브 |
| 1-03 | Analytics.impression | eventLog | 목업 응답 | SDK d.ts | impression 타입 로그 => Promise<void> | 구현됨 | 프로브 |
| 1-04 | Analytics.click | eventLog | 목업 응답 | SDK d.ts | click 타입 로그 => Promise<void> | 구현됨 | 프로브 |
| 1-05 | File.saveBase64Data | saveBase64Data | 실동작 | SDK d.ts SaveBase64DataParams | ({data,fileName,mimeType})=>Promise<void>. 실패 시 Error 응답 | 구현됨 | 프로브 |
| 1-06 | Share.getTossShareLink / getTossShareLink | getTossShareLink | 목업 응답 | SDK d.ts: getTossShareLink(path, ogImageUrl?)=>Promise<string> | 인자 url/path => {shareLink} 반환. 셸은 프로필 접두사+결정적 해시 가짜 링크 | 구현됨 | 프로브 |
| 1-07 | Share.share / share | share | 목업 응답 | SDK d.ts: share({message})=>Promise<void> | ({message})=>Promise<void>. 셸은 공유 시트 흉내 패널 표시, 실전송 없음 | 구현됨 | 수동 |
| 1-08 | TossAds.initialize | __appsInToss.ads.initialize (직접 객체) | 목업 응답 | SDK d.ts TossAds InitializeOptions | (opts{sdkVersion,callbacks}) — onInitialized 콜백 발화 | 구현됨 | 프로브 |
| 1-09 | TossAds.attachBanner | __appsInToss.ads.attachBanner (직접 객체) | 목업 응답 | SDK d.ts AttachBannerOptions/Result | (adGroupId, el, opts)=>{slotId,destroy()}. 자리 표시 슬롯 삽입 후 onAdRendered 콜백 | 구현됨 | 수동 |
| 1-10 | TossAds.destroy | __appsInToss.ads.destroy (직접 객체) | 목업 응답 | SDK d.ts | (slotId)=>void. 슬롯 DOM 제거 | 구현됨 | 수동 |
| 1-11 | TossAds.destroyAll | __appsInToss.ads.destroyAll (직접 객체) | 목업 응답 | SDK d.ts | ()=>void. 전 슬롯 제거 | 구현됨 | 수동 |
| 1-12 | loadFullScreenAd | loadFullScreenAd (이벤트 와이어) | 목업 응답 | SDK d.ts LoadFullScreenAdEvent | 구독형. 이벤트 순서: loaded. 인자 {adGroupId}. 프로필 adLoadOutcome으로 loaded/failed/1005 주입 가능 (failed는 kind:'error' 발화, 1005는 {type:'failed',code:'1005'} 이벤트 발화 — 실호스트 1005 전달 형태는 미검증) | 구현됨 | 프로브 |
| 1-13 | showFullScreenAd | showFullScreenAd (이벤트 와이어) | 목업 응답 | SDK d.ts ShowFullScreenAdEvent | 구독형. 순서: requested→show→impression→(userEarnedReward)→dismissed. 가짜 전면 광고 표시. 프로필 adShowOutcome으로 shown/failed/1005 주입 가능 (failed는 requested 뒤 failedToShow, 1005는 {type:'failed',code:'1005'} 발화 — 실호스트 1005 전달 형태는 미검증). clicked는 실광고가 없어 미발화 | 구현됨 | 프로브 |
| 1-14 | graniteEvent (backEvent·homeEvent) | __subscribeAppEvent: backEvent / homeEvent | 실동작 | SDK d.ts GraniteEvent | 구독 후 기기 뒤로가기=backEvent, 홈 이동=homeEvent 발화. 페이로드 {} | 구현됨 | 스위트 |
| 1-15 | Screen.close / closeView | closeView | 실동작 | SDK d.ts closeView | ()=>Promise<void>. 셸 미니앱 뷰를 실제로 닫고 홈으로 복귀 | 구현됨 | 프로브 |
| 1-16 | Environment 상수: deviceId | getConstant('deviceId') | 실동작 | SDK d.ts | 문자열 상수. 셸은 프로필 deviceId 주입 | 구현됨 | 프로브 |
| 1-17 | Environment 상수: groupId | getConstant('groupId') | 실동작 | SDK d.ts | 문자열 상수. 프로필 groupId | 구현됨 | 프로브 |
| 1-18 | Environment 상수: operationalEnvironment (environment) | getConstant('operationalEnvironment') | 실동작 | SDK d.ts: 'toss'\|'sandbox' | 셸은 계약대로 'sandbox' 반환 | 구현됨 | 프로브 |
| 1-19 | Environment 상수: tossAppVersion | getConstant('tossAppVersion') | 실동작 | SDK d.ts | 문자열 상수. 프로필 tossAppVersion (기본 5.261.0) | 구현됨 | 프로브 |
| 1-20 | Environment 상수: deploymentId | getConstant('deploymentId') | 실동작 | SDK d.ts | 로드한 번들의 실 deploymentId 주입 | 구현됨 | 프로브 |
| 1-21 | Environment 상수: initialURL | getConstant 계열 (상수 객체 필드) | 실동작 | 명세 3.1 | 진입 URL 상수. bootstrapJs에 없음 | 미구현 | 프로브 |
| 1-22 | getAppsInTossGlobals | getConstant('appsInTossGlobals') | 실동작 | SDK d.ts AppsInTossGlobals | {deploymentId,brandDisplayName,brandIcon,brandPrimaryColor}. 프로필·번들값으로 주입 (brandIcon은 빈 문자열) | 구현됨 | 프로브 |

## 3.2 순서 2 — 기기 로컬 완결

| # | 기능명 (SDK API) | 와이어 메서드 | 분류 | 공개 출처 | 계약 요약 | 셸 구현 상태 | 검증 |
|---|---|---|---|---|---|---|---|
| 2-01 | Clipboard.getText | getClipboardText | 실동작 | SDK d.ts | ()=>Promise<string>. 권한 오류 시 GetClipboardTextPermissionError 계열 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-02 | Clipboard.setText | setClipboardText | 실동작 | SDK d.ts | (text:string)=>Promise<void> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-03 | Storage.getItem | getStorageItem | 실동작 | SDK d.ts | (key)=>Promise<string\|null> 계열 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-04 | Storage.getItems | getStorageItems | 실동작 | SDK d.ts | (keys)=>Promise<레코드> 계열 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-05 | Storage.setItem | setStorageItem | 실동작 | SDK d.ts | (key,value)=>Promise<void> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-06 | Storage.setItems | setStorageItems | 실동작 | SDK d.ts | (레코드)=>Promise<void> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-07 | Storage.removeItem | removeStorageItem | 실동작 | SDK d.ts | (key)=>Promise<void> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-08 | Storage.clearItems (별칭 clearStorage) | clearStorage | 실동작 | SDK d.ts | ()=>Promise<void> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-09 | SafeArea.get (getSafeAreaInsets) | getConstant('safeAreaInsets') | 실동작 | SDK d.ts | {top,bottom,left,right} 인셋 상수. bootstrapJs에 safeAreaInsets 없음 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-10 | SafeArea.subscribe | safeAreaInsetsChange (이벤트 와이어) | 실동작 | SDK d.ts | 구독형. 인셋 변경 시 SafeAreaInsets 페이로드 발화 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-11 | Device.openURL | openURL | 실동작 | SDK d.ts | (url)=>Promise<void>. 기본 브라우저로 열기 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-12 | Device.triggerHapticFeedback / generateHapticFeedback | generateHapticFeedback | 실동작 | SDK d.ts | (options:HapticFeedbackOptions)=>Promise<void> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-13 | Environment.getNetworkStatus | getNetworkStatus | 실동작 | SDK d.ts | ()=>Promise<NetworkStatus> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-14 | Environment.getServerTime | getServerTime | 목업 응답 | SDK d.ts | ()=>Promise<number\|undefined>. 상수 isGetServerTimeSupported=true로 주입되나 와이어 핸들러 없음 | 미구현 | 프로브 |
| 2-15 | File.openPDFViewer | openPDFViewer | 실동작 | SDK d.ts | (params:OpenPDFViewerParams)=>Promise<'CLOSE'>. 상수 isOpenPDFViewerSupported=true로 주입되나 핸들러 없음 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-16 | Screen.setScreenAwakeMode | setScreenAwakeMode | 실동작 | SDK d.ts | (options)=>Promise<void> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-17 | Screen.setSecureScreen | setSecureScreen | 실동작 | SDK d.ts | (options)=>Promise<void> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-18 | Screen.setDeviceOrientation | setDeviceOrientation | 실동작 | SDK d.ts | (options:SetDeviceOrientationOptions)=>Promise<void> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-19 | Screen.setIosSwipeGestureEnabled | setIosSwipeGestureEnabled | 로그만 | SDK d.ts | iOS 전용. 안드로이드 셸에서는 미지원이 정답 (명세 분류 로그만, 셸은 Error 응답) | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-20 | NavigationBar.setOptions | setNavigationBarOptions | 실동작 | SDK d.ts | (options:SetNavigationBarOptions)=>Promise<void> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-21 | Device.fetchAlbumPhotos (getPhotos) | fetchAlbumPhotos | 실동작 | SDK d.ts | (options?)=>Promise<ImageResponse[]>. 권한 오류 타입 있음 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-22 | Device.fetchAlbumItems (getAlbumItems) | fetchAlbumItems | 실동작 | SDK d.ts | (options:FetchAlbumItemsOptions)=>Promise<AlbumItemResponse[]>. 상수 isFetchAlbumItemsSupported 주입 없음 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-23 | Device.openCamera | openCamera | 실동작 | SDK d.ts | (options?)=>Promise<ImageResponse>. 권한 오류 타입 있음 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-24 | Device.getCurrentLocation | getCurrentLocation | 실동작 | SDK d.ts | (options:GetCurrentLocationOptions)=>Promise<Location> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-25 | Device.startUpdateLocation (subscribeLocation) | startUpdateLocation (이벤트 와이어) | 실동작 | SDK d.ts | 구독형. 위치 갱신 이벤트 발화 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-26 | Device.fetchContacts (getContacts) | fetchContacts | 실동작 | SDK d.ts | (options:FetchContactsOptions)=>Promise<FetchContactsResult> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-27 | Device.locale 상수 | getConstant('locale') | 실동작 | SDK d.ts | 문자열 상수. 프로필 locale (기본 ko-KR) | 구현됨 | 프로브 |
| 2-28 | Device.platformOS 상수 (os) | getConstant('platformOS') | 실동작 | SDK d.ts | 'android' 주입 | 구현됨 | 프로브 |
| 2-29 | getPermission | getPermission | 실동작 | SDK d.ts | (permission:{name})=>Promise<PermissionStatus> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-30 | openPermissionDialog | openPermissionDialog | 실동작 | SDK d.ts | (permission)=>Promise<PermissionDialogResult> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-31 | requestPermission | requestPermission | 실동작 | SDK d.ts | (permission:{name})=>Promise<PermissionStatus> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 2-32 | Migration.requestWebStorageMigration (getOriginStorage) | requestWebStorageMigration | 실동작 | SDK d.ts | ()=>Promise<OriginStorageDump> 계열 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |

## 3.3 순서 3 — 서버·계정 연동 (목업 전용 범위)

| # | 기능명 (SDK API) | 와이어 메서드 | 분류 | 공개 출처 | 계약 요약 | 셸 구현 상태 | 검증 |
|---|---|---|---|---|---|---|---|
| 3-01 | TossAuth.appLogin (login) | appLogin | 목업 응답 | SDK d.ts | ()=>Promise<AppLoginResponse> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-02 | TossAuth.getIsTossLoginIntegratedService (isIntegrated) | getIsTossLoginIntegratedService | 목업 응답 | SDK d.ts | ()=>Promise<boolean> 계열 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-03 | TossAuth.appsInTossSignTossCert (sign) | appsInTossSignTossCert | 목업 응답 | SDK d.ts | (params:AppsInTossSignTossCertParams)=>Promise<서명 결과> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-04 | User.createAnonymousKeyAuthCode | createAnonymousKeyAuthCode | 목업 응답 | SDK d.ts | ()=>Promise<CreateAnonymousKeyAuthCodeResponse> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-05 | User.getAnonymousKey | getAnonymousKey | 목업 응답 | SDK d.ts | ()=>Promise<GetAnonymousKeyResponse>. 별칭 getUserKeyForGame 동일 와이어 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-06 | User.getConsentedUserData | getConsentedUserData | 목업 응답 | SDK d.ts | (options:GetConsentedUserDataOptions)=>Promise<ConsentedUserData\|undefined>. 상수 isGetConsentedUserDataSupported=true 주입되나 핸들러 없음 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-07 | User.getDeclaredAgeRange | getDeclaredAgeRange | 목업 응답 | SDK d.ts | (params:GetDeclaredAgeRangeParams)=>Promise<DeclaredAgeRange>. 상수 isGetDeclaredAgeRangeSupported=true 주입되나 핸들러 없음 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-08 | TossPay.checkoutPayment (authorize) | checkoutPayment | 목업 응답 | SDK d.ts | (options:CheckoutPaymentOptions)=>Promise<CheckoutPaymentResult> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-09 | TossPay.authorizeSubscription (구독 결제 승인) | requestTossPayPaysBilling (공유 와이어) | 목업 응답 | SDK d.ts·번들 코드 | SDK가 authorizeSubscription을 requestTossPayPaysBilling 와이어로 호출한다 (0.4.1 확인). 별도 와이어 없음 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-10 | TossPay.requestTossPayPaysBilling | requestTossPayPaysBilling | 목업 응답 | SDK d.ts | (options)=>Promise<RequestTossPayPaysBillingResult>. 상수 isRequestTossPayPaysBillingSupported=false 주입 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-11 | IAP.createOneTimePurchaseOrder | requestOneTimePurchase (이벤트 와이어) | 목업 응답 | SDK d.ts | 구독형 주문 이벤트. 상수 isRequestOneTimePurchaseSupported=false 주입 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-12 | IAP.createSubscriptionPurchaseOrder | requestSubscriptionPurchase (이벤트 와이어) | 목업 응답 | SDK d.ts | 구독형. 별칭 createSubscriptionPurchaseOrder가 이 이벤트로 연결됨 (index.js) | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-13 | IAP.getProductItemList | iapGetProductItemList | 목업 응답 | SDK d.ts | ()=>Promise<IapGetProductItemListResult> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-14 | IAP.getPendingOrders | getPendingOrders | 목업 응답 | SDK d.ts | ()=>Promise<GetPendingOrdersResult> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-15 | IAP.getCompletedOrRefundedOrders | getCompletedOrRefundedOrders | 목업 응답 | SDK d.ts | (params?)=>Promise<CompletedOrRefundedOrdersResult> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-16 | IAP.completeProductGrant | completeProductGrant / processProductGrant | 목업 응답 | SDK d.ts | 상품 지급 완료 처리. index.js에서 processProductGrant가 복수 경로로 호출됨 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-17 | IAP.getSubscriptionInfo | getSubscriptionInfo | 목업 응답 | SDK d.ts | (args)=>Promise<IapSubscriptionInfoResult> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-18 | Promotion.grantReward / grantPromotionReward | grantPromotionReward | 목업 응답 | SDK d.ts | (params:GrantPromotionRewardParams)=>Promise<GrantPromotionRewardResult>. 별칭 grantPromotionRewardForGame 동일 와이어 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-19 | Promotion.contactsViral (openContactsInvite) | contactsViral (이벤트 와이어) | 목업 응답 | SDK d.ts | 구독형. ContactsViral 이벤트 (close/success/reward 계열) | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-20 | Viral.getCampaign | getViralCampaign | 목업 응답 | SDK d.ts | (options:GetCampaignOptions)=>Promise<캠페인> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-21 | Viral.share | shareViralCampaign | 목업 응답 | SDK d.ts | ()=>Promise<공유 결과> 계열 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-22 | Viral.track | trackViral | 목업 응답 | SDK d.ts | (options:TrackOptions)=>Promise<void> 계열 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-23 | Review.requestReview / requestMiniAppReview | requestMiniAppReview | 목업 응답 | SDK d.ts | ()=>Promise<void> 계열. 상수 isRequestReviewSupported=true 주입되나 핸들러 없음 | 미구현 | 수동 |
| 3-24 | Notification.requestNotificationAgreement | requestNotificationAgreement (이벤트 와이어) | 목업 응답 | SDK d.ts | 구독형. NotificationAgreementResult 페이로드 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-25 | GoogleAdMob.getCachedStatus (isLoaded 계열) | getCachedStatusAppsInTossAdmob | 목업 응답 | SDK d.ts | ()=>Promise<로드 상태>. 상수 is*AdmobSupported 전부 false 주입 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-26 | GoogleAdMob.loadAppsInTossAdMob | loadAppsInTossAdmob | 목업 응답 | SDK d.ts | (params:LoadAdMobParams)=>Promise<LoadAdMobResult> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-27 | GoogleAdMob.showAppsInTossAdMob | showAppsInTossAdmob (이벤트 와이어) | 목업 응답 | SDK d.ts | 구독형 ShowAdMobEvent | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-28 | Game.getGameCenterGameProfile | getGameCenterGameProfile | 목업 응답 | SDK d.ts | ()=>Promise<GameCenterGameProfileResponse> | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-29 | Game.openGameCenterLeaderboard | openGameCenterLeaderboard | 목업 응답 | SDK d.ts | ()=>Promise<void> 계열 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-30 | Game.submitGameCenterLeaderBoardScore | submitGameCenterLeaderBoardScore | 목업 응답 | SDK d.ts | (score)=>Promise<SubmitGameCenterLeaderBoardScoreResponse> 계열 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-31 | Game.gameInfoOverlayHidden (subscribeInfoOverlayHidden) | gameInfoOverlayHidden (이벤트 와이어) | 목업 응답 | SDK d.ts | 구독형 오버레이 숨김 이벤트 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-32 | Game.getUserKeyForGame (=getAnonymousKey 별칭) | getAnonymousKey | 목업 응답 | SDK d.ts | getUserKeyForGame = getAnonymousKey (index.js 별칭, v2 호환) | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-33 | Game.grantPromotionRewardForGame (=grantPromotionReward 별칭) | grantPromotionReward | 목업 응답 | SDK d.ts | grantPromotionRewardForGame = grantPromotionReward (index.js 별칭, v2 호환) | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-34 | partner.addAccessoryButton | addAccessoryButton | 목업 응답 | SDK d.ts | (params:AddAccessoryButtonParams)=>Promise<void> 계열 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-35 | partner.removeAccessoryButton | removeAccessoryButton | 목업 응답 | SDK d.ts | ()=>Promise<void> 계열 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |
| 3-36 | appsInTossEvent | (이벤트 전송 계층 자체) | 목업 응답 | SDK d.ts AppsInTossEvent | 전송 채널(H3)은 구현됐으나 이 구독 자체의 발화 로직은 없음 | 부분 | 프로브 |
| 3-37 | tdsEvent | (이벤트 구독) | 목업 응답 | SDK d.ts | SDK d.ts TdsEvent. 유일한 이벤트 navigationAccessoryEvent {id} — 액세서리 버튼 탭 때 발화 (0.4.1 등재) | 미구현 | 구독 접수·발화 없음 |
| 3-38 | onVisibilityChangedByTransparentServiceWeb | onVisibilityChangedByTransparentServiceWeb (이벤트 와이어) | 목업 응답 | SDK d.ts | 구독형 가시성 변경 이벤트. Router 구독 처리 없음 | 미구현 | BridgeRouter default 분기: UNIMPLEMENTED 로그 + Error 응답 |

## 부록 A — async 와이어 메서드 고유 60개 (index.js 실측)

`addAccessoryButton`, `appLogin`, `appsInTossSignTossCert`, `checkoutPayment`,
`clearStorage`, `closeView`, `completeProductGrant`, `createAnonymousKeyAuthCode`,
`eventLog`, `fetchAlbumItems`, `fetchAlbumPhotos`, `fetchContacts`,
`generateHapticFeedback`, `getAnonymousKey`, `getCachedStatusAppsInTossAdmob`,
`getClipboardText`, `getCompletedOrRefundedOrders`, `getConsentedUserData`,
`getCurrentLocation`, `getDeclaredAgeRange`, `getGameCenterGameProfile`,
`getIsTossLoginIntegratedService`, `getNetworkStatus`, `getPendingOrders`,
`getPermission`, `getServerTime`, `getStorageItem`, `getStorageItems`,
`getSubscriptionInfo`, `getTossShareLink`, `getViralCampaign`, `grantPromotionReward`,
`iapCreateOneTimePurchaseOrder`, `iapGetProductItemList`, `loadAppsInTossAdmob`,
`openCamera`, `openGameCenterLeaderboard`, `openPDFViewer`, `openPermissionDialog`,
`openURL`, `processProductGrant`, `removeAccessoryButton`, `removeStorageItem`,
`requestMiniAppReview`, `requestPermission`, `requestTossPayPaysBilling`,
`requestWebStorageMigration`, `saveBase64Data`, `setClipboardText`,
`setDeviceOrientation`, `setIosSwipeGestureEnabled`, `setNavigationBarOptions`,
`setScreenAwakeMode`, `setSecureScreen`, `setStorageItem`, `setStorageItems`,
`share`, `shareViralCampaign`, `submitGameCenterLeaderBoardScore`, `trackViral`

이벤트 와이어 고유 11개: `contactsViral`, `gameInfoOverlayHidden`, `loadFullScreenAd`,
`onVisibilityChangedByTransparentServiceWeb`, `requestNotificationAgreement`,
`requestOneTimePurchase`, `requestSubscriptionPurchase`, `safeAreaInsetsChange`,
`showAppsInTossAdmob`, `showFullScreenAd`, `startUpdateLocation`.
구독 발화는 0.4.1 기준 광고·구매·위치·인셋·가시성·게임 오버레이·
액세서리 등 호스트 사건이 있는 것 전부 연결돼 있다 (상세는 갱신 절).

## 부록 B — 호스트 상수 고유 23개 (index.js 실측) 와 셸 주입 여부

| 상수 | 셸 주입 |
|---|---|
| deploymentId, deviceId, groupId, operationalEnvironment, tossAppVersion, locale, platformOS, schemeUri, appsInTossGlobals | 예 (bootstrapJs) |
| isLoadFullScreenAdSupported, isShowFullScreenAdSupported, isOpenPDFViewerSupported, isGetServerTimeSupported, isRequestReviewSupported, isGetConsentedUserDataSupported | 예, true (isLoad/isShowFullScreenAdSupported는 프로필 adLoadSupported/adShowSupported 반영, 기본 true) |
| isGetDeclaredAgeRangeSupported | 예, false (iOS 전용 API — 안드로이드 정답값. 핸들러는 UNSUPPORTED_OS 응답) |
| isGetCachedStatusAppsInTossAdmobSupported, isLoadAppsInTossAdmobSupported, isShowAppsInTossAdmobSupported, isRequestOneTimePurchaseSupported, isRequestTossPayPaysBillingSupported | 예 (전부 true — 0.4.1 정정) |
| isFetchAlbumItemsSupported, safeAreaInsets | 예 (0.4.1 정정 — 감사 시점 기록이 낡았음) |

## 검증 방법 열의 뜻

- 프로브: 내장 환경 프로브 페이지와 기기 검증 스크립트로 주입 표면·브릿지 왕복을 확인.
- 스위트: 웹/호스트 환경 갈라짐 케이스 스위트로 판정 지점을 확인.
- 수동: 화면 패널·다이얼로그 등 사람 눈으로 확인.
