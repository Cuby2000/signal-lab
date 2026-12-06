package com.signallab.app;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.util.AtomicFile;
import com.signallab.core.ForecastEngine;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

final class AndroidRuntime {
    private static final int LEGACY_JOB = 7422;
    private static final int FORECAST_JOB = 7423;
    private static final String INTERVAL = "training_interval_minutes";
    private static ForecastEngine engine;

    private AndroidRuntime() {}

    static synchronized ForecastEngine engine(Context context) {
        if (engine == null) {
            AtomicFile file = new AtomicFile(new File(context.getFilesDir(), "forecast-state-v1.json"));
            engine = new ForecastEngine(new ForecastEngine.Store() {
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
            });
        }
        return engine;
    }

    static boolean online(Context context) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        Network network = manager.getActiveNetwork();
        if (network == null) return false;
        NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
        return capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    static CompletableFuture<Void> runCycle(Context context) {
        ForecastEngine engine = engine(context);
        if (!online(context)) return engine.trainCached(false);
        return CompletableFuture.allOf(engine.refresh(false), engine.refreshMinutes(null))
            .handle((ignored, unavailable) -> null)
            .thenCompose(ignored -> engine.trainCached(false));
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
