package com.yamada.embypocket;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Foreground service so the loopback stream proxy survives while the player runs. */
public class ProxyService extends Service {

    private static final String CH_ID = "embypocket_proxy";
    private static final int NOTI_ID = 4711;

    public static void ensure(Context ctx) {
        try {
            Intent i = new Intent(ctx, ProxyService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH_ID)
                : new Notification.Builder(this);
        Notification n = b.setContentTitle(getString(R.string.app_name))
                .setContentText("本地播放代理运行中")
                .setSmallIcon(android.R.drawable.stat_sys_headset)
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_MIN)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTI_ID, n);
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CH_ID, "播放代理",
                NotificationManager.IMPORTANCE_MIN);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try { StreamProxy.I.ensureStarted(); } catch (Exception ignored) {}
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
