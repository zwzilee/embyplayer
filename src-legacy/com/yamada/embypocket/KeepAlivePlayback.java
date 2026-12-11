package com.yamada.embypocket;

import android.content.Context;

/**
 * Legacy build cannot keep a media session alive in the background: the platform
 * MediaPlayer has no equivalent of a MediaSession + decoupled player. Rather than
 * silently pretending, every start throws and the caller reports "unsupported".
 */
final class KeepAlivePlayback {

    interface Callback {
        void finished(boolean ok, String detail);

        void progress(long playedMs, long requiredMs);

        void status(String detail);
    }

    private KeepAlivePlayback() {
    }

    static Runnable start(Context context, Server server, String item,
                          long duration, Callback callback) {
        throw new RuntimeException("这一版不支持后台保活播放");
    }

    static Runnable start(Context context, Server server, String item,
                          long duration, long resumeMs, Callback callback) {
        throw new RuntimeException("这一版不支持后台保活播放");
    }

    static String explain(int code) {
        return "播放错误（" + code + "）";
    }
}
