package com.deeptutor.mobile.embedded;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * 让内置运行时在 App 退到后台后继续跑的前台服务。
 *
 * 没有它的话，进程会在息屏/切走几分钟后被系统回收，"手机当服务器"就不成立。
 * 状态用静态字段暴露给 Activity（本工程无 AndroidX，不引入 LiveData）。
 */
public final class EmbeddedServerService extends Service {

    private static final String TAG = "DeepTutorEmbeddedSvc";
    public static final String ACTION_START = "com.deeptutor.mobile.embedded.START";
    public static final String ACTION_STOP = "com.deeptutor.mobile.embedded.STOP";

    private static final String CHANNEL_ID = "embedded-server";
    private static final int NOTIFICATION_ID = 1001;

    /** 供 Activity 轮询的粗粒度状态。 */
    public static volatile String state = "idle";   // idle | installing | starting | ready | error
    public static volatile String lastLine = "";

    @Override
    public void onCreate() {
        super.onCreate();
        EmbeddedRuntime.attach(this);
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : String.valueOf(intent.getAction());
        if (ACTION_STOP.equals(action)) {
            EmbeddedRuntime.stop();
            state = "idle";
            lastLine = "已停止";
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }

        startForegroundCompat("正在启动内置 DeepTutor");
        // 只有确实还没解压时才显示"解压中"，否则一上来就是"启动中"（之前一律设成 installing，
        // 配合界面不刷新，会让用户误以为卡在解压）
        state = EmbeddedRuntime.isExtracted() ? "starting" : "installing";
        lastLine = state.equals("starting") ? "正在启动服务进程…" : "准备解压运行时…";
        new Thread(() -> EmbeddedRuntime.ensureInstalledAndStart(new EmbeddedRuntime.Callback() {
            @Override
            public void onLog(String line, float progress) {
                lastLine = line == null ? "" : line;
                if (progress >= 1f) state = "starting";
                updateNotification(lastLine.length() > 60 ? lastLine.substring(0, 60) : lastLine);
            }

            @Override
            public void onReady() {
                state = "ready";
                lastLine = "服务已就绪：http://127.0.0.1:3782";
                updateNotification("服务已就绪（127.0.0.1:3782）");
            }

            @Override
            public void onError(String message) {
                state = "error";
                lastLine = message;
                Log.w(TAG, "embedded error: " + message);
                updateNotification("启动失败：" + message);
            }
        }), "embedded-boot").start();

        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        // 服务被系统停掉时不要把用户的服务一起杀掉（用户可能还想用）
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ------------------------------------------------------------- 通知相关

    private void createChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "DeepTutor 内置服务", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("在手机本机运行 DeepTutor 时显示运行状态");
        nm.createNotificationChannel(channel);
    }

    private void startForegroundCompat(String text) {
        Notification n = buildNotification(text);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID, n);
            }
        } catch (Throwable t) {
            Log.w(TAG, "startForeground failed", t);
        }
    }

    private void stopForegroundCompat() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
    }

    private void updateNotification(String text) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification(text));
        } catch (Throwable ignored) {
        }
    }

    private Notification buildNotification(String text) {
        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("DeepTutor 内置服务")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setOngoing(true)
                .build();
    }
}
