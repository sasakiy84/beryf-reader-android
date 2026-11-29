package com.sasakiy84.beryfreader;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.util.Log;

import java.io.IOException;

public final class LanUploadService extends Service {
    private static final String CHANNEL = "lan-import";
    private static final String STOP = "com.sasakiy84.beryfreader.STOP_LAN_IMPORT";
    private static final int NOTIFICATION_ID = 1;

    private ReaderApp app;
    private UploadServer server;
    private boolean opening;
    private int request;

    static Intent stopIntent(Context context) {
        return new Intent(context, LanUploadService.class).setAction(STOP);
    }

    @Override public void onCreate() {
        super.onCreate();
        app = (ReaderApp) getApplication();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            closeSession(ReaderApp.LanStatus.IDLE);
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        if (opening || server != null) return START_NOT_STICKY;
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } catch (IllegalStateException | SecurityException error) {
            Log.e("BeryfReader", "Could not run LAN import in the foreground", error);
            closeSession(ReaderApp.LanStatus.START_FAILED);
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        opening = true;
        int id = ++request;
        app.updateLanStatus(ReaderApp.LanStatus.STARTING);
        app.files.execute(() -> openServer(id));
        return START_NOT_STICKY;
    }

    private void openServer(int id) {
        UploadServer opened = null;
        ReaderApp.LanStatus status = ReaderApp.LanStatus.START_FAILED;
        try {
            opened = new UploadServer(app);
        } catch (IOException | RuntimeException error) {
            String detail = error.getMessage();
            if (detail != null && detail.contains("接続してください")) {
                status = new ReaderApp.LanStatus(false, null, detail);
            }
            Log.e("BeryfReader", "Could not start LAN import", error);
        }
        UploadServer result = opened;
        ReaderApp.LanStatus failure = status;
        getMainExecutor().execute(() -> {
            if (id != request) {
                if (result != null) result.close();
                return;
            }
            opening = false;
            if (result == null) {
                closeSession(failure);
                stopSelf();
            } else {
                server = result;
                app.updateLanStatus(new ReaderApp.LanStatus(false, server.url(), ""));
            }
        });
    }

    private Notification notification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "PC からの取り込み", NotificationManager.IMPORTANCE_LOW));
        Intent activity = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open = PendingIntent.getActivity(this, 0, activity, PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 0, stopIntent(this), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.app_icon)
                .setContentTitle("PC からの取り込みを受け付け中")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "停止", stop).build())
                .build();
    }

    private void closeSession(ReaderApp.LanStatus status) {
        request++;
        opening = false;
        if (server != null) {
            server.close();
            server = null;
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        app.updateLanStatus(status);
    }

    @Override public void onTimeout(int startId, int foregroundServiceType) {
        closeSession(new ReaderApp.LanStatus(false, null, "受け付け時間が終了しました。"));
        stopSelf();
    }

    @Override public void onDestroy() {
        if (opening || server != null) closeSession(ReaderApp.LanStatus.IDLE);
        super.onDestroy();
    }
}
