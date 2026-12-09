# 목업 실동작화 분류 — 1단계 분류만 (구현 없음)

- 작성일: 2026-12-09
- 범위: 분류만 한다. 코드는 고치지 않았고, 카탈로그도 고치지 않았다.
- 정본: `docs/CATALOG.md` 머리말 재판정 총계(실동작 47 · 목업 47 · 로그만 3 · 부분 0 · 미구현 0, 97행),
  `android/src/dev/miniappshell/BridgeRouter.java`(BR),
  `android/src/dev/miniappshell/MainActivity.java`(MA),
  감사 `~/workspace/archive/miniapp-test-shell-internal-20261208/verification/AUDIT-FUNCTION-CODE.md`,
  수리 `~/workspace/archive/miniapp-test-shell-internal-20261208/verification/FIX-041-RESULT.md`.
- 공개 계약 출처: `@apps-in-toss/web-framework` 타입 정의. 주의: jsdelivr CDN 최신본
  (`dist/index.d.ts`, 1,123줄)은 카탈로그가 인용한 2,691줄본과 버전이 다르다.
  최신본에는 `getServerTime`·`getTossShareLink` 등 일부 와이어명이 최상위 선언에 없고,
  API가 네임스페이스 객체(`Device.*`, `TossAuth.*` 등) 안에 들어 있다.
  아래 계약 요지는 카탈로그 본문 + 최신 d.ts에서 확인된 타입
  (`AppLoginResponse`, `GetAnonymousKeyResponse`, `OpenPDFViewerParams`/`OpenPDFViewerResult='CLOSE'`,
  `CheckoutPaymentResult`, `RequestTossPayPaysBillingResult`, `EventLogParams`,
  `NotificationAgreementResult`, `ContactsViralEvent`, `IapGetProductItemListResult`,
  `GrantPromotionRewardResponse`, `GetViralCampaignResponse`, `ShareViralCampaignParams`,
  `TrackViralParams`, `GameCenterGameProfileResponse`) + BR 코드로 대조했다.
  버전 차이로 d.ts에서 직접 확인이 안 된 항목은 카탈로그 본문 계약 요지를 따르고 그 뜻을 표에 적었다.
  특정 앱의 내부 구현은 근거로 쓰지 않았다.

## 1. 목업 47건 검증

### 1.1 목록 검증 — 지시 목록과 일치 (정정 없음)

| 순서 | 지시 목록 | 건수 | 대조 결과 |
|---|---|---|---|
| 순서 1 | 1-01, 1-02, 1-03, 1-04, 1-06, 1-07, 1-08, 1-09, 1-10, 1-11, 1-12, 1-13 | 12 | 일치. 1-05(`saveBase64Data`)는 실동작이라 제외되는 것이 맞다 (BR:270, MediaStore 실저장) |
| 순서 2 | 2-14, 2-15 | 2 | 일치. 나머지 순서 2는 실동작 28 + 로그만 1(2-19)이다 |
| 순서 3 | 3-01, 3-02, 3-04, 3-05, 3-06, 3-07, 3-08, 3-09, 3-10, 3-11, 3-12, 3-13, 3-14, 3-15, 3-16, 3-17, 3-18, 3-19, 3-20, 3-21, 3-22, 3-23, 3-24, 3-25, 3-26, 3-27, 3-28, 3-29, 3-30, 3-31, 3-32, 3-33, 3-38 | 33 | 일치. 제외된 순서 3 행은 3-03(로그만), 3-34·3-35·3-36(실동작), 3-37(로그만) 5건이다 |
| 합계 | | **47** | 카탈로그 머리말 목업 47과 일치 |

### 1.2 산수 대조 — 감사 시점 44건 → 0.4.1 이후 47건, 맞다

감사 재판정(2026-12-07): 실동작 45 · **목업 44** · 로그만 5 · 부분 1 · 미구현 2 (합계 97).
0.4.1 수리(FIX-041-RESULT.md)로 바뀐 행은 다섯 건이다:

