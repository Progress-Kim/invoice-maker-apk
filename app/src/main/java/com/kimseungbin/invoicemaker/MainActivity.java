package com.kimseungbin.invoicemaker;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Message;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * 계산서 발행기 — a WebView shell for the invoice maker.
 *
 * <p>The app opens the online build at
 * {@code https://progress-kim.github.io/invoice-maker-web/} so the invoice list and profile are
 * the same as the website (Google / e-mail sign-in + Firestore sync). That page is a single
 * self-contained HTML file, so the copy in {@code assets/index.html} opens as an offline
 * fallback when the network is not available.
 *
 * <p>{@code assets/bridge.js} is injected after every page load so the page's "PNG 저장"
 * writes the image into the device Downloads folder through the {@code Android} JS interface.
 */
public class MainActivity extends Activity {

    /** Online build (always fresh from GitHub Pages). */
    private static final String REMOTE_URL = "https://progress-kim.github.io/invoice-maker-web/";
    /** Offline fallback: the same page bundled in the APK. */
    private static final String ASSET_URL = "file:///android_asset/index.html";

    private static final String DEFAULT_FILE_NAME = "계산서.png";
    private static final String MIME_PNG = "image/png";
    private static final int REQ_WRITE_STORAGE = 1001;

    private WebView webView;

    /** Set once the app had to fall back to the bundled page for this launch. */
    private boolean offlineFallback = false;

    /** OAuth / window.open popup (a small dialog WebView). */
    private Dialog popupDialog;
    private WebView popupWebView;
    private boolean popupShown = false;

    /** base64 image parts handed over by the JS bridge, collected until imageEnd(). */
    private final StringBuilder imageBuffer = new StringBuilder();
    private String imageName = DEFAULT_FILE_NAME;
    private String imageMime = MIME_PNG;

    /** Data held while the storage permission dialog is open (Android 9 and below). */
    private byte[] waitingData;
    private String waitingName;
    private String waitingMime;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        FrameLayout root = new FrameLayout(this);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        webView = new WebView(this);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(webView);
        setContentView(root);

        configureWebView(webView, true);
        webView.addJavascriptInterface(new Bridge(), "Android");
        webView.loadUrl(REMOTE_URL);
    }

    /* ------------------------------------------------------------------ */
    /* WebView set-up                                                      */
    /* ------------------------------------------------------------------ */

    private void configureWebView(WebView target, final boolean mainFrame) {
        WebSettings settings = target.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setUseWideViewPort(false);
        settings.setLoadWithOverviewMode(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        }
        applyOAuthUserAgent(settings);

        // Google sign-in inside the Firebase popup iframe needs third-party cookies.
        try {
            CookieManager cookies = CookieManager.getInstance();
            cookies.setAcceptCookie(true);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                cookies.setAcceptThirdPartyCookies(target, true);
            }
        } catch (Exception ignored) {
            // cookie API unavailable — sign-in will simply report an error on the page
        }

        target.setBackgroundColor(getResources().getColor(R.color.paper, getTheme()));
        target.setOverScrollMode(View.OVER_SCROLL_NEVER);

        target.setWebViewClient(new AppWebViewClient(mainFrame));
        target.setWebChromeClient(new AppChromeClient(mainFrame));
        target.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimetype, long contentLength) {
                // Primary path is the JS bridge; these only run if that bridge could not intercept.
                if (url == null) {
                    return;
                }
                if (url.startsWith("data:")) {
                    saveDataUrl(url);
                } else if (url.startsWith("http://") || url.startsWith("https://")) {
                    openExternally(Uri.parse(url));
                } else {
                    showToast("이미지를 저장하지 못했어요. 다시 시도해 주세요");
                }
            }
        });

        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            WebView.setWebContentsDebuggingEnabled(true);
        }
    }

    /**
     * WebView user agents carry {@code "; wv"} and {@code "Version/4.0"}, and Google's OAuth
     * screen answers those with {@code 403 disallowed_useragent}. Removing both tokens makes the
     * sign-in page treat the WebView as ordinary Chrome so the popup / redirect flow can finish.
     */
    private void applyOAuthUserAgent(WebSettings settings) {
        String ua = settings.getUserAgentString();
        if (ua == null || ua.length() == 0) {
            return;
        }
        String fixed = ua.replace("; wv", "").replace("Version/4.0 ", "").replace("Version/4.0", "");
        if (!fixed.equals(ua)) {
            settings.setUserAgentString(fixed.trim());
        }
    }

    /* ------------------------------------------------------------------ */
    /* Navigation                                                          */
    /* ------------------------------------------------------------------ */

    private class AppWebViewClient extends WebViewClient {

        private final boolean main;

        AppWebViewClient(boolean mainFrame) {
            this.main = mainFrame;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return handleUrl(request == null ? null : request.getUrl(), !main);
        }

        @Override
        @SuppressWarnings("deprecation")
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return handleUrl(url == null ? null : Uri.parse(url), !main);
        }

        @Override
        public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
            if (!main) {
                showPopupDialog(url);
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (main) {
                injectBridge(url);
                return;
            }
            // The OAuth flow landed back on the app (redirect result) — the popup is done.
            if (url != null && (url.startsWith("https://progress-kim.github.io/") || "about:blank".equals(url))) {
                if (popupShown) {
                    closePopup();
                }
                return;
            }
            showPopupDialog(url);
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (!main || request == null || !request.isForMainFrame()) {
                return;
            }
            loadOfflineFallback();
        }

        @Override
        public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                       WebResourceResponse errorResponse) {
            if (!main || request == null || !request.isForMainFrame()) {
                return;
            }
            if (errorResponse != null && errorResponse.getStatusCode() >= 400) {
                loadOfflineFallback();
            }
        }
    }

    /**
     * @param fromPopup true when the navigation happened inside the OAuth popup
     * @return true when the app handled the URL itself (nothing should load in the WebView)
     */
    private boolean handleUrl(Uri uri, boolean fromPopup) {
        if (uri == null) {
            return false;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ("file".equals(scheme) || "about".equals(scheme) || "data".equals(scheme)) {
            return false;
        }
        if ("androidblob".equals(scheme) || "blob".equals(scheme)) {
            return true; // bridge-internal URLs never navigate
        }
        if ("javascript".equals(scheme)) {
            return true;
        }
        if (("http".equals(scheme) || "https".equals(scheme)) && isInternalHost(uri.getHost())) {
            return false; // the app itself, Firebase auth and Google sign-in stay in the WebView
        }
        // Anything else leaves the app: buymeacoffee.com, github.com, mailto:, tel: …
        openExternally(uri);
        if (fromPopup && !popupShown) {
            // window.open(external link): nothing was ever shown, so drop the empty popup.
            // An already visible sign-in page stays up so the login is not interrupted.
            closePopup();
        }
        return true;
    }

    /**
     * Hosts the WebView may open itself: the app, Firebase's auth helper domain, and Google's
     * sign-in / static hosts (the account chooser and its iframes).
     */
    private static boolean isInternalHost(String host) {
        if (host == null) {
            return false;
        }
        String h = host.toLowerCase(Locale.ROOT);
        if (h.startsWith("www.")) {
            h = h.substring(4);
        }
        if (h.equals("progress-kim.github.io")) {
            return true;
        }
        return h.equals("google.com") || h.endsWith(".google.com")
                || h.equals("gstatic.com") || h.endsWith(".gstatic.com")
                || h.equals("googleapis.com") || h.endsWith(".googleapis.com")
                || h.equals("googleusercontent.com") || h.endsWith(".googleusercontent.com")
                || h.equals("firebaseapp.com") || h.endsWith(".firebaseapp.com")
                || h.equals("google.co.kr") || h.endsWith(".google.co.kr");
    }

    private void openExternally(Uri uri) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            showToast("열 수 있는 앱이 없어요");
        } catch (Exception e) {
            showToast("링크를 열지 못했어요");
        }
    }

    /** Network (or the GitHub Pages build) is out of reach: open the bundled copy once. */
    private void loadOfflineFallback() {
        if (offlineFallback || webView == null) {
            return;
        }
        offlineFallback = true;
        showToast("인터넷에 연결되지 않아 오프라인 모드로 열었어요");
        webView.loadUrl(ASSET_URL);
    }

    /* ------------------------------------------------------------------ */
    /* window.open / Google sign-in popup                                  */
    /* ------------------------------------------------------------------ */

    private class AppChromeClient extends WebChromeClient {

        private final boolean main;

        AppChromeClient(boolean mainFrame) {
            this.main = mainFrame;
        }

        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture,
                                      Message resultMsg) {
            if (!main) {
                // A window opened from inside the sign-in popup (help, policy link…).
                // It is not ours to host: let the page treat it as a blocked popup.
                return false;
            }
            if (resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)) {
                return false;
            }
            closePopup();

            final WebView popup = new WebView(MainActivity.this);
            configureWebView(popup, false);

            FrameLayout holder = new FrameLayout(MainActivity.this);
            holder.addView(popup, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            final Dialog dialog = new Dialog(MainActivity.this);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setContentView(holder);
            dialog.setCanceledOnTouchOutside(false);
            dialog.setOnDismissListener(d -> destroyPopup());
            dialog.setOnCancelListener(d -> closePopup());

            popupDialog = dialog;
            popupWebView = popup;
            popupShown = false;

            WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
            transport.setWebView(popup);
            resultMsg.sendToTarget();
            return true;
        }

        @Override
        public void onCloseWindow(WebView window) {
            // The Firebase auth handler closes itself once the account is connected.
            closePopup();
        }
    }

    /** Shows the popup once it actually loads an in-app page (external links never flash it). */
    private void showPopupDialog(String url) {
        if (popupShown || popupDialog == null || url == null) {
            return;
        }
        if (url.startsWith("about:") || url.startsWith("data:")) {
            return;
        }
        popupShown = true;
        try {
            popupDialog.show();
            Window window = popupDialog.getWindow();
            if (window != null) {
                window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT);
            }
        } catch (Exception ignored) {
            // dialog could not be shown; the page reports the sign-in error itself
        }
    }

    private void closePopup() {
        Dialog dialog = popupDialog;
        popupDialog = null;
        popupShown = false;
        if (dialog != null) {
            try {
                dialog.dismiss();
            } catch (Exception ignored) {
                destroyPopup();
            }
        } else {
            destroyPopup();
        }
    }

    private void destroyPopup() {
        WebView popup = popupWebView;
        popupWebView = null;
        if (popup != null) {
            try {
                popup.stopLoading();
                popup.setWebChromeClient(null);
                popup.setWebViewClient(new WebViewClient());
                popup.loadUrl("about:blank");
                popup.removeAllViews();
                popup.destroy();
            } catch (Exception ignored) {
                // nothing to do
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* Bridge injection                                                    */
    /* ------------------------------------------------------------------ */

    /** Injects assets/bridge.js so the page's download link writes into Downloads. */
    private void injectBridge(String url) {
        if (webView == null || url == null) {
            return;
        }
        boolean appPage = url.startsWith("https://progress-kim.github.io/invoice-maker-web")
                || url.startsWith("https://progress-kim.github.io/")
                || url.startsWith("file:///android_asset/");
        if (!appPage) {
            return; // never touch the Google sign-in pages
        }
        InputStream in = null;
        try {
            in = getAssets().open("bridge.js");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            final String script = out.toString("UTF-8");
            webView.evaluateJavascript(script, null);
        } catch (IOException e) {
            showToast("저장 기능을 준비하지 못했어요");
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                    // nothing to do
                }
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* Back                                                                */
    /* ------------------------------------------------------------------ */

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (popupDialog != null) {
            closePopup();
            return;
        }
        if (webView == null) {
            super.onBackPressed();
            return;
        }
        // Close whichever overlay the page has open (preview / account / support), then history.
        String js = "(function(){"
                + "var pairs=[['modal','btnClose'],['authModal','authClose'],['supportModal','supClose']];"
                + "for(var i=0;i<pairs.length;i++){"
                + "var m=document.getElementById(pairs[i][0]);"
                + "if(m&&!m.hidden){"
                + "var b=document.getElementById(pairs[i][1]);"
                + "if(b){b.click();}else{m.hidden=true;document.body.classList.remove('is-modal');}"
                + "return 'overlay';"
                + "}"
                + "}"
                + "return 'none';"
                + "})()";
        webView.evaluateJavascript(js, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (value != null && value.indexOf("overlay") >= 0) {
                    return; // an overlay was open and has been closed
                }
                if (webView != null && webView.canGoBack()) {
                    webView.goBack();
                } else {
                    finish();
                }
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
        }
        if (popupWebView != null) {
            popupWebView.onResume();
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            webView.onPause();
        }
        if (popupWebView != null) {
            popupWebView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        closePopup();
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.setDownloadListener(null);
                webView.removeJavascriptInterface("Android");
                webView.destroy();
            } catch (Exception ignored) {
                // nothing to do
            }
            webView = null;
        }
        super.onDestroy();
    }

    /* ------------------------------------------------------------------ */
    /* JavaScript bridge                                                   */
    /* ------------------------------------------------------------------ */

    public class Bridge {

        /** Small native confirmation shown under the page's own toast. */
        @JavascriptInterface
        public void toast(final String message) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    showToast(message == null ? "" : message);
                }
            });
        }

        @JavascriptInterface
        public void imageStart(String fileName, String mime) {
            synchronized (imageBuffer) {
                imageBuffer.setLength(0);
                imageName = sanitizeFileName(fileName);
                imageMime = (mime == null || mime.trim().length() == 0) ? MIME_PNG : mime.trim();
            }
        }

        @JavascriptInterface
        public void imageChunk(String chunk) {
            if (chunk == null || chunk.length() == 0) {
                return;
            }
            synchronized (imageBuffer) {
                imageBuffer.append(chunk);
            }
        }

        @JavascriptInterface
        public void imageEnd() {
            final String encoded;
            final String name;
            final String mime;
            synchronized (imageBuffer) {
                encoded = imageBuffer.toString();
                imageBuffer.setLength(0);
                name = imageName;
                mime = imageMime;
            }

            byte[] decoded = null;
            try {
                decoded = Base64.decode(encoded, Base64.DEFAULT);
            } catch (IllegalArgumentException e) {
                decoded = null;
            }

            if (decoded == null || decoded.length == 0) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        showToast("이미지를 저장하지 못했어요. 다시 시도해 주세요");
                    }
                });
                return;
            }

            final byte[] data = decoded;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    saveImage(data, name, mime);
                }
            });
        }
    }

    /* ------------------------------------------------------------------ */
    /* Saving the PNG                                                      */
    /* ------------------------------------------------------------------ */

    private void saveImage(byte[] data, String name, String mime) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            waitingData = data;
            waitingName = name;
            waitingMime = mime;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_WRITE_STORAGE);
            return;
        }
        writeImage(data, name, mime);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode != REQ_WRITE_STORAGE) {
            return;
        }
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        byte[] data = waitingData;
        String name = waitingName;
        String mime = waitingMime;
        waitingData = null;
        waitingName = null;
        waitingMime = null;

        if (granted && data != null) {
            writeImage(data, name, mime);
        } else {
            showToast("저장 권한이 없어 이미지를 저장하지 못했어요");
        }
    }

    private void writeImage(byte[] data, String name, String mime) {
        String fileName = sanitizeFileName(name);
        String mimeType = (mime == null || mime.trim().length() == 0) ? MIME_PNG : mime.trim();

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                values.put(MediaStore.MediaColumns.IS_PENDING, 1);

                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) {
                    throw new IOException("MediaStore insert failed");
                }
                OutputStream stream = null;
                try {
                    stream = getContentResolver().openOutputStream(uri);
                    if (stream == null) {
                        throw new IOException("MediaStore stream failed");
                    }
                    stream.write(data);
                    stream.flush();
                } finally {
                    if (stream != null) {
                        try {
                            stream.close();
                        } catch (IOException ignored) {
                            // nothing to do
                        }
                    }
                }

                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                getContentResolver().update(uri, done, null, null);
            } else {
                File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) {
                    throw new IOException("Downloads folder unavailable");
                }
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new IOException("Downloads folder unavailable");
                }
                File target = uniqueFile(dir, fileName);
                FileOutputStream out = new FileOutputStream(target);
                try {
                    out.write(data);
                    out.flush();
                } finally {
                    out.close();
                }
                MediaScannerConnection.scanFile(this,
                        new String[]{target.getAbsolutePath()},
                        new String[]{mimeType}, null);
            }
            showToast("Downloads 폴더에 저장했어요 · " + fileName);
        } catch (Exception e) {
            showToast("이미지를 저장하지 못했어요: " + e.getMessage());
        }
    }

    /** Keeps the invoice number as the file name but strips anything a file system dislikes. */
    private String sanitizeFileName(String name) {
        String cleaned = name == null ? "" : name.trim();
        cleaned = cleaned.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_");
        cleaned = cleaned.replaceAll("^[.]+", "");
        if (cleaned.length() == 0) {
            cleaned = DEFAULT_FILE_NAME;
        }
        if (!cleaned.toLowerCase(Locale.ROOT).endsWith(".png")) {
            cleaned = cleaned + ".png";
        }
        return cleaned;
    }

    private File uniqueFile(File dir, String fileName) {
        File file = new File(dir, fileName);
        if (!file.exists()) {
            return file;
        }
        String base = fileName;
        String ext = "";
        int dot = fileName.lastIndexOf('.');
        if (dot > 0) {
            base = fileName.substring(0, dot);
            ext = fileName.substring(dot);
        }
        for (int i = 2; i < 1000; i++) {
            File candidate = new File(dir, base + "-" + i + ext);
            if (!candidate.exists()) {
                return candidate;
            }
        }
        return new File(dir, base + "-" + System.currentTimeMillis() + ext);
    }

    /** Fallback path: a data: URL reached the DownloadListener instead of the bridge. */
    private void saveDataUrl(String url) {
        try {
            int comma = url.indexOf(',');
            if (comma < 0) {
                showToast("이미지를 읽지 못했어요");
                return;
            }
            String meta = url.substring(5, comma);
            String body = url.substring(comma + 1);
            String mime = meta.split(";")[0];
            if (mime == null || mime.trim().length() == 0) {
                mime = MIME_PNG;
            }
            byte[] data;
            if (meta.contains("base64")) {
                data = Base64.decode(body, Base64.DEFAULT);
            } else {
                data = Uri.decode(body).getBytes("UTF-8");
            }
            saveImage(data, DEFAULT_FILE_NAME, mime);
        } catch (Exception e) {
            showToast("이미지를 읽지 못했어요");
        }
    }

    private void showToast(String message) {
        if (message == null || message.length() == 0) {
            return;
        }
        Toast.makeText(getApplicationContext(), message, Toast.LENGTH_SHORT).show();
    }
}
