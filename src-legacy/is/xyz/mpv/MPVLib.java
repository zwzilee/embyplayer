package is.xyz.mpv;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.Surface;

import java.util.ArrayList;
import java.util.List;

/**
 * JNI contract class for libmpv (libplayer.so from mpv-android).
 *
 * The native library does NOT use RegisterNatives — its entry points are named
 * Java_is_xyz_mpv_MPVLib_<method> and expect a jobject receiver, so this class
 * must live in package is.xyz.mpv, keep the exact name MPVLib, and declare the
 * playback functions as INSTANCE (non-static) native methods. The static
 * callbacks below (event / eventProperty / logMessage) are what libmpv calls
 * back into.
 */
public final class MPVLib {

    public static final MPVLib INSTANCE = new MPVLib();

    private static final List<EventObserver> observers = new ArrayList<>();
    private static final List<LogObserver> logObservers = new ArrayList<>();

    static {
        System.loadLibrary("mpv");
        System.loadLibrary("player");
    }

    private MPVLib() {}

    public interface EventObserver {
        void event(int eventId);

        void eventProperty(String property);

        void eventProperty(String property, boolean value);

        void eventProperty(String property, double value);

        void eventProperty(String property, long value);

        void eventProperty(String property, String value);
    }

    public interface LogObserver {
        void logMessage(String prefix, int level, String text);
    }

    public static void addObserver(EventObserver o) {
        synchronized (observers) { if (o != null && !observers.contains(o)) observers.add(o); }
    }

    public static void removeObserver(EventObserver o) {
        synchronized (observers) { observers.remove(o); }
    }

    public static void addLogObserver(LogObserver o) {
        synchronized (logObservers) { if (o != null && !logObservers.contains(o)) logObservers.add(o); }
    }

    public static void removeLogObserver(LogObserver o) {
        synchronized (logObservers) { logObservers.remove(o); }
    }

    /* ---------- callbacks invoked from native ---------- */

    public static void event(int eventId) {
        List<EventObserver> copy;
        synchronized (observers) { copy = new ArrayList<>(observers); }
        for (EventObserver o : copy) {
            try { o.event(eventId); } catch (Throwable ignored) {}
        }
    }

    public static void eventProperty(String property) {
        List<EventObserver> copy;
        synchronized (observers) { copy = new ArrayList<>(observers); }
        for (EventObserver o : copy) {
            try { o.eventProperty(property); } catch (Throwable ignored) {}
        }
    }

    public static void eventProperty(String property, boolean value) {
        List<EventObserver> copy;
        synchronized (observers) { copy = new ArrayList<>(observers); }
        for (EventObserver o : copy) {
            try { o.eventProperty(property, value); } catch (Throwable ignored) {}
        }
    }

    public static void eventProperty(String property, long value) {
        List<EventObserver> copy;
        synchronized (observers) { copy = new ArrayList<>(observers); }
        for (EventObserver o : copy) {
            try { o.eventProperty(property, value); } catch (Throwable ignored) {}
        }
    }

    public static void eventProperty(String property, double value) {
        List<EventObserver> copy;
        synchronized (observers) { copy = new ArrayList<>(observers); }
        for (EventObserver o : copy) {
            try { o.eventProperty(property, value); } catch (Throwable ignored) {}
        }
    }

    public static void eventProperty(String property, String value) {
        List<EventObserver> copy;
        synchronized (observers) { copy = new ArrayList<>(observers); }
        for (EventObserver o : copy) {
            try { o.eventProperty(property, value); } catch (Throwable ignored) {}
        }
    }

    public static void logMessage(String prefix, int level, String text) {
        List<LogObserver> copy;
        synchronized (logObservers) { copy = new ArrayList<>(logObservers); }
        for (LogObserver o : copy) {
            try { o.logMessage(prefix, level, text); } catch (Throwable ignored) {}
        }
    }

    /* ---------- native methods (instance scope, names must not change) ---------- */

    public native void create(Context context);

    public native void init();

    public native void destroy();

    public native void attachSurface(Surface surface);

    public native void detachSurface();

    public native void command(String[] cmd);

    public native int setOptionString(String name, String value);

    public native void setPropertyString(String name, String value);

    public native void setPropertyBoolean(String name, boolean value);

    public native void setPropertyInt(String name, int value);

    public native void setPropertyDouble(String name, double value);

    public native String getPropertyString(String name);

    public native Boolean getPropertyBoolean(String name);

    public native Integer getPropertyInt(String name);

    public native Double getPropertyDouble(String name);

    public native void observeProperty(String name, int format);

    public native Bitmap grabThumbnail(int width);

    /* ---------- property format constants (mpv client.h) ---------- */

    public static final int MPV_FORMAT_NONE = 0;
    public static final int MPV_FORMAT_STRING = 1;
    public static final int MPV_FORMAT_FLAG = 3;
    public static final int MPV_FORMAT_INT64 = 4;
    public static final int MPV_FORMAT_DOUBLE = 5;

    /* ---------- event ids (mpv client.h) ---------- */

    public static final int MPV_EVENT_NONE = 0;
    public static final int MPV_EVENT_SHUTDOWN = 1;
    public static final int MPV_EVENT_LOG_MESSAGE = 2;
    public static final int MPV_EVENT_GET_PROPERTY_REPLY = 3;
    public static final int MPV_EVENT_SET_PROPERTY_REPLY = 4;
    public static final int MPV_EVENT_COMMAND_REPLY = 5;
    public static final int MPV_EVENT_START_FILE = 6;
    public static final int MPV_EVENT_END_FILE = 7;
    public static final int MPV_EVENT_FILE_LOADED = 8;
    public static final int MPV_EVENT_IDLE = 11;
    public static final int MPV_EVENT_TICK = 14;
    public static final int MPV_EVENT_CLIENT_MESSAGE = 16;
    public static final int MPV_EVENT_VIDEO_RECONFIG = 17;
    public static final int MPV_EVENT_AUDIO_RECONFIG = 18;
    public static final int MPV_EVENT_SEEK = 20;
    public static final int MPV_EVENT_PLAYBACK_RESTART = 21;
    public static final int MPV_EVENT_PROPERTY_CHANGE = 22;
    public static final int MPV_EVENT_QUEUE_OVERFLOW = 24;
}
