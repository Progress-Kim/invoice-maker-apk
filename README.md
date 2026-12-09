# 계산서 발행기 · Android APK

`https://progress-kim.github.io/invoice-maker-web/` (온라인 연동형 계산서 발행기)를 그대로 띄우는
안드로이드 앱입니다. 앱을 열면 최신 웹 페이지가 전체 화면으로 뜨고, 웹에서 Google·이메일로
로그인하면 발행 내역·내 정보가 Firestore에 동기화됩니다. 네트워크가 없으면 APK에 들어 있는
같은 페이지(`assets/index.html`)로 자동 전환되어 오프라인에서도 계산서를 만들 수 있습니다.
페이지의 **PNG 저장**은 두 모드 모두 기기의 **Downloads** 폴더에 저장됩니다.

- 패키지: `com.kimseungbin.invoicemaker`
- 앱 이름: 계산서 발행기
- 버전: `versionCode 2` / `versionName 1.2`
- minSdk 24 / targetSdk 34 / compileSdk 34, Java 17, AGP 8.2.2, Gradle 8.4
- 외부 라이브러리 의존성 없음 (순수 `android.app.Activity` + `WebView`)
- 권한: `INTERNET`, `ACCESS_NETWORK_STATE`, `WRITE_EXTERNAL_STORAGE`(API 28 이하만)

## 구조

```
invoice-maker-apk/
├─ ci/build-apk.yml                  # GitHub Actions용 워크플로 사본 (저장소에서는 .github/workflows/)
├─ settings.gradle, build.gradle, gradle.properties, .gitignore
├─ gradle/wrapper/gradle-wrapper.properties   # Gradle 8.4 (jar은 CI에서 setup-gradle이 대신 설치)
├─ app/build.gradle, app/proguard-rules.pro
├─ app/src/main/AndroidManifest.xml
├─ app/src/main/assets/index.html     # 온라인 페이지와 같은 파일 (오프라인 폴백)
├─ app/src/main/assets/bridge.js      # PNG 저장을 네이티브로 넘기는 주입 스크립트
├─ app/src/main/java/com/kimseungbin/invoicemaker/MainActivity.java
├─ app/src/main/res/…                 # 아이콘(adaptive + 5개 PNG), 테마(라이트/나이트)
└─ tools/
   ├─ make_icons.py                   # 아이콘 생성
   ├─ test_bridge.py                  # bridge.js 동작 테스트 (quickjs)
   └─ test_online_mode.py             # 온라인 모드 설정·권한·버전 정적 점검
```

## 온라인 모드 동작

### 시작과 오프라인 폴백

1. 앱을 열면 `https://progress-kim.github.io/invoice-maker-web/`를 로드합니다.
2. 메인 프레임 로드가 실패하거나(`onReceivedError`, HTTP 4xx/5xx) 네트워크가 없으면
   `file:///android_asset/index.html`로 한 번 전환하고 "인터넷에 연결되지 않아 오프라인 모드로
   열었어요" 토스트를 띄웁니다. 다음 실행에서 다시 온라인을 시도합니다.
3. `assets/index.html`은 `invoice-maker-web/index.html`과 바이트 단위로 같게 유지합니다
   (`tools/test_online_mode.py`가 확인).

### 로그인 (Google / 이메일)

- 웹 페이지의 `signInWithPopup(GoogleAuthProvider)`이 여는 창은 `onCreateWindow`에서
  **팝업 WebView 다이얼로그**로 띄웁니다. 팝업이 `window.close()`를 부르거나(로그인 완료)
  앱 도메인으로 되돌아오면 다이얼로그를 닫습니다.
- 팝업이 차단된 경우 페이지가 스스로 `signInWithRedirect`로 넘어가고, 그 이동 역시 WebView
  안에서 끝납니다(`getRedirectResult`).
- WebView 설정: JavaScript, DOM storage, database, `setSupportMultipleWindows(true)`,
  `setJavaScriptCanOpenWindowsAutomatically(true)`, 서드파티 쿠키 허용.
- **Google OAuth 403 `disallowed_useragent` 대응**: WebView 기본 UA에서 `; wv`와
  `Version/4.0` 토큰을 제거해 Google 로그인 화면이 일반 Chrome으로 인식하게 합니다.

### 어떤 링크가 어디로 가는가

| 대상 | 동작 |
| --- | --- |
| `progress-kim.github.io` | 앱 안(WebView) |
| `*.firebaseapp.com`, `accounts.google.com`, `*.google.com`, `*.gstatic.com`, `*.googleapis.com` | 앱 안(로그인 흐름) |
| `buymeacoffee.com`, `github.com` 등 그 밖의 http(s) | 기기 브라우저(`Intent.ACTION_VIEW`) |
| `mailto:`, `tel:`, `intent:` | 해당 앱 |
| `blob:`, `androidblob:` | 이동하지 않음(저장 브리지 내부 주소) |

