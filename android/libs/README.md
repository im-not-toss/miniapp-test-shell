# android/libs — 벤더링된 외부 라이브러리 (3-23 Play Core 인앱 리뷰용)

이 폴더의 jar는 AAR에서 꺼낸 `classes.jar`만이다. 리소스·R 클래스는 쓰지 않는다
(리뷰 API가 참조하는 리소스가 없고, `PlayCoreDialogWrapperActivity`의 테마는
우리 매니페스트에서 프레임워크 반투명 테마로 선언한다).

출처: Google Maven (`https://dl.google.com/dl/android/maven2/`), 2026-12-09 내려받음.
라이선스는 각 AAR 안의 LICENSE 파일을 따른다 (Apache 2.0 계열).

| 파일 | 아티팩트 | 버전 | 용도 |
|---|---|---|---|
| play-review-2.0.2-classes.jar | com.google.android.play:review | 2.0.2 | `ReviewManagerFactory`·`ReviewManager`·`ReviewInfo` (3-23 본체) |
| play-core-common-2.0.4-classes.jar | com.google.android.play:core-common | 2.0.4 | review의 의존성. `PlayCoreDialogWrapperActivity` 포함 |
| play-services-tasks-18.2.0-classes.jar | com.google.android.gms:play-services-tasks | 18.2.0 | review의 의존성. `Task` API |
| play-services-basement-18.4.0-classes.jar | com.google.android.gms:play-services-basement | 18.4.0 | tasks·review의 의존성. `ApiException`·`Status` |

의존성 체인 확인은 각 아티팩트의 POM으로 했다. basement의 POM 의존성
(androidx.collection 1.0.0, androidx.core 1.2.0, androidx.fragment 1.1.0)은
어노테이션·미사용 경로 참조라 이 빌드에서는 포함하지 않았다. d8가
슈퍼클래스 누락으로 실패하면 그때 추가한다.

갱신 방법: 위 URL에서 같은 경로의 새 버전 AAR을 받아 `classes.jar`만 교체하고
이 표의 버전을 고친다. `build.sh`는 `android/libs/*.jar`를 전부 javac·d8에 넣는다.
