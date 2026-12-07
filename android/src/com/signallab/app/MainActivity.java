package com.signallab.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import com.signallab.core.ForecastEngine;
import com.signallab.core.NewsFeeds;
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
    private static final int EXPORT_TRAINING = 12;
    private static final int IMPORT_TRAINING = 13;
    private static final int TRAINING_NOTIFICATIONS = 14;
    private static final int EXPORT_PAPER = 15;
    private static final int MAX_PAPER_CSV_BYTES = 32 * 1024;
    private String pendingPaperCsv;
    private WebView page;
    private boolean monitoringConnection;
    private final ConnectivityManager.NetworkCallback connection = new ConnectivityManager.NetworkCallback() {
        @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
            emit("signal-lab-connectivity");
        }

        @Override public void onLost(Network network) {
            emit("signal-lab-connectivity");
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) pendingPaperCsv = saved.getString("paper-export");
        AndroidRuntime.schedule(this);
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

    @Override protected void onStart() {
        super.onStart();
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(connection);
        monitoringConnection = true;
        emit("signal-lab-connectivity");
    }

    @Override protected void onResume() {
        super.onResume();
        if (AndroidRuntime.keepTraining(this) && !TrainingService.running()) startTrainingService(false);
    }

    @Override protected void onStop() {
        if (monitoringConnection) {
            getSystemService(ConnectivityManager.class).unregisterNetworkCallback(connection);
            monitoringConnection = false;
        }
        super.onStop();
    }

    @Override public void onSaveInstanceState(Bundle out) {
        page.saveState(out);
        if (pendingPaperCsv != null) out.putString("paper-export", pendingPaperCsv);
        super.onSaveInstanceState(out);
    }

    @Override public void onBackPressed() {
        if (page.canGoBack()) page.goBack();
        else super.onBackPressed();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == EXPORT_PAPER) {
            String csv = pendingPaperCsv;
            pendingPaperCsv = null;
            Uri file = data == null ? null : data.getData();
            if (result == RESULT_OK && csv != null && file != null && "content".equals(file.getScheme())) {
                new Thread(() -> exportPaperCsv(file, csv), "paper-export").start();
            }
            return;
        }
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri file = data.getData();
        if (!"content".equals(file.getScheme())) return;
        if (request == EXPORT_LEARNING || request == EXPORT_TRAINING) {
            new Thread(() -> exportData(file, request == EXPORT_TRAINING), "learning-export").start();
        } else if (request == IMPORT_TRAINING) {
            new Thread(() -> importData(file, true), "training-import").start();
        } else if (request == RESTORE_LEARNING) {
            new AlertDialog.Builder(this)
                .setTitle("Restore saved learning?")
                .setMessage("This replaces the current model and forecast history with the selected backup.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Restore", (dialog, button) ->
                    new Thread(() -> importData(file, false), "learning-restore").start())
                .show();
        }
    }

    private void exportPaperCsv(Uri file, String csv) {
        try (OutputStream output = getContentResolver().openOutputStream(file, "wt")) {
            if (output == null) throw new IOException("Could not open paper export destination");
            output.write(csv.getBytes(StandardCharsets.UTF_8));
        } catch (IOException | SecurityException error) {
            backupResult("Could not save paper trades.", false);
            return;
        }
        backupResult("Paper trades saved.", false);
    }

    private void pickPaperFile(String csv) {
        if (pendingPaperCsv != null) return;
        Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/csv").putExtra(Intent.EXTRA_TITLE, "SignalLab-paper-trades.csv");
        pendingPaperCsv = csv;
        try {
            startActivityForResult(picker, EXPORT_PAPER);
        } catch (ActivityNotFoundException unavailable) {
            pendingPaperCsv = null;
            backupResult("The Android file picker is unavailable.", false);
        }
    }

    private void exportData(Uri file, boolean training) {
        try {
            ForecastEngine engine = AndroidRuntime.engine(this);
            try (OutputStream output = getContentResolver().openOutputStream(file, "wt")) {
                if (output == null) throw new IOException("Could not open backup destination");
                if (training) output.write(engine.exportTrainingData().getBytes(StandardCharsets.UTF_8));
                else engine.exportLearning(output);
            }
            backupResult(training ? "Training data saved." : "Learning backup saved.", false);
        } catch (IOException | JSONException | SecurityException error) {
            backupResult(training ? "Could not save training data." : "Could not save the learning backup.", false);
        }
    }

    private void importData(Uri file, boolean training) {
        try (InputStream input = getContentResolver().openInputStream(file)) {
            if (input == null) throw new IOException("Could not open backup");
            ForecastEngine engine = AndroidRuntime.engine(this);
            if (training) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int read; (read = input.read(buffer)) != -1;) {
                    if (bytes.size() > ForecastEngine.MAX_TRAINING_FILE_BYTES - read) throw new IOException("File exceeds size limit");
                    bytes.write(buffer, 0, read);
                }
                engine.importTrainingData(bytes.toString("UTF-8"));
            } else {
                engine.restoreLearning(input);
            }
            backupResult(training ? "Training candles added." : "Learning restored.", true);
        } catch (IOException | JSONException | SecurityException error) {
            backupResult(training ? "Could not import the selected training file." :
                "Could not restore learning. Select a compatible Signal Lab backup.", false);
        }
    }

    private void backupResult(String message, boolean restored) {
        runOnUiThread(() -> {
            if (isDestroyed() || isFinishing()) return;
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            if (restored) emit("signal-lab-restored");
        });
    }

    private void emit(String event) {
        runOnUiThread(() -> {
            if (page != null && !isDestroyed() && !isFinishing()) {
                page.evaluateJavascript("window.dispatchEvent(new Event('" + event + "'))", null);
            }
        });
    }

    private void pickLearningFile(int request) {
        boolean export = request == EXPORT_LEARNING || request == EXPORT_TRAINING;
        Intent picker = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(export ? (request == EXPORT_TRAINING ? "application/json" : "application/zip") : "*/*");
        if (export) picker.putExtra(Intent.EXTRA_TITLE, request == EXPORT_TRAINING ?
            "SignalLab-training.json" : "SignalLab-learning.zip");
        try {
            startActivityForResult(picker, request);
        } catch (ActivityNotFoundException ignored) {
            backupResult("The Android file picker is unavailable.", false);
        }
    }

    private void setContinuous(boolean enabled) {
        AndroidRuntime.setKeepTraining(this, enabled);
        Intent service = new Intent(this, TrainingService.class);
        if (!enabled) {
            stopService(service);
            return;
        }
        startTrainingService(true);
    }

    private void startTrainingService(boolean interactive) {
        try {
            startForegroundService(new Intent(this, TrainingService.class));
            if (interactive && Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, TRAINING_NOTIFICATIONS);
            }
        } catch (RuntimeException error) {
            if (interactive) backupResult("Android will use scheduled training until a continuous session can start.", false);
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
        @JavascriptInterface public String snapshot(boolean demo, String focus) {
            try {
                return AndroidRuntime.engine(MainActivity.this).snapshot(demo, focus);
            } catch (JSONException error) {
                throw new IllegalStateException("Could not read market workspace", error);
            }
        }

        @JavascriptInterface public String refresh(String focus) {
            ForecastEngine engine = AndroidRuntime.engine(MainActivity.this);
            if (online()) engine.refresh(true, AndroidRuntime.allowBackfill(MainActivity.this));
            return snapshot(false, focus);
        }

        @JavascriptInterface public String pollQuotes(String focus) {
            if (online()) AndroidRuntime.engine(MainActivity.this).pollQuotes(AndroidRuntime.allowBackfill(MainActivity.this));
            return snapshot(false, focus);
        }

        @JavascriptInterface public String refreshNews(String focus) {
            if (online()) AndroidRuntime.engine(MainActivity.this).refreshNews(true);
            return snapshot(false, focus);
        }

        @JavascriptInterface public boolean online() {
            return AndroidRuntime.online(MainActivity.this);
        }

        @JavascriptInterface public int backgroundMinutes() {
            return AndroidRuntime.backgroundMinutes(MainActivity.this);
        }

        @JavascriptInterface public int setBackgroundMinutes(int minutes) {
            return AndroidRuntime.setBackgroundMinutes(MainActivity.this, minutes);
        }

        @JavascriptInterface public boolean continuousTraining() {
            return TrainingService.running();
        }

        @JavascriptInterface public boolean keepTraining() {
            return AndroidRuntime.keepTraining(MainActivity.this);
        }

        @JavascriptInterface public long lastTrainingCycle() {
            return AndroidRuntime.lastCycle(MainActivity.this);
        }

        @JavascriptInterface public boolean meteredHistory() {
            return AndroidRuntime.meteredHistory(MainActivity.this);
        }

        @JavascriptInterface public void setMeteredHistory(boolean enabled) {
            AndroidRuntime.setMeteredHistory(MainActivity.this, enabled);
        }

        @JavascriptInterface public void setContinuousTraining(boolean enabled) {
            runOnUiThread(() -> setContinuous(enabled));
        }

        @JavascriptInterface public String refreshMinutes(String symbol, String focus) {
            ForecastEngine engine = AndroidRuntime.engine(MainActivity.this);
            if (online()) engine.refreshMinutes(symbol.isEmpty() ? null : symbol, AndroidRuntime.allowBackfill(MainActivity.this));
            try {
                return engine.snapshot(false, focus);
            } catch (JSONException error) {
                throw new IllegalStateException("Could not read minute data", error);
            }
        }

        @JavascriptInterface public String train() {
            AndroidRuntime.engine(MainActivity.this).trainCached(true);
            return trainingProgress();
        }

        @JavascriptInterface public String replayHistory() {
            AndroidRuntime.engine(MainActivity.this).trainCached(true, true);
            return trainingProgress();
        }

        @JavascriptInterface public String trainingProgress() {
            try {
                return AndroidRuntime.engine(MainActivity.this).trainingProgress();
            } catch (JSONException error) {
                throw new IllegalStateException("Could not read training progress", error);
            }
        }

        @JavascriptInterface public String paperStatus(boolean demo) {
            try {
                return AndroidRuntime.engine(MainActivity.this).paperStatus(demo);
            } catch (JSONException error) {
                throw new IllegalStateException("Could not read paper account", error);
            }
        }

        @JavascriptInterface public boolean setPaperEnabled(boolean enabled) {
            try {
                AndroidRuntime.engine(MainActivity.this).setPaperEnabled(enabled);
                return true;
            } catch (IOException | JSONException error) {
                return false;
            }
        }

        @JavascriptInterface public boolean signalAlerts() {
            return AndroidRuntime.signalAlerts(MainActivity.this);
        }

        @JavascriptInterface public void setSignalAlerts(boolean enabled) {
            AndroidRuntime.setSignalAlerts(MainActivity.this, enabled);
            if (enabled && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread(() -> requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, TRAINING_NOTIFICATIONS));
            }
        }

        @JavascriptInterface public String savedForecastOutcomes(boolean demo, String keys) {
            try {
                return AndroidRuntime.engine(MainActivity.this).savedForecastOutcomes(demo, keys);
            } catch (JSONException | IllegalStateException unavailable) {
                return "";
            }
        }

        @JavascriptInterface public void savePaperCsv(String csv) {
            if (csv == null || csv.length() > MAX_PAPER_CSV_BYTES || csv.getBytes(StandardCharsets.UTF_8).length > MAX_PAPER_CSV_BYTES) return;
            runOnUiThread(() -> pickPaperFile(csv));
        }

        @JavascriptInterface public void learningBackup(boolean export) {
            runOnUiThread(() -> pickLearningFile(export ? EXPORT_LEARNING : RESTORE_LEARNING));
        }

        @JavascriptInterface public void trainingData(boolean export) {
            runOnUiThread(() -> pickLearningFile(export ? EXPORT_TRAINING : IMPORT_TRAINING));
        }

        @JavascriptInterface public void openArticle(String article) {
            if (!NewsFeeds.permittedLink(article)) return;
            Uri uri = Uri.parse(article);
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
