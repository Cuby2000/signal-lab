package com.signallab.app;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.AtomicFile;
import com.signallab.core.ForecastEngine;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

final class AndroidRuntime {
    private static final int FORECAST_JOB = 7422;
    private static final String BACKGROUND = "background_enabled";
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

    static boolean backgroundEnabled(Context context) {
        return preferences(context).getBoolean(BACKGROUND, true);
    }

    static boolean setBackground(Context context, boolean enabled) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (enabled && !schedule(context)) return false;
        if (!enabled) scheduler.cancel(FORECAST_JOB);
        preferences(context).edit().putBoolean(BACKGROUND, enabled).apply();
        return enabled;
    }

    static boolean schedule(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler.getPendingJob(FORECAST_JOB) != null) return true;
        long period = TimeUnit.MINUTES.toMillis(30);
        JobInfo job = new JobInfo.Builder(FORECAST_JOB, new ComponentName(context, ForecastJob.class))
            .setPeriodic(period).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build();
        return scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS;
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("preferences", Context.MODE_PRIVATE);
    }
}
