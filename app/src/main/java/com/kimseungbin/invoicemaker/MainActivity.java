package com.kimseungbin.invoicemaker;

import android.Manifest;
import android.app.Activity;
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
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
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
 * 계산서 발행기 — a single-screen shell around the local mini-app page
 * (assets/index.html). The page is unchanged; assets/bridge.js is injected
 * after load so "PNG 저장" writes the image into the device Downloads folder.
 */
public class MainActivity extends Activity {

    private static final String START_URL = "file:///android_asset/index.html";
    private static final String DEFAULT_FILE_NAME = "계산서.png";
    private static final String MIME_PNG = "image/png";
    private static final int REQ_WRITE_STORAGE = 1001;

    private WebView webView;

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

        configureWebView();
        webView.addJavascriptInterface(new Bridge(), "Android");
        webView.loadUrl(START_URL);
    }

    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setUseWideViewPort(false);
        settings.setLoadWithOverviewMode(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        }

        webView.setBackgroundColor(getResources().getColor(R.color.paper, getTheme()));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request == null ? null : request.getUrl();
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
                // Anything that leaves the app (http/https/mailto/...) opens outside the WebView.
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(intent);
                } catch (ActivityNotFoundException e) {
                    showToast("열 수 있는 앱이 없어요");
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                injectBridge();
            }
        });

        webView.setWebChromeClient(new WebChromeClient());
        webView.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimetype, long contentLength) {
                // Primary path is the JS bridge; this only runs if that bridge could not intercept.
                if (url != null && url.startsWith("data:")) {
                    saveDataUrl(url);
                } else {
                    showToast("이미지를 저장하지 못했어요. 다시 시도해 주세요");
                }
            }
        });

        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            WebView.setWebContentsDebuggingEnabled(true);
        }
    }

    /** Injects assets/bridge.js so the page's download link writes into Downloads. */
    private void injectBridge() {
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

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (webView == null) {
            super.onBackPressed();
            return;
        }
        String js = "(function(){"
                + "var m=document.getElementById('modal');"
                + "if(m&&!m.hidden){"
                + "var b=document.getElementById('btnClose');"
                + "if(b){b.click();}else{m.hidden=true;document.body.classList.remove('is-modal');}"
                + "return 'modal';"
                + "}"
                + "return 'none';"
                + "})()";
        webView.evaluateJavascript(js, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (value != null && value.indexOf("modal") >= 0) {
                    return; // modal was open and has been closed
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
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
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
