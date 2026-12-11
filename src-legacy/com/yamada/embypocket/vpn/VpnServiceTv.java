package com.yamada.embypocket.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import com.yamada.embypocket.MainActivity;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Owns the tun device and the two native processes behind it.
 *
 * <pre>
 *   VpnService.Builder ──► tun fd ──(libhevtun.so)──► 127.0.0.1:socksPort
 *                                                      ──(libmihomo.so)──► node
 * </pre>
 *
 * <p>Nothing here needs root or a JNI bridge: the descriptor is handed to the
 * userspace stack with a one-line shell dup2 (see {@link VpnCore#startTunnel}).
 */
public class VpnServiceTv extends VpnService {

    public static final String ACTION_START = "com.yamada.embypocket.vpn.START";
    public static final String ACTION_STOP = "com.yamada.embypocket.vpn.STOP";
    public static final String ACTION_STATE = "com.yamada.embypocket.vpn.STATE";
    public static final String EXTRA_STATE = "state";
    public static final String EXTRA_MESSAGE = "message";

    /** SPECIAL_USE — the only foreground type allowed to run indefinitely on 34+. */
    private static final int FGS_SPECIAL_USE = 1 << 30;

    private static final String CH_ID = "embypocket_vpn";
    private static final int NOTI_ID = 4720;
    private static final String TAG = "VpnServiceTv";

    private static final AtomicBoolean sRunning = new AtomicBoolean(false);
    private static volatile String sError;

    private ParcelFileDescriptor tun;
    /** Keeps the dup'd tun descriptor from being finalized (that would close it). */
    private java.io.FileDescriptor tunDup;
    private volatile Thread boot;

    public static boolean isRunning() {
        return sRunning.get();
    }

    public static String lastError() {
        return sError;
    }

    public static void start(Context c) {
        try {
            Intent i = new Intent(c, VpnServiceTv.class).setAction(ACTION_START);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable t) {
            Log.w(TAG, "start failed", t);
        }
    }

    public static void stop(Context c) {
        try {
            Intent i = new Intent(c, VpnServiceTv.class).setAction(ACTION_STOP);
            c.startService(i);
        } catch (Throwable t) {
            Log.w(TAG, "stop failed", t);
        }
    }

    private static void broadcast(Context c, String state, String msg) {
        try {
            Intent i = new Intent(ACTION_STATE).setPackage(c.getPackageName());
            i.putExtra(EXTRA_STATE, state);
            if (msg != null) i.putExtra(EXTRA_MESSAGE, msg);
            c.sendBroadcast(i);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        startForegroundCompat(buildNotification("隧道启动中…"));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            shutdown("已手动关闭");
            return START_NOT_STICKY;
        }
        Thread t = boot;
        if (sRunning.get() || (t != null && t.isAlive())) return START_STICKY;
        boot = new Thread(this::bootCore, "vpn-boot");
        boot.start();
        return START_STICKY;
    }

    private void bootCore() {
        sError = null;
        try {
            if (!VpnCore.hasBinaries(this)) {
                throw new IllegalStateException("缺少内核文件（libmihomo.so / libtun2socks.so）");
            }
            int socks = VpnPrefs.socksPort(this);
            int api = VpnPrefs.apiPort(this);

            notify("正在启动内核…");
            VpnCore.ensureDefaultConfig(this);
            VpnCore.startMihomo(this, socks, api);
            if (!VpnCore.waitPort(socks, 12000)) {
                throw new IllegalStateException("内核没有在 12 秒内监听 " + socks + "：" + VpnCore.lastError(this));
            }
            VpnCore.setMode(api, VpnPrefs.mode(this));

            notify("正在建立隧道…");
            ParcelFileDescriptor pfd = buildTun();
            if (pfd == null) throw new IllegalStateException("VPN 权限未授予");
            tun = pfd;

            // A freshly spawned child only inherits descriptors 0/1/2, so an
            // arbitrary duplicated number is no use to it. Park the tun on stdin —
            // a background service never reads it — and have the child inherit it.
            int fd;
            try {
                android.system.Os.dup2(pfd.getFileDescriptor(), 0);
                fd = 0;
            } catch (Throwable t) {
                Log.w(TAG, "dup2(tun, 0) failed, keeping the raw descriptor", t);
                fd = pfd.getFd();
            }
            VpnCore.startTunnel(this, fd, socks);
            try { Thread.sleep(400); } catch (InterruptedException ignored) {}
            VpnCore.setMode(api, VpnPrefs.mode(this));

            sRunning.set(true);
            VpnPrefs.enabled(this, true);
            notify("隧道运行中");
            broadcast(this, "on", null);
        } catch (Throwable e) {
            sError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            Log.w(TAG, "boot failed: " + sError, e);
            VpnCore.stopAll();
            closeTun();
            sRunning.set(false);
            VpnPrefs.enabled(this, false);
            broadcast(this, "error", sError);
            notify("启动失败：" + sError);
            try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
            stopSelf();
        }
    }

    /**
     * Read the integer descriptor out of a FileDescriptor. Android's field is
     * {@code descriptor}; some builds expose {@code fd}. Never close through this —
     * the object stays owned by the thread that dup'd it (fdsan would abort).
     */
    private static int fdOf(java.io.FileDescriptor d) throws Exception {
        for (String name : new String[]{"descriptor", "fd"}) {
            try {
                java.lang.reflect.Field f = java.io.FileDescriptor.class.getDeclaredField(name);
                f.setAccessible(true);
                return f.getInt(d);
            } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException("FileDescriptor.descriptor");
    }

    private ParcelFileDescriptor buildTun() {
        Builder b = new Builder();
        b.setSession("BP PLAYER");
        b.setMtu(8500);
        b.addAddress("10.10.10.2", 24);
        b.addRoute("0.0.0.0", 0);
        b.addDnsServer("1.1.1.1");
        b.addDnsServer("223.5.5.5");
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false);
        if (VpnPrefs.bypassSelf(this)) {
            try {
                b.addDisallowedApplication(getPackageName());
            } catch (Throwable t) {
                Log.w(TAG, "addDisallowedApplication failed", t);
            }
        }
        try {
            return b.establish();
        } catch (Throwable t) {
            Log.w(TAG, "establish failed", t);
            return null;
        }
    }

    private void shutdown(String why) {
        VpnCore.stopAll();
        closeTun();
        sRunning.set(false);
        VpnPrefs.enabled(this, false);
        broadcast(this, "off", why);
        stopForegroundCompat();
        stopSelf();
    }

    private void closeTun() {
        if (tun != null) {
            try { tun.close(); } catch (Throwable ignored) {}
            tun = null;
        }
    }

    @Override
    public void onRevoke() {
        sRunning.set(false);
        VpnPrefs.enabled(this, false);
        VpnCore.stopAll();
        closeTun();
        broadcast(this, "off", "系统收回了 VPN 授权");
        stopForegroundCompat();
        stopSelf();
    }

    @Override
    public void onDestroy() {
        VpnCore.stopAll();
        closeTun();
        sRunning.set(false);
        super.onDestroy();
    }

    /* -- notification plumbing ------------------------------------------- */

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CH_ID, "隧道",
                NotificationManager.IMPORTANCE_MIN);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH_ID)
                : new Notification.Builder(this);
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return b.setContentTitle("BP PLAYER")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentIntent(pi)
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_MIN)
                .build();
    }

    private void notify(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTI_ID, buildNotification(text));
        } catch (Throwable ignored) {}
        broadcast(this, "progress", text);
    }

    @SuppressWarnings("deprecation")
    private void startForegroundCompat(Notification n) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTI_ID, n, FGS_SPECIAL_USE);
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTI_ID, n);
        }
    }

    @SuppressWarnings("deprecation")
    private void stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
    }
}
