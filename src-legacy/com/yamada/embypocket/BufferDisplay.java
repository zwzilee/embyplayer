package com.yamada.embypocket;

import java.util.Locale;

/** Formatting of the player's actual stream throughput, not all-device traffic. */
final class BufferDisplay {
    /** Only the rate: KB/s below one MiB/s, MB/s above. Zero shows as 0.0 KB/s. */
    static String speed(long bytesPerSecond) {
        long value=Math.max(0,bytesPerSecond);
        if(value<1024*1024) return String.format(Locale.US,"%.1f KB/s",value/1024.0);
        return String.format(Locale.US,"%.2f MB/s",value/(1024.0*1024));
    }
    /** Centre hint only; the rate lives in the top bar, so it is never repeated here. */
    static String status(boolean waiting) {
        return waiting?"缓冲中…":"";
    }

    /** Below this the stream cannot keep up with most sources, so say so instead of spinning. */
    static final long SLOW_BYTES_PER_SECOND = 700L * 1024;

    /**
     * Centre hint that names a slow link. A spinner that never resolves reads as a frozen app;
     * the measured rate makes it obvious the network, not the player, is the bottleneck.
     */
    static String status(boolean waiting, long bytesPerSecond) {
        if(!waiting) return "";
        if(bytesPerSecond>0&&bytesPerSecond<SLOW_BYTES_PER_SECOND)
            return "缓冲中…  网络较慢 " + speed(bytesPerSecond);
        return "缓冲中…";
    }

    /** Shown once a wait outlives any plausible first-packet delay. */
    static String stuck(long waitedMs) {
        if(waitedMs<25000) return "";
        return "网络太慢，按返回键退出";
    }
}
