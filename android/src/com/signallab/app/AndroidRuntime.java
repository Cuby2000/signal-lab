package com.signallab.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.util.AtomicFile;
import com.signallab.core.ForecastEngine;
import com.signallab.core.MarketFileStore;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

final class AndroidRuntime {
    private static final int LEGACY_JOB = 7422;
    private static final int FORECAST_JOB = 7423;
    private static final String INTERVAL = "training_interval_minutes";
    private static final String KEEP_TRAINING = "keep_training";
    private static final String METERED_HISTORY = "metered_history";
    private static final String LAST_CYCLE = "last_training_cycle";
    private static final String SIGNAL_ALERTS = "signal_alerts";
    private static final String ALERTED_AT = "signal_alerted_at";
    private static final String ALERTED_ISSUED = "signal_alerted_issued";
    private static ForecastEngine engine;
    private static final ExecutorService RUNTIME = Executors.newSingleThreadExecutor();

    private AndroidRuntime() {}

    static synchronized ForecastEngine engine(Context context) {
        if (engine == null) {
            engine = new ForecastEngine(new MarketFileStore(new File(context.getFilesDir(), "market-state").toPath(),
                fileStore(context, "forecast-state-v1.json")), fileStore(context, "paper-state-v1.json"),
                fileStore(context, "forward-test-v1.json"));
        }
        return engine;
    }

    private static ForecastEngine.Store fileStore(Context context, String name) {
        AtomicFile file = new AtomicFile(new File(context.getFilesDir(), name));
        return new ForecastEngine.Store() {
                @Override public String read() throws IOException {
                    try {
                        return new String(file.readFully(), StandardCharsets.UTF_8);
                    } catch (FileNotFoundException missing) {
                        return null;
                    }
                }

                @Override public void write(String value) throws IOException {
                    FileOutputStream output = file.startWrite();
                    try {
                        output.write(value.getBytes(StandardCharsets.UTF_8));
                        output.getFD().sync();
                        file.finishWrite(output);
                    } catch (IOException error) {
                        file.failWrite(output);
                        throw error;
                    }
                }
        };
    }

    static boolean online(Context context) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        Network network = manager.getActiveNetwork();
        if (network == null) return false;
        NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
        return capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    static CompletableFuture<Void> runCycle(Context context) {
        return CompletableFuture.supplyAsync(() -> engine(context), RUNTIME).thenCompose(engine -> {
            if (!online(context)) return engine.trainCached(false);
            boolean deep = allowBackfill(context);
            return CompletableFuture.allOf(engine.refresh(false, deep), engine.refreshMinutes(null, deep))
                .handle((ignored, unavailable) -> null).thenCompose(ignored -> engine.trainCached(false));
        }).thenRun(() -> {
            preferences(context).edit().putLong(LAST_CYCLE, System.currentTimeMillis()).apply();
            maybeNotify(context);
        });
    }

    static void checkMinutes(Context context) {
        RUNTIME.execute(() -> {
            if (TrainingService.running() && online(context)) {
                engine(context).refreshMinutes(null, allowBackfill(context));
            }
        });
    }

    static boolean keepTraining(Context context) {
        return preferences(context).getBoolean(KEEP_TRAINING, false);
    }

    static void setKeepTraining(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(KEEP_TRAINING, enabled).apply();
        schedule(context);
    }

    static long lastCycle(Context context) {
        return preferences(context).getLong(LAST_CYCLE, 0);
    }

    static boolean meteredHistory(Context context) {
        return preferences(context).getBoolean(METERED_HISTORY, false);
    }

    static void setMeteredHistory(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(METERED_HISTORY, enabled).apply();
    }

    static boolean signalAlerts(Context context) {
        return preferences(context).getBoolean(SIGNAL_ALERTS, false);
    }

    static void setSignalAlerts(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(SIGNAL_ALERTS, enabled).apply();
    }

    private static synchronized void maybeNotify(Context context) {
        if (!signalAlerts(context) || Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences settings = preferences(context);
        long now = System.currentTimeMillis();
        if (now - settings.getLong(ALERTED_AT, 0) < TimeUnit.HOURS.toMillis(1)) return;
        try {
            JSONObject signal = engine(context).latestQualifiedSignal(settings.getLong(ALERTED_ISSUED, 0));
            if (signal == null) return;
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            String channel = "qualified_forecasts";
            manager.createNotificationChannel(new NotificationChannel(channel, "Qualified forecasts", NotificationManager.IMPORTANCE_DEFAULT));
            PendingIntent open = PendingIntent.getActivity(context, 3, new Intent(context, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            String title = signal.getString("market") + " · " + signal.getString("horizon");
            String body = Math.round(100 * signal.getDouble("confidence")) + "% confidence " + signal.getString("signal")
                + " in Signal Lab";
            manager.notify(735, new Notification.Builder(context, channel).setSmallIcon(context.getApplicationInfo().icon)
                .setContentTitle(title).setContentText(body).setContentIntent(open).setAutoCancel(true).build());
            settings.edit().putLong(ALERTED_AT, now).putLong(ALERTED_ISSUED, signal.getLong("issued")).apply();
        } catch (JSONException | SecurityException unavailable) {
            // Training can continue when Android does not allow this notification.
        }
    }

    static boolean allowBackfill(Context context) {
        ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
        return meteredHistory(context) || !connectivity.isActiveNetworkMetered();
    }

    static int backgroundMinutes(Context context) {
        SharedPreferences settings = preferences(context);
        return settings.getInt(INTERVAL, settings.getBoolean("background_enabled", true) ? 30 : 0);
    }

    static int setBackgroundMinutes(Context context, int minutes) {
        if (minutes != 0 && minutes != 15 && minutes != 30) return backgroundMinutes(context);
        if (schedule(context, minutes)) preferences(context).edit().putInt(INTERVAL, minutes).apply();
        return backgroundMinutes(context);
    }

    static boolean schedule(Context context) {
        return schedule(context, backgroundMinutes(context));
    }

    private static boolean schedule(Context context, int minutes) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        scheduler.cancel(LEGACY_JOB);
        if (keepTraining(context)) minutes = 15;
        if (minutes == 0) {
            scheduler.cancel(FORECAST_JOB);
            return true;
        }
        long period = TimeUnit.MINUTES.toMillis(minutes);
        JobInfo pending = scheduler.getPendingJob(FORECAST_JOB);
        if (pending != null && pending.getIntervalMillis() == period) return true;
        JobInfo job = new JobInfo.Builder(FORECAST_JOB, new ComponentName(context, ForecastJob.class))
            .setPeriodic(period).setPersisted(true).build();
        return scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS;
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("preferences", Context.MODE_PRIVATE);
    }
}