| 행 | 감사 시점 | 0.4.1 이후 | 코드 근거 (공개 트리에서 확인) |
|---|---|---|---|
| 1-21 initialURL | 미구현 | 실동작 | MA:1994 `c.put("initialURL", sessionInitialUrl)` |
| 3-09 authorizeSubscription | 미구현 | 목업 | 별도 와이어 없음. SDK가 `requestTossPayPaysBilling` 와이어로 호출하므로 BR:643 핸들러가 커버 |
| 3-31 gameInfoOverlayHidden | 로그만 | 목업 | BR:1031 `fireGameInfoOverlayHidden()`, 리더보드 목업 패널 닫힘 때 호출 (BR:792) |
| 3-38 onVisibilityChangedByTransparentServiceWeb | 로그만 | 목업 | BR:1040 `fireVisibilityChanged(boolean)`, 실행 화면 진입·이탈 때 호출 (MA:643-644) |
| 2-10 safeAreaInsetsChange | 부분 | 실동작 | MA:430-435 인셋 리스너 → BR:1049 `fireSafeAreaInsetsChanged()`로 실변경 때 재발화 |

재계산: 목업 44 + 3-09 + 3-31 + 3-38 = **47** ✓.
실동작 45 + 1-21 + 2-10 = **47** ✓. 로그만 5 − 3-31 − 3-38 = **3** (2-19, 3-03, 3-37) ✓.
부분 1 − 2-10 = 0 ✓. 미구현 2 − 1-21 − 3-09 = 0 ✓. 합계 47+47+3+0+0 = 97 ✓.
카탈로그 머리말 총계와 일치한다. 지시가 말한 "3-09(미구현→목업), 3-31·3-38(로그만→목업)" 산수는 맞다.

### 1.3 분류 기준 (지시 그대로)

- (a) 실동작화 가능: 고정값 반환·콜백만 발화를 실제 상태·실제 기기 API·실제 저장/네트워크 동작으로 교체할 수 있는 경우.
  카탈로그에 없는 거동은 추가하지 않고 공개 계약만 재현한다.
- (b) 목업 유지 정당: 실물 서버·계정·결제·광고 인벤토리가 없어 목업이 곧 계약인 경우,
  로그 적재 자체가 sandbox 계약인 경우, 기기 로컬로 실현할 공개 계약이 없는 경우.
- 경계: 어느 쪽이든 억지로 몰지 않고 양쪽 근거를 적는다.

## 2. 분류표

범례: BR = `BridgeRouter.java`, MA = `MainActivity.java` (둘 다 `android/src/dev/miniappshell/` 아래).
판정 열의 `경계`는 (a)/(b) 어느 쪽으로도 단정하지 않은 것이다.

