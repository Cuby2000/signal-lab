package com.signallab.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import com.signallab.core.ForecastEngine;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import org.json.JSONException;

public final class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private static final String START = "https://" + HOST + "/index.html";
    private static final int EXPORT_LEARNING = 10;
    private static final int RESTORE_LEARNING = 11;
    private static final int MAX_BACKUP_BYTES = 8 * 1024 * 1024;
    private WebView page;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (AndroidRuntime.backgroundEnabled(this)) AndroidRuntime.schedule(this);
        page = new WebView(this);
        page.setBackgroundColor(0xfff6f7fb);
        WebSettings settings = page.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        page.setWebViewClient(new LocalAssets());
        page.addJavascriptInterface(new Bridge(), "SignalLabNative");
        setContentView(page);
        if (saved == null || page.restoreState(saved) == null) page.loadUrl(START);
    }

    @Override public void onSaveInstanceState(Bundle out) {
        page.saveState(out);
        super.onSaveInstanceState(out);
    }

    @Override public void onBackPressed() {
        if (page.canGoBack()) page.goBack();
        else super.onBackPressed();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri file = data.getData();
        if (!"content".equals(file.getScheme())) return;
        if (request == EXPORT_LEARNING) {
            new Thread(() -> exportLearning(file), "learning-export").start();
        } else if (request == RESTORE_LEARNING) {
            new AlertDialog.Builder(this)
                .setTitle("Restore saved learning?")
                .setMessage("This replaces the current model and forecast history with the selected backup.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Restore", (dialog, button) ->
                    new Thread(() -> restoreLearning(file), "learning-restore").start())
                .show();
        }
    }

    private void exportLearning(Uri file) {
        try {
            byte[] backup = AndroidRuntime.engine(this).exportLearning().getBytes(StandardCharsets.UTF_8);
            try (OutputStream output = getContentResolver().openOutputStream(file, "wt")) {
                if (output == null) throw new IOException("Could not open backup destination");
                output.write(backup);
            }
            backupResult("Learning backup saved.", false);
        } catch (IOException | JSONException | SecurityException error) {
            backupResult("Could not save the learning backup.", false);
        }
    }

    private void restoreLearning(Uri file) {
        try (InputStream input = getContentResolver().openInputStream(file);
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            if (input == null) throw new IOException("Could not open backup");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (bytes.size() + read > MAX_BACKUP_BYTES) throw new IOException("Backup exceeds size limit");
                bytes.write(buffer, 0, read);
            }
            AndroidRuntime.engine(this).restoreLearning(bytes.toString("UTF-8"));
            backupResult("Learning restored.", true);
        } catch (IOException | JSONException | SecurityException error) {
            backupResult("Could not restore learning. Select a compatible Signal Lab backup.", false);
        }
    }

    private void backupResult(String message, boolean restored) {
        runOnUiThread(() -> {
            if (isDestroyed() || isFinishing()) return;
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            if (restored) page.evaluateJavascript("window.dispatchEvent(new Event('signal-lab-restored'))", null);
        });
    }

    private void pickLearningFile(boolean export) {
        Intent picker = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(export ? "application/json" : "*/*");
        if (export) picker.putExtra(Intent.EXTRA_TITLE, "SignalLab-learning.json");
        try {
            startActivityForResult(picker, export ? EXPORT_LEARNING : RESTORE_LEARNING);
        } catch (ActivityNotFoundException ignored) {
            backupResult("The Android file picker is unavailable.", false);
        }
    }

    @Override protected void onDestroy() {
        page.removeJavascriptInterface("SignalLabNative");
        page.destroy();
        super.onDestroy();
    }

    private static boolean local(Uri url) {
        return "https".equals(url.getScheme()) && HOST.equals(url.getHost()) && url.getPort() == -1;
    }

    private final class LocalAssets extends WebViewClient {
        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri url = request.getUrl();
            return !local(url) || !"/index.html".equals(url.getPath());
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri url = request.getUrl();
            if (!local(url) || !"GET".equals(request.getMethod())) return missing();
            String mime;
            String path = url.getPath();
            if (path == null) return missing();
            switch (path) {
                case "/index.html": mime = "text/html"; break;
                case "/styles.css": mime = "text/css"; break;
                case "/app.js": mime = "text/javascript"; break;
                case "/fonts/manrope.woff2":
                case "/fonts/symbols.woff2": mime = "font/woff2"; break;
                default: return missing();
            }
            try {
                return new WebResourceResponse(mime, mime.startsWith("text/") ? "UTF-8" : null,
                    getAssets().open("web" + path));
            } catch (IOException error) {
                return missing();
            }
        }

        private WebResourceResponse missing() {
            return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
        }
    }

    public final class Bridge {
        @JavascriptInterface public String snapshot(boolean demo) {
            try {
                return AndroidRuntime.engine(MainActivity.this).snapshot(demo);
            } catch (JSONException error) {
                throw new IllegalStateException("Could not read market workspace", error);
            }
        }

        @JavascriptInterface public String refresh() {
            ForecastEngine engine = AndroidRuntime.engine(MainActivity.this);
            engine.refresh(true);
            return snapshot(false);
        }

        @JavascriptInterface public String pollQuotes() {
            AndroidRuntime.engine(MainActivity.this).pollQuotes();
            return snapshot(false);
        }

        @JavascriptInterface public boolean backgroundEnabled() {
            return AndroidRuntime.backgroundEnabled(MainActivity.this);
        }

        @JavascriptInterface public boolean setBackground(boolean enabled) {
            return AndroidRuntime.setBackground(MainActivity.this, enabled);
        }

        @JavascriptInterface public void learningBackup(boolean export) {
            runOnUiThread(() -> pickLearningFile(export));
        }

        @JavascriptInterface public void openArticle(String article) {
            Uri uri = Uri.parse(article);
            String path = uri.getPath();
            if (!"https".equals(uri.getScheme()) || !"news.google.com".equals(uri.getHost())
                || uri.getPort() != -1 || path == null || !path.startsWith("/rss/articles/")) return;
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
                } catch (ActivityNotFoundException ignored) {
                    android.widget.Toast.makeText(MainActivity.this, "No browser is available.",
                        android.widget.Toast.LENGTH_SHORT).show();
                }
            });
        }
    }
}
