/* 모의 tossBridge — 셸이 페이지에 주입하는 목업 브릿지.
 *
 * 실토스 앱이 페이지에 주입하는 window.tossBridge / window.tossBridgeCall과
 * 같은 호출 표면을 제공한다. 토스 코드나 SDK를 복사한 것이 아니다.
 * 와이어 규약 정본은 공개 SDK(@apps-in-toss/web-framework 3.9.0) 타입 정의와
 * BridgeRouter.java 머리말 주석이다:
 * - 페이지→셸: ReactNativeWebView.postMessage 로
 *   {type:"bridge", body:{method, eventId, args}, bridgeId} JSON 문자열.
 * - 셸→페이지 응답: 그 bridgeId의 emitter에 method + "-" + eventId 이벤트로
 *   (data, throwOccurred) 전달. 에러는 {__instanceof:"Error", name, message}
 *   형태라 여기서 Error로 복원한다.
 * - 셸→페이지 이벤트: 같은 emitter의 "postMessage/appsInTossEvent" 채널로
 *   envelope {subscriptionId, kind:"event"|"error", payload} 전달.
 *
 * 주입 시점 (모드별):
 * - 번들 모드: 셸 서버가 서빙하는 HTML의 <head> 직후에 부트스트랩
 *   스크립트로 넣어 페이지 스크립트보다 먼저 실행된다.
 * - URL 직접 로드 모드: onPageStarted 때 evaluateJavascript로
 *   best-effort 주입이라 페이지 스크립트와 경합할 수 있다.
 *   먼저 실행된다는 보장은 번들 모드에만 해당한다.
 * 실호스트가 이미 tossBridge를 정의한 환경에서는 아무것도 하지 않는다.
 * window.__shellMockBridge = true 로 목업임을 표시한다.
 *
 * 한계: 실광고 송출·실eventLog 적재는 검증하지 않는다. 광고 결과는
 * 프로필(adLoadOutcome/adShowOutcome)이 정한 목업 시나리오이고,
 * eventLog는 셸 메모리에만 기록된다.
 */
(function () {
  'use strict';
  if (typeof window === 'undefined') return;
  if (typeof window.tossBridge === 'function'
      && typeof window.tossBridgeCall === 'function') return;
  window.__shellMockBridge = true;

  var BRIDGE_ID = 'shell-mock-bridge';
  var seq = 0;

  function makeEmitter() {
    var listeners = {}; // eventName -> [fn]
    return {
      on: function (name, fn) {
        (listeners[name] = listeners[name] || []).push(fn);
        return this;
      },
      off: function (name, fn) {
        var list = listeners[name];
        if (!list) return this;
        for (var i = list.length - 1; i >= 0; i--) {
          if (list[i] === fn) list.splice(i, 1);
        }
        return this;
      },
      emit: function (name, data, throwOccurred) {
        var list = (listeners[name] || []).slice();
        for (var i = 0; i < list.length; i++) {
          try { list[i](data, throwOccurred); } catch (e) { /* 리스너 예외는 삼킨다 */ }
        }
      }
    };
  }

  var emitter = makeEmitter();
  window.nativeEmitter = emitter;
  window.nativeEmitterMap = window.nativeEmitterMap || {};
  window.nativeEmitterMap[BRIDGE_ID] = emitter;

  function postToHost(msg) {
    if (!window.ReactNativeWebView
        || typeof window.ReactNativeWebView.postMessage !== 'function') {
      throw new Error('shell mock bridge: ReactNativeWebView is missing');
    }
    window.ReactNativeWebView.postMessage(JSON.stringify(msg));
  }

  window.tossBridge = function () {
    return { emitter: emitter };
  };

  window.tossBridgeCall = function (method, args) {
    return new Promise(function (resolve, reject) {
      var eventId = 'e' + (++seq) + '_' + Date.now().toString(36);
      var eventName = method + '-' + eventId;
      var settled = false;
      function done(fn, value) {
        if (settled) return;
        settled = true;
        emitter.off(eventName, handler);
        fn(value);
      }
      function handler(data, throwOccurred) {
        if (throwOccurred) {
          var err = new Error((data && data.message)
            || ('shell mock bridge error: ' + method));
          if (data && data.name) err.name = data.name;
          done(reject, err);
        } else {
          done(resolve, data);
        }
      }
      emitter.on(eventName, handler);
      try {
        postToHost({
          type: 'bridge',
          body: { method: method, eventId: eventId, args: args || [] },
          bridgeId: BRIDGE_ID
        });
      } catch (e) {
        done(reject, e);
      }
    });
  };
})();