| # | 기능명 | 와이어 | 판정 | 근거 (코드 위치 + SDK 계약 요지) | 실동작화 방안 (a인 경우 한 줄) |
|---|---|---|---|---|---|
| 1-01 | Analytics.log | eventLog | b | BR:265 전송 없이 null 응답. 계약 `EventLogParams => Promise<void>`, 카탈로그 명시 "sandbox에서는 전송 없이 콘솔 출력만이 정본 거동". 로컬로 만들 실체(전송 대상)가 없고, 전송 없음 자체가 계약이다 | — |
| 1-02 | Analytics.screen | eventLog | b | BR:265, 1-01과 동일 와이어·동일 계약. screen 타입 로그라 전송 대상이 없다 | — |
| 1-03 | Analytics.impression | eventLog | b | BR:265, 1-01과 동일 와이어·동일 계약 | — |
| 1-04 | Analytics.click | eventLog | b | BR:265, 1-01과 동일 와이어·동일 계약 | — |
| 1-06 | Share.getTossShareLink | getTossShareLink | b | BR:299 프로필 접두사 + 결정적 해시 가짜 링크. 계약은 토스 공유 링크(`{shareLink}`) 반환인데, 진짜 토스 링크(`tossminiapp.com/s/...`)는 토스 서버가 발급해야 하고 셸에 발급 경로가 없다. 로컬 URL을 돌려줘도 계약상 토스 링크가 되지 않는다 | — |
| 1-07 | Share.share | share | a | BR:291 + MA:2041 `showSharePanel` 흉내 패널, 실전송 없음. 계약 `share({message}) => Promise<void>`는 메시지 전달 자체라 안드로이드 시스템 공유 시트(`ACTION_SEND`)가 계약을 그대로 만족한다 | `ACTION_SEND` 실공유 시트로 교체하고 사용자가 고른 대상으로 실제 전송 |
| 1-08 | TossAds.initialize | __appsInToss.ads.initialize | b | MA:2527 ADS_SHIM_JS, `onInitialized` 콜백만 발화. 광고 SDK 초기화에 실물 광고 SDK·계정·인벤토리가 없고, 셸에 붙일 공개 광고 SDK 실체가 없다 | — |
| 1-09 | TossAds.attachBanner | __appsInToss.ads.attachBanner | b | MA ADS_SHIM 자리 표시 슬롯 + `onAdRendered`. 광고 소재를 내려받을 인벤토리·네트워크가 없어 로컬로 만들 광고 실체가 없다 | — |
| 1-10 | TossAds.destroy | __appsInToss.ads.destroy | b | MA ADS_SHIM 슬롯 DOM 제거. 지우는 대상(1-09 슬롯) 자체가 목업이라 destroy만 실동작으로 바꿀 독립 실체가 없다 | — |
| 1-11 | TossAds.destroyAll | __appsInToss.ads.destroyAll | b | 1-10과 동일. 전 슬롯 제거 대상이 목업 슬롯뿐이다 | — |
| 1-12 | loadFullScreenAd | loadFullScreenAd (이벤트) | b | BR:845 구독 후 `loaded`만 발화. 전면 광고 로드에 실물 광고 인벤토리가 필요하다 | — |
| 1-13 | showFullScreenAd | showFullScreenAd (이벤트) | b | BR:857 + MA:2050 `showFakeAd`. show→impression→(reward)→dismissed 순서만 재현하고, 보여주는 광고 자체가 가짜라 실물 인벤토리 없이는 실동작이 안 된다 | — |
| 2-14 | Environment.getServerTime | getServerTime | a | BR:392 로컬 시계 + 프로필 오프셋(`System.currentTimeMillis() + profile.serverTimeOffsetMs`). 계약 `() => Promise<number\|undefined>`는 서버 시각이라 NTP 또는 HTTP Date 조회 같은 실 네트워크 조회로 교체할 수 있다 | NTP/HTTP Date 실측 서버 시각으로 교체 (프로필 오프셋 폐기) |
| 2-15 | File.openPDFViewer | openPDFViewer | a | BR:402 + MA:2128-2129 `openPdfMock` ("셸 목업 PDF 뷰어예요"). 계약 `OpenPDFViewerParams {data, filename?} => Promise<'CLOSE'>`는 받은 PDF 데이터를 실제로 보여주고 닫히면 `'CLOSE'`를 돌려주는 것이라 기기 로컬 렌더링으로 만족한다 | `PdfRenderer` 실렌더링(또는 실 PDF 뷰어 인텐트)으로 교체하고 닫힐 때 `'CLOSE'` 반환 |
| 3-01 | TossAuth.appLogin | appLogin | b | BR:572 가짜 `authorizationCode`(`"shell-auth-code-"` + 해시). 계약 `AppLoginResponse {authorizationCode, referrer}`에서 인가 코드는 토스 서버가 발급해야 유효하고, 셸에 토스 계정·서버 연동이 없어 로컬에서 유효한 코드를 만들 수 없다 | — |
| 3-02 | TossAuth.getIsTossLoginIntegratedService | getIsTossLoginIntegratedService | b | BR:583 프로필 boolean 그대로 반환. 연동 여부는 미니앱 등록의 서버 측 사실이라 로컬에 검증할 출처가 없고, 프로필 값 자체가 곧 목업이다 | — |
| 3-04 | User.createAnonymousKeyAuthCode | createAnonymousKeyAuthCode | 경계 | BR:591 결정적 코드(`"shell-code-"` + 해시) + `expiresIn: 300` 고정. (a) 근거: 로컬 난수 코드 생성 + 만료 시각 저장·강제는 실 저장/상태 동작이다. (b) 근거: 코드를 교환·검증할 실물 서버가 없어 코드의 용처(익명 키 인증)가 로컬에서 완결되지 않는다 | (a) 쪽으로 간다면: 암호학적 난수 코드 + 발급 시각 저장, 300초 만료 강제 |
| 3-05 | User.getAnonymousKey | getAnonymousKey | a | BR:603 프로필 `userHash` 고정 반환. 계약 `GetAnonymousKeyResponse {hash, type: 'HASH'}`는 익명 식별자라 로컬에서 생성·저장되는 키로 완전히 대체할 수 있다 (지시가 든 (a) 예시와 동일) | 최초 1회 로컬 난수 해시 생성·SharedPreferences 저장, 이후 동일 값 반환 |
| 3-06 | User.getConsentedUserData | getConsentedUserData | 경계 | BR:614 프로필 `consentedData`에 키가 없으면 `UNAVAILABLE` 에러. (a) 근거: 동의 요청 플로우(재요청 웹뷰/다이얼로그) + 동의 결과 로컬 저장 + 키별 조회는 실동작으로 만들 수 있다. 계약에도 `shouldRequestAgreementWhenUserDeclined`가 있다. (b) 근거: 동의 데이터 값 자체(예: 배송지)는 프로필 입력 외에 로컬 실물 출처가 없다 | (a) 쪽으로 간다면: 실 동의 요청 UI + 동의 결과 로컬 저장 후 저장값 조회 |
| 3-07 | User.getDeclaredAgeRange | getDeclaredAgeRange | b | BR:630 `UNSUPPORTED_OS` 고정 응답. iOS 전용 표면이라 안드로이드 셸에서 `UNSUPPORTED_OS`가 계약상 정답이고, 로컬로 만들 연령대 실체가 없다 | — |
| 3-08 | TossPay.checkoutPayment | checkoutPayment | b | BR:642 프로필 `payOutcome` 분기로 `success` 고정. 계약 `CheckoutPaymentResult {success, reason?}`의 결제는 `payToken`을 토스페이 서버와 교환해야 하고 실물 결제 수단·서버가 없어 로컬에서 만들 수 없다 | — |
| 3-09 | TossPay.authorizeSubscription | requestTossPayPaysBilling (공유 와이어) | b | BR:643, 3-10과 동일 핸들러. 구독 결제 승인도 토스페이 서버 교환이 전제라 3-08·3-10과 같은 사유다 | — |
| 3-10 | TossPay.requestTossPayPaysBilling | requestTossPayPaysBilling | b | BR:643 프로필 `payOutcome` 분기. 계약 `RequestTossPayPaysBillingResult {success, reason?}`는 빌링키 결제 승인이라 실물 서버 없이는 불가하다 | — |
| 3-11 | IAP.createOneTimePurchaseOrder | requestOneTimePurchase (이벤트) | b | BR:885 프로필 `iapOutcome`으로 purchased/cancelled 발화. 일회성 구매 주문은 상품·가격·결제 승인을 토스 IAP 서버가 소유하고, 셸의 로컬 주문 장부는 결제 실체가 아니라 기록일 뿐이다 | — |
| 3-12 | IAP.createSubscriptionPurchaseOrder | requestSubscriptionPurchase (이벤트) | b | BR:908, 3-11과 동일 구조. 구독 주문은 반복 결제 승인이 서버에 있어 로컬 불가다 | — |
| 3-13 | IAP.getProductItemList | iapGetProductItemList | b | BR:670 프로필 `iapProducts` 그대로 반환. 계약 `IapGetProductItemListResult {products}`의 상품 카탈로그는 서버 등록 정보라 로컬 실물 출처가 없고, 프로필 목록은 테스트 입력 그 자체다 | — |
| 3-14 | IAP.getPendingOrders | getPendingOrders | 경계 | BR:680 로컬 `pendingOrders` 장부(BR:122)를 그대로 반환. (a) 근거: 조회 대상이 이미 실 로컬 상태라 응답 자체는 고정값이 아니다. (b) 근거: 장부에 들어가는 주문의 결제·생성이 목업(3-11)이라 장부 내용의 실체가 없다 | (a) 쪽으로 간다면: 현 로컬 장부를 정본으로 유지하고, 주문 생성 경로가 실동작화될 때 함께 실동작으로 전환 |
| 3-15 | IAP.getCompletedOrRefundedOrders | getCompletedOrRefundedOrders | 경계 | BR:692 로컬 `completedOrders` 장부(BR:123) 반환, `hasNext: false` 고정. 3-14와 동일하게 장부 자체는 실 상태이나 완료·환불 전이의 실체가 없다 | 3-14와 동일 |
| 3-16 | IAP.completeProductGrant / processProductGrant | completeProductGrant / processProductGrant | 경계 | BR:706·712 로컬 장부 전이(`completeOrder`). (a) 근거: 지급 완료는 로컬 장부의 상태 전이 + 영속 기록으로 실동작화할 수 있다. (b) 근거: 실물 상품 지급(서버 엔타이틀먼트)은 셸에 없어, 전이의 의미(사용자가 실물을 얻음)는 로컬에서 검증이 안 된다 | (a) 쪽으로 간다면: 지급 완료를 영속 장부에 기록하고 조회(3-14·3-15)에 반영 |
| 3-17 | IAP.getSubscriptionInfo | getSubscriptionInfo | b | BR:719 고정 `ACTIVE`, `expiresAt: 2099-12-31` 고정. 구독 상태·만료는 서버가 소유하고, 로컬 장부로 바꿔도 결제 실체가 없어 계약상 구독 상태가 되지 않는다 | — |
| 3-18 | Promotion.grantReward | grantPromotionReward | b | BR:737 가짜 키(`"shell-reward-"` + 해시). 프로모션 코드 검증·보상 지급은 프로모션 서버가 하고 로컬에는 캠페인 실체가 없다 | — |
| 3-19 | Promotion.contactsViral | contactsViral (이벤트) | 경계 | BR:937 구독 500ms 뒤 `close {closeReason: noReward, sentRewardsCount: 0}` 고정 발화, UI 없음. (a) 근거: 연락처 선택은 실 기기 API(2-26 `fetchContacts` 실동작)로 띄울 수 있고 사용자 행동에 따라 close/success를 갈라 발화할 수 있다. (b) 근거: 초대 발송·보상 집계(`sentRewardsCount`)는 서버 없이 불가하다 | (a) 쪽으로 간다면: 실 연락처 피커 표시 후 실제 선택·취소에 따라 close/success 발화 (보상 수는 0 고정 유지) |
| 3-20 | Viral.getCampaign | getViralCampaign | b | BR:748 `viralCampaign(campaignId)` 프로필 기반 가짜 캠페인 반환. 계약 `GetViralCampaignResponse`의 캠페인 정의는 서버가 소유하고 로컬 실물 출처가 없다 | — |
| 3-21 | Viral.share | shareViralCampaign | a | BR:753 `showSharePanel(title)` 흉내 패널. 1-07과 동일하게 메시지 전달이 본체라 시스템 공유 시트가 계약을 만족한다 | 1-07과 동일: `ACTION_SEND` 실공유 시트로 교체 |
| 3-22 | Viral.track | trackViral | b | BR:759 null 응답만 반환. 추적 전송은 서버 적재가 본체이고, eventLog 계열과 동일하게 sandbox 계약상 전송 없음이 정본이라 목업이 곧 계약이다 | — |
| 3-23 | Review.requestReview | requestMiniAppReview | a | BR:762 + MA:2119 `showMockPanel("리뷰 요청", "셸 목업 리뷰 다이얼로그예요. 실제로 게시되지 않아요.")`. 계약 `() => Promise<void>`의 리뷰 요청은 안드로이드 Play Core 인앱 리뷰(`ReviewManager`)라는 실 기기 API가 그대로 있고, 다이얼로그 표시 자체가 실동작이다 | Play Core `ReviewManager` 실리뷰 다이얼로그 호출로 교체 |
| 3-24 | Notification.requestNotificationAgreement | requestNotificationAgreement (이벤트) | a | BR:929 프로필 문자열을 300ms 뒤 발화, 권한을 묻지 않는다. 계약 `NotificationAgreementResult = 'newAgreement' \| 'alreadyAgreed' \| 'agreementRejected'`는 실제 동의 상태라 안드로이드 런타임 알림 권한(`POST_NOTIFICATIONS`) 요청 결과로 그대로 매핑된다 | 실 런타임 알림 권한 요청 후 실제 결과(newAgreement/alreadyAgreed/agreementRejected) 발화 |
| 3-25 | GoogleAdMob.getCachedStatus | getCachedStatusAppsInTossAdmob | b | BR:784 로컬 `admobLoaded` 플래그(BR:124) 반환. 조회 대상인 로드 상태 자체가 실물 AdMob 로드(3-26)가 아니라 목업 플래그라, 로컬 실체가 없다 | — |
| 3-26 | GoogleAdMob.loadAppsInTossAdmob | loadAppsInTossAdmob | b | BR:766 `admobLoaded.put(adGroupId, true)` + 가짜 응답(`"shell-admob-response"`). 실 AdMob 로드에는 Google AdMob SDK·광고 단위·인벤토리가 필요하다 | — |
| 3-27 | GoogleAdMob.showAppsInTossAdmob | showAppsInTossAdmob (이벤트) | b | BR:871 `showFakeAd` 재사용. 보여줄 광고 실물이 없어 1-13과 같은 사유다 | — |
| 3-28 | Game.getGameCenterGameProfile | getGameCenterGameProfile | b | BR:805 프로필 `gameProfileFound`·`gameNickname` 분기. 게임센터 프로필은 서버 계정 데이터라 로컬 실물 출처가 없다 | — |
| 3-29 | Game.openGameCenterLeaderboard | openGameCenterLeaderboard | b | BR:790 목업 패널 + 닫힐 때 3-31 발화. 리더보드 순위 데이터는 게임센터 서버 소유라 로컬에 실물이 없다 | — |
| 3-30 | Game.submitGameCenterLeaderBoardScore | submitGameCenterLeaderBoardScore | b | BR:795 `statusCode: 'SUCCESS'` 고정. 점수 제출은 서버 기록이 본체라 로컬에서 만들 수 없다 | — |
| 3-31 | Game.gameInfoOverlayHidden | gameInfoOverlayHidden (이벤트) | 경계 | BR:1031, 목업 리더보드 패널 닫힘 때 발화 (BR:792). (a) 근거: 발화 트리거(패널 닫힘)는 실 호스트 사건이다. (b) 근거: 오버레이 자체가 목업(3-29)이라 이벤트가 알리는 대상이 실물이 아니고, 실 오버레이가 생기기 전에는 실동작이라 부를 수 없다 | (a) 쪽으로 간다면: 실 오버레이(3-29 실동작화)와 함께 전환, 단독 전환은 불가 |
| 3-32 | Game.getUserKeyForGame (=getAnonymousKey 별칭) | getAnonymousKey | a | BR:603, 3-05와 동일 와이어·동일 근거. SDK 별칭이라 3-05와 한 건으로 처리한다 | 3-05와 동일: 로컬 생성·저장 익명 키 |
| 3-33 | Game.grantPromotionRewardForGame (=grantPromotionReward 별칭) | grantPromotionReward | b | BR:737, 3-18과 동일 와이어·동일 근거. SDK 별칭이라 3-18과 한 건으로 처리한다 | — |
| 3-38 | onVisibilityChangedByTransparentServiceWeb | onVisibilityChangedByTransparentServiceWeb (이벤트) | 경계 | BR:1040, 실행 화면 진입 true·이탈 false 발화 (MA:643-644, 페이로드 boolean). (a) 근거: 발화 시점이 실 화면 전환이라 호스트 사건은 진짜다. (b) 근거: 계약상 트리거(투명 서비스 웹 가시성)는 셸에 실물이 없고 실행 화면 전환은 근사치라, 계약 그대로의 실동작은 아니다 | (a) 쪽으로 간다면: 현 발화 연결을 실동작으로 인정하고, 투명 웹 표면이 생기면 그때 트리거를 교체 |

