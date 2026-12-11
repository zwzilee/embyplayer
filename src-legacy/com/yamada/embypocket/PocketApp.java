package com.yamada.embypocket;

import android.app.Application;
import android.content.Context;

/**
 * Process-wide handles. PlayerActivity and the download/report workers need the
 * shared Store and a Context without going through MainActivity's lifecycle.
 */
public class PocketApp extends Application {

    private static PocketApp instance;
    private static Store store;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        store = new Store(this);
        Theme.load(this);
        // Housekeeping on a background thread: expired preloads and an oversized image cache
        // are drained so new content always has room.
        new Thread(() -> {
            try { PreloadNext.evict(this); } catch (Throwable ignored) {}
            try { ImgLoader.sweep(this); } catch (Throwable ignored) {}
        }, "cache-upkeep").start();
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(android.app.Activity activity, android.os.Bundle state) {
                activity.getWindow().getDecorView().post(() -> UiStyle.observe(activity));
                // TV: one hook here turns remote navigation on for every screen.
                activity.getWindow().getDecorView().post(() -> Tv.install(activity));
            }
            @Override public void onActivityResumed(android.app.Activity activity) {
                UiStyle.observe(activity);
                UiStyle.refreshAll();
                // Tunnel first: once the VPN grant exists this brings it up with no UI.
                com.yamada.embypocket.vpn.VpnAuto.maybeStart(activity);
            }
            @Override public void onActivityStarted(android.app.Activity activity) { KeepAliveJobs.appStarted(); }
            @Override public void onActivityPaused(android.app.Activity activity) {}
            @Override public void onActivityStopped(android.app.Activity activity) { KeepAliveJobs.appStopped(); }
            @Override public void onActivitySaveInstanceState(android.app.Activity activity, android.os.Bundle out) {}
            @Override public void onActivityDestroyed(android.app.Activity activity) { UiStyle.forget(activity); }
        });
    }

    public static Context ctx() {
        return instance == null ? null : instance.getApplicationContext();
    }

    public static synchronized Store store() {
        if (store == null && instance != null) store = new Store(instance);
        return store;
    }
}
