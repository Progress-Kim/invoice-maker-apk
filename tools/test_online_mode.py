#!/usr/bin/env python3
"""Static checks for the online-synced build (v1.2).

The runtime behaviour of the app (Google sign-in popup, PNG save) needs a real
device, so this script verifies every setting the online mode depends on, in the
files that ship in the APK:

  1. MainActivity starts on the GitHub Pages URL and falls back to assets/index.html.
  2. WebView settings required by Firebase / Google sign-in are enabled, and the
     "; wv" / "Version/4.0" tokens are stripped from the user agent.
  3. Internal hosts (app, Firebase auth domain, Google) stay in the WebView while
     external ones (buymeacoffee, github.com, mailto:, tel:) are handed to the OS.
  4. The OAuth popup is a dialog WebView that closes itself when auth finishes.
  5. The PNG bridge (JS interface + assets/bridge.js) is still injected on app pages.
  6. Manifest has INTERNET, build.gradle has the bumped version, and the bundled
     asset is byte-identical to invoice-maker-web/index.html when that folder exists.

Run: python3 tools/test_online_mode.py
"""
import hashlib
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
APP = os.path.join(ROOT, "app", "src", "main")
MAIN = os.path.join(APP, "java", "com", "kimseungbin", "invoicemaker", "MainActivity.java")
MANIFEST = os.path.join(APP, "AndroidManifest.xml")
GRADLE = os.path.join(ROOT, "app", "build.gradle")
ASSET = os.path.join(APP, "assets", "index.html")
BRIDGE = os.path.join(APP, "assets", "bridge.js")
WEB = os.path.join(os.path.dirname(ROOT), "invoice-maker-web", "index.html")

REMOTE = "https://progress-kim.github.io/invoice-maker-web/"


def read(path):
    with open(path, encoding="utf-8") as fh:
        return fh.read()