## 3. 집계

| 판정 | 건수 | 목록 |
|---|---|---|
| (a) 실동작화 가능 | **8** | 1-07, 2-14, 2-15, 3-05, 3-21, 3-23, 3-24, 3-32 |
| (b) 목업 유지 정당 | **31** | 1-01, 1-02, 1-03, 1-04, 1-06, 1-08, 1-09, 1-10, 1-11, 1-12, 1-13, 3-01, 3-02, 3-07, 3-08, 3-09, 3-10, 3-11, 3-12, 3-13, 3-17, 3-18, 3-20, 3-22, 3-25, 3-26, 3-27, 3-28, 3-29, 3-30, 3-33 |
| 경계 | **8** | 3-04, 3-06, 3-14, 3-15, 3-16, 3-19, 3-31, 3-38 |
| 합계 | **47** | 8 + 31 + 8 = 47 ✓ |

(b) 31건의 사유 갈래: 광고 계열 6건(1-08~1-13) + 로그 적재가 계약인 계열 5건(1-01~1-04, 3-22)
+ 서버·계정·결제 계열 20건(1-06, 3-01, 3-02, 3-07, 3-08, 3-09, 3-10, 3-11, 3-12, 3-13, 3-17, 3-18,
3-20, 3-25, 3-26, 3-27, 3-28, 3-29, 3-30, 3-33).

