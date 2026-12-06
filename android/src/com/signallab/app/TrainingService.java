package com.signallab.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.util.concurrent.TimeUnit;

public final class TrainingService extends Service {
    private static final String CHANNEL = "training_session";
    private static final String STOP = "com.signallab.app.STOP_TRAINING";
    private static final int NOTIFICATION_ID = 734;
    private static volatile boolean running;
    private final Handler mainThread = new Handler(Looper.getMainLooper());
    private final Runnable cycle = this::runCycle;
    private boolean started;

    static boolean running() {
        return running;
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (started) return START_NOT_STICKY;
        try {
            startForeground(NOTIFICATION_ID, notification());
        } catch (RuntimeException failure) {
            stopSelf();
            return START_NOT_STICKY;
        }
        started = true;
        running = true;
        mainThread.post(cycle);
        return START_NOT_STICKY;
    }

    private Notification notification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Training session", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 1,
            new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 2, new Intent(this, TrainingService.class).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(getApplicationInfo().icon)
            .setContentTitle("Signal Lab training session")
            .setContentText("Replaying historical data and checking for new outcomes.")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(new Notification.Action.Builder(null, "Stop training", stop).build()).build();
    }

    private void runCycle() {
        AndroidRuntime.runCycle(this).whenComplete((ignored, error) -> mainThread.post(() -> {
            if (started) mainThread.postDelayed(cycle, TimeUnit.MINUTES.toMillis(1));
        }));
    }

    @Override public void onTimeout(int startId, int foregroundServiceType) {
        stopSelf();
    }

    @Override public void onDestroy() {
        started = false;
        running = false;
        mainThread.removeCallbacks(cycle);
        super.onDestroy();
    }
}