def main():
    java = read(MAIN)
    manifest = read(MANIFEST)
    gradle = read(GRADLE)
    asset = read(ASSET)

    failures = []

    def check(label, cond, detail=""):
        print(("PASS  " if cond else "FAIL  ") + label + (("  -> " + detail) if detail else ""))
        if not cond:
            failures.append(label)

    # 1. start URL + offline fallback
    check("start URL is the online build", 'REMOTE_URL = "%s"' % REMOTE in java)
    check("offline fallback points at the bundled asset",
          'ASSET_URL = "file:///android_asset/index.html"' in java)
    check("startup loads the online build", "webView.loadUrl(REMOTE_URL)" in java)
    check("main-frame load error switches to the offline copy",
          "onReceivedError(WebView view, WebResourceRequest request, WebResourceError error)" in java
          and "request.isForMainFrame()" in java
          and "loadOfflineFallback();" in java
          and "webView.loadUrl(ASSET_URL)" in java)

    # 2. WebView settings
    for setting, needle in [
        ("JavaScript", "setJavaScriptEnabled(true)"),
        ("DOM storage", "setDomStorageEnabled(true)"),
        ("database storage", "setDatabaseEnabled(true)"),
        ("script-opened windows", "setJavaScriptCanOpenWindowsAutomatically(true)"),
        ("multiple windows", "setSupportMultipleWindows(true)"),
    ]:
        check("WebView %s enabled" % setting, needle in java)

    check("user agent drops the \"; wv\" marker", '.replace("; wv", "")' in java)
    check("user agent drops \"Version/4.0\"", '.replace("Version/4.0 ", "")' in java)
    check("third-party cookies accepted for the OAuth iframe",
          "setAcceptThirdPartyCookies(target, true)" in java)
    check("cookies accepted", "setAcceptCookie(true)" in java)

    # 3. navigation policy
    check("app host kept inside the WebView", 'h.equals("progress-kim.github.io")' in java)
    check("firebase auth domain kept inside the WebView", 'h.endsWith(".firebaseapp.com")' in java)
    check("accounts.google.com kept inside the WebView", 'h.equals(".google.com")' in java
          or 'h.endsWith(".google.com")' in java)
    check("gstatic kept inside the WebView", 'h.endsWith(".gstatic.com")' in java)
    check("http(s) on an internal host stays in the WebView",
          "isInternalHost(uri.getHost())" in java and "return false; // the app itself" in java)
    check("everything else goes to the device browser",
          "new Intent(Intent.ACTION_VIEW, uri)" in java)
    check("mailto:/tel:/intent: URLs also leave the app",
          "// Anything else leaves the app" in java)
    check("blob:/androidblob: URLs never navigate",
          '"androidblob".equals(scheme)' in java and '"blob".equals(scheme)' in java)

    # 4. OAuth popup
    check("window.open handled in onCreateWindow",
          "public boolean onCreateWindow(" in java
          and "WebView.WebViewTransport transport" in java
          and "resultMsg.sendToTarget();" in java)
    check("popup is shown in a Dialog", "popupDialog.show();" in java)
    check("popup closes when auth calls window.close()",
          "public void onCloseWindow(WebView window)" in java and "closePopup();" in java)
    check("popup closes when the flow returns to the app origin",
          'url.startsWith("https://progress-kim.github.io/")' in java)
    check("windows opened inside the sign-in popup are not hosted (auth popup survives)",
          "if (!main) {" in java and "return false;" in java
          and "not ours to host" in java)
    check("external link in a visible sign-in popup keeps the popup open",
          "if (fromPopup && !popupShown) {" in java)
    back_body = java[java.index("public void onBackPressed()"):]
    check("back button closes the popup before using history",
          back_body.index("if (popupDialog != null)") < back_body.index("canGoBack()"))
    check("back button closes page overlays before using history",
          back_body.index("'authModal'") < back_body.index("canGoBack()"))

    # 5. PNG bridge intact
    check("JS interface registered as Android",
          'addJavascriptInterface(new Bridge(), "Android")' in java)
    check("bridge methods kept",
          all(m in java for m in ["public void imageStart(", "public void imageChunk(",
                                  "public void imageEnd(", "public void toast("]))
    check("MediaStore save path kept", "MediaStore.Downloads.EXTERNAL_CONTENT_URI" in java)
    check("bridge injected on app pages", 'getAssets().open("bridge.js")' in java)
    check("bridge not injected into Google pages",
          'url.startsWith("https://progress-kim.github.io/invoice-maker-web")' in java
          and "never touch the Google sign-in pages" in java)
    check("bridge.js shipped", os.path.getsize(BRIDGE) > 1000)

    # 6. manifest / version / assets
    check("INTERNET permission present",
          'android.permission.INTERNET' in manifest)
    check("ACCESS_NETWORK_STATE permission present",
          'android.permission.ACCESS_NETWORK_STATE' in manifest)
    check("storage permission limited to API 28",
          'android.permission.WRITE_EXTERNAL_STORAGE' in manifest
          and 'android:maxSdkVersion="28"' in manifest)
    check("versionCode bumped", re.search(r"versionCode\s+2\b", gradle) is not None)
    check("versionName updated", re.search(r"versionName\s+'1\.2'", gradle) is not None)
    check("offline asset embeds the Firebase project",
          "invoice-maker-web-8af43" in asset)
    check("offline asset has the PNG exporter", "canvas.toDataURL('image/png')" in asset)

    if os.path.exists(WEB):
        web = read(WEB)
        same = hashlib.md5(web.encode("utf-8")).hexdigest() == hashlib.md5(asset.encode("utf-8")).hexdigest()
        check("assets/index.html matches invoice-maker-web/index.html", same,
              "%d vs %d bytes" % (len(asset), len(web)))
    else:
        print("SKIP  invoice-maker-web/index.html not found next to the APK project")

    print()
    if failures:
        print("FAILED (%d): %s" % (len(failures), ", ".join(failures)))
        return 1
    print("All online-mode checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