## 4. 47 vs 38 불일치 판정

**판정: 해소되지 않았다. 목업 총계는 47이 맞고, 38은 순서 3의 행 수와 일치하는 오독으로 보인다.**

근거:

1. 38은 순서 3의 행 수(3-01~3-38)와 정확히 일치한다. 감사 문서(AUDIT-FUNCTION-CODE.md §7)에도
   구 머리말 주장이 "순서 3 '38 전부 목업'"으로 그대로 인용돼 있다. 즉 38이라는 숫자는
   카탈로그 안에 "순서 3 = 38행"이라는 형태로 이미 존재했고, 누군가 순서 3의 행 수를
   목업 총계로 잘못 읽었을 가능성이 가장 크다.
2. 순서 3의 38행 중 실제 목업은 33건뿐이다 (3-34·3-35·3-36은 실동작, 3-03·3-37은 로그만).
   순서 3만 봐도 "목업 38건"은 성립하지 않는다.
3. 다른 셈으로도 38은 안 나온다. 감사 시점 목업은 44건, 0.4.1 이후 목업은 47건(§1.2 산수),
   (a) 판정 건수는 8건, 경계 포함 (a)+경계는 16건이다. 어느 쪽도 38이 아니다.
4. 따라서 지시의 "목업 38건"은 정정 대상이고, 이 분류표(목업 47건)가 보고 자료다.
   후속 작업은 47건을 기준으로 하고, 38이라는 숫자는 쓰지 않는 것이 맞다.