### 뒤로 가기

팝업이 열려 있으면 팝업을 닫고, 페이지의 오버레이(미리보기 `modal` · 계정 `authModal` ·
후원 `supportModal`)가 열려 있으면 닫고, 그다음 웹 히스토리를 되돌아가고, 더 갈 곳이 없으면
앱을 종료합니다.

## PNG 저장이 되는 방식

페이지의 `exportPNG()`는 캔버스를 PNG로 만든 뒤 `URL.createObjectURL()`로 `blob:` 주소를 만들고
`<a download>`를 클릭합니다. WebView는 `blob:` 주소의 내용을 Java 쪽에 넘겨줄 수 없어서,
`bridge.js`가 로드 직후 다음을 합니다.

1. `URL.createObjectURL(blob)`을 감싸 Blob을 내부 목록에 보관하고 `androidblob:N` 주소를 돌려줍니다.
2. `HTMLAnchorElement.prototype.click`을 감싸 `download` 속성이 있는 링크를 가로챕니다.
3. Blob을 `FileReader`로 data URL로 바꾼 뒤 base64를 256K 글자씩
   `Android.imageStart / imageChunk / imageEnd`로 넘깁니다.
4. `MainActivity`가 이를 모아 PNG로 복원하고
   - Android 10(API 29) 이상: `MediaStore.Downloads` + `RELATIVE_PATH=Download` (권한 불필요)
   - Android 9 이하: `Environment.getExternalStoragePublicDirectory(DIRECTORY_DOWNLOADS)` (저장 권한 요청)
   로 저장한 뒤 토스트를 띄웁니다.

`bridge.js`는 앱 도메인(그리고 오프라인 asset 페이지)에서만 주입하며, Google 로그인 화면에는
주입하지 않습니다. `data:image/png;base64,…` 링크는 `setDownloadListener`에서도 한 번 더
처리하므로, 브리지 주입이 어떤 이유로 실패해도 저장이 됩니다.

## 빌드

### 로컬

JDK 17과 Android SDK(platform 34)가 있으면 프로젝트 루트에서

```bash
gradle assembleDebug        # 또는 ./gradlew assembleDebug (wrapper jar를 먼저 생성한 경우)
```

결과물: `app/build/outputs/apk/debug/app-debug.apk`

### GitHub Actions

`main`에 push하거나 Actions 탭 → **Build APK** → *Run workflow*. 워크플로는
`actions/setup-java@v4`(Temurin 17) + `gradle/actions/setup-gradle@v4`(Gradle 8.4)로
`gradle assembleDebug`를 실행하고 `app-debug.apk`를 아티팩트로 올립니다.

## 확인한 것 / 확인하지 못한 것

- 확인함 (이 환경에서 실행):
  - `gradle assembleDebug` 성공 → `app-debug.apk` (145,712 bytes)
  - `aapt dump badging`: `versionCode 2`, `versionName 1.2`, minSdk 24, targetSdk 34,
    `INTERNET`·`ACCESS_NETWORK_STATE`·`WRITE_EXTERNAL_STORAGE(maxSdk 28)` 권한
  - `apksigner verify`: v2 서명 검증 통과
  - APK 안에 `assets/index.html`(306,796 bytes) · `assets/bridge.js` 포함
  - `tools/test_bridge.py` 전체 통과 (Blob·data URL 경로, 대용량 청크, 파일명 정리, PNG 복원)
  - `tools/test_online_mode.py` 전체 통과 (시작 URL·폴백·WebView 설정·UA 처리·링크 정책·
    팝업·권한·버전·asset 동일성)
  - 배포된 `https://progress-kim.github.io/invoice-maker-web/`가 로컬 `index.html`과 동일(md5)
- 확인하지 못함: 실제 기기/에뮬레이터에서의 실행. 이 작업 환경에는 에뮬레이터가 없어
  Google 로그인 팝업과 PNG 저장의 실기기 동작은 설치 후 확인이 필요합니다.

## 다시 만들기

- 아이콘: `python3 tools/make_icons.py`
- 브리지 테스트: `pip install quickjs pillow` 후 `python3 tools/test_bridge.py`
- 온라인 모드 점검: `python3 tools/test_online_mode.py`
- 미니앱 HTML을 고쳤다면 `invoice-maker-web/index.html`을 `app/src/main/assets/index.html`로 다시 복사.
