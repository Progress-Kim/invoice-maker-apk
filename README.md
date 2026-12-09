# 계산서 발행기 · Android APK

`mini-apps/invoice-maker/index.html` (계산서 발행기 미니앱)을 그대로 담은 안드로이드 앱입니다.
앱을 열면 웹 페이지가 전체 화면으로 뜨고, 페이지의 **PNG 저장**을 누르면 기기의 **Downloads** 폴더에
계산서 이미지가 저장됩니다. 발행 내역·내 정보는 앱 안의 `localStorage`에 남습니다.

- 패키지: `com.kimseungbin.invoicemaker`
- 앱 이름: 계산서 발행기
- minSdk 24 / targetSdk 34 / compileSdk 34, Java 17, AGP 8.2.2, Gradle 8.4
- 외부 라이브러리 의존성 없음 (순수 `android.app.Activity` + `WebView`)

## 구조

```
invoice-maker-apk/
├─ .github/workflows/build-apk.yml   # GitHub Actions: app-debug.apk 빌드 + 아티팩트 업로드
├─ settings.gradle, build.gradle, gradle.properties, .gitignore
├─ gradle/wrapper/gradle-wrapper.properties   # Gradle 8.4 (jar은 CI에서 setup-gradle이 대신 설치)
├─ app/build.gradle, app/proguard-rules.pro
├─ app/src/main/AndroidManifest.xml
├─ app/src/main/assets/index.html     # 미니앱 원본 그대로 (수정 없음)
├─ app/src/main/assets/bridge.js      # PNG 저장을 네이티브로 넘기는 주입 스크립트
├─ app/src/main/java/com/kimseungbin/invoicemaker/MainActivity.java
├─ app/src/main/res/…                 # 아이콘(adaptive + 5개 PNG), 테마(라이트/나이트)
└─ tools/                             # 아이콘 생성 스크립트, 브리지 테스트
```

## PNG 저장이 되는 방식

미니앱의 `exportPNG()`는 캔버스를 PNG로 만든 뒤 `URL.createObjectURL()`로 `blob:` 주소를 만들고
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

`data:image/png;base64,…` 링크는 `setDownloadListener`에서도 한 번 더 처리하므로,
브리지 주입이 어떤 이유로 실패해도 저장이 됩니다(blob일 때만 "다시 시도해 주세요" 안내).

뒤로 가기: 모달(미리보기)이 열려 있으면 닫고, 아니면 웹 히스토리를 되돌아가고,
더 갈 곳이 없으면 앱을 종료합니다.

## 빌드

### GitHub Actions (권장)

1. 이 폴더를 저장소 루트로 GitHub에 올립니다. (`git init` 후 push)
2. Actions 탭 → **Build APK** → *Run workflow* (또는 `main`/`master`에 push).
3. 워크플로가 끝나면 실행 화면 하단 **Artifacts**의 `app-debug-apk`에서 `app-debug.apk`를 받습니다.

워크플로는 `actions/setup-java@v4`(Temurin 17) + `gradle/actions/setup-gradle@v4`(Gradle 8.4)로
`gradle assembleDebug`를 실행하고, `app/build/outputs/apk/debug/app-debug.apk`를 업로드합니다.
`gradle-wrapper.jar`가 없어도 되도록 `gradlew` 대신 `gradle`을 직접 씁니다.

### 로컬

JDK 17과 Android SDK(platform 34)가 있으면 프로젝트 루트에서

```bash
gradle assembleDebug        # 또는 ./gradlew assembleDebug (wrapper jar를 먼저 생성한 경우)
```

결과물: `app/build/outputs/apk/debug/app-debug.apk`

## 확인한 것 / 확인하지 못한 것

- 확인함: 모든 XML이 well-formed, 워크플로 YAML 파싱, Java 구문 파싱(javalang),
  리소스 참조 일치, `bridge.js` 동작(quickjs로 index.html의 저장 흐름을 재현 —
  Blob 경로·data URL 경로·파일명 정리·대용량 청크 전송·PNG 복원까지 통과).
- 확인하지 못함: 실제 APK 빌드와 기기 실행. 이 작업 환경에는 JDK·Android SDK·Gradle이 없습니다.
  첫 빌드는 GitHub Actions에서 확인해야 합니다.

## 다시 만들기

- 아이콘: `python3 tools/make_icons.py`
- 브리지 테스트: `pip install quickjs` 후 `python3 tools/test_bridge.py`
- 미니앱 HTML을 고쳤다면 `mini-apps/invoice-maker/index.html`을 `app/src/main/assets/index.html`로 다시 복사.