## 5. (a) 항목의 배치 제안 (순서 1·2·3별 묶음)

(a) 8건은 와이어 기준으로 7묶음이다 (3-05/3-32는 동일 와이어라 1묶음).

| 배치 | 묶음 | 항목 | 묶는 이유 |
|---|---|---|---|
| 1 | 공유 계열 | 1-07 share, 3-21 shareViralCampaign | 같은 `ACTION_SEND` 실공유 시트 경로라 한 번에 교체한다. 순서 1·3을 가로지르는 유일한 공통 경로다 |
| 2 | 익명 키 | 3-05 getAnonymousKey, 3-32 getUserKeyForGame | 동일 와이어(`getAnonymousKey`, BR:603)라 코드 변경 1건으로 2행이 함께 실동작화된다 |
| 3 | 기기 로컬 완결 | 2-14 getServerTime, 2-15 openPDFViewer | 둘 다 순서 2 "기기 로컬 완결" 성격이다. 서버 시각 실측 + PDF 실렌더링으로, 외부 계정이 필요 없다 |
| 4 | OS 실 API | 3-23 requestMiniAppReview, 3-24 requestNotificationAgreement | 둘 다 안드로이드 OS 실 API(Play Core 리뷰, 런타임 알림 권한)로, 권한·다이얼로그 테스트 성격이 같다 |

권장 순서: 배치 1(공유) → 배치 2(익명 키) → 배치 3(서버 시각·PDF) → 배치 4(OS 실 API).
배치 1·2는 프로필 의존을 끊는 대신 로컬 상태로 바꾸는 작업이라 가장 작고,
배치 3·4는 OS API·네트워크를 새로 붙이는 작업이라 뒤에 두는 것이 맞다.

경계 8건은 2단계 판단으로 미룬다. 다만 경계 중 3-14·3-15·3-16(주문 장부 계열)은
이미 로컬 장부가 정본이라, 장부를 영속화하는 범위까지만 2단계에서 (a)로 확정할 수 있다.
3-31은 3-29가 (b)로 남는 한 단독 전환이 불가하고, 3-38은 현 발화 연결을 실동작으로
인정할지 여부를 2단계에서 결정하면 된다.
