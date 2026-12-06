package com.signallab.app;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.os.Handler;
import android.os.Looper;

public final class ForecastJob extends JobService {
    private final Handler mainThread = new Handler(Looper.getMainLooper());
    private JobParameters running;

    @Override public boolean onStartJob(JobParameters parameters) {
        if (AndroidRuntime.backgroundMinutes(this) == 0 && !AndroidRuntime.keepTraining(this)) return false;
        running = parameters;
        AndroidRuntime.runCycle(this).whenComplete((ignored, error) -> {
            mainThread.post(() -> {
                if (running != parameters) return;
                running = null;
                jobFinished(parameters, error != null);
            });
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        if (running == parameters) running = null;
        return AndroidRuntime.backgroundMinutes(this) != 0 || AndroidRuntime.keepTraining(this);
    }
}
