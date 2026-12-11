package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;

import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Resolves playable URLs for a YouTube video.
 *
 * YouTube never hands out a plain MP4: the watch page only contains signature-protected URLs,
 * which is why a WebView was needed before. NewPipeExtractor performs the same deciphering a
 * browser does, so the result here is an ordinary progressive URL that ExoPlayer can stream
 * like any other file (video and audio come as two separate URLs and are merged on playback).
 *
 * Licence: NewPipeExtractor is GPLv3. Shipping it makes the whole application GPLv3.
 */
final class YouTubeStream {

    /** A resolved clip: video-only URL plus the audio track that belongs with it. */
    static final class Resolved {
        final String videoUrl;
        final String audioUrl;
        final long durationMs;

        Resolved(String videoUrl, String audioUrl, long durationMs) {
            this.videoUrl = videoUrl;
            this.audioUrl = audioUrl;
            this.durationMs = durationMs;
        }
    }

    private static volatile boolean ready;

    private YouTubeStream() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("yt_stream", Context.MODE_PRIVATE);
    }

    private static synchronized void init() {
        if (ready) return;
        NewPipe.init(new Downloader() {
            @Override
            public Response execute(Request request) throws java.io.IOException {
                HttpURLConnection conn = (HttpURLConnection) new URL(request.url()).openConnection();
                conn.setRequestMethod(request.httpMethod());
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(12000);
                for (Map.Entry<String, List<String>> header : request.headers().entrySet()) {
                    conn.setRequestProperty(header.getKey(), android.text.TextUtils.join(", ", header.getValue()));
                }
                if (request.dataToSend() != null) {
                    conn.setDoOutput(true);
                    conn.getOutputStream().write(request.dataToSend());
                }
                int code = conn.getResponseCode();
                InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                byte[] body = new byte[0];
                if (in != null) {
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(65536);
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    in.close();
                    body = out.toByteArray();
                }
                Map<String, List<String>> headers = new HashMap<>();
                for (Map.Entry<String, List<String>> entry : conn.getHeaderFields().entrySet()) {
                    if (entry.getKey() != null) headers.put(entry.getKey(), entry.getValue());
                }
                conn.disconnect();
                return new Response(code, conn.getResponseMessage(), headers,
                        new String(body, "UTF-8"), request.url());
            }
        });
        ready = true;
    }

    /** Resolves a video id to playable URLs. Blocking: call from a worker thread. */
    static Resolved resolve(Context c, String videoId) {
        if (videoId == null || videoId.isEmpty()) return null;
        String cached = prefs(c).getString("v|" + videoId, "");
        String cachedAudio = prefs(c).getString("a|" + videoId, "");
        long at = prefs(c).getLong("at|" + videoId, 0);
        // googlevideo URLs expire roughly six hours out; an hour is a safe reuse window.
        if (!cached.isEmpty() && !cachedAudio.isEmpty()
                && System.currentTimeMillis() - at < 45L * 60_000L) {
            return new Resolved(cached, cachedAudio, 0);
        }

        try {
            init();
            String url = "https://www.youtube.com/watch?v=" + videoId;
            StreamInfo info = StreamInfo.getInfo(ServiceList.YouTube, url);
            String video = "";
            String audio = "";
            for (VideoStream v : info.getVideoStreams()) {          // muxed, if present
                if (v.getFormat() == null) continue;
                if (video.isEmpty()) video = v.getUrl();
            }
            if (video.isEmpty()) {
                // 360-480p MP4 (h264) is the most compatible with every phone decoder.
                for (VideoStream v : info.getVideoOnlyStreams()) {
                    String res = v.getResolution() == null ? "" : v.getResolution().toLowerCase(Locale.ROOT);
                    boolean mp4 = v.getFormat() != null && v.getFormat().name().contains("MPEG_4");
                    if (res.startsWith("360") && mp4) { video = v.getUrl(); break; }
                }
                if (video.isEmpty()) {
                    for (VideoStream v : info.getVideoOnlyStreams()) {
                        String res = v.getResolution() == null ? "" : v.getResolution().toLowerCase(Locale.ROOT);
                        if (v.getFormat() != null && v.getFormat().name().contains("MPEG_4")
                                && (res.startsWith("480") || res.startsWith("240") || res.startsWith("144"))) {
                            video = v.getUrl();
                            break;
                        }
                    }
                }
                if (video.isEmpty() && !info.getVideoOnlyStreams().isEmpty()) {
                    video = info.getVideoOnlyStreams().get(0).getUrl();
                }
            }
            for (AudioStream a : info.getAudioStreams()) {
                // Prefer m4a at a sane bitrate; opus needs a newer decoder on some phones.
                boolean m4a = a.getFormat() != null && a.getFormat().name().contains("M4A");
                if (m4a && a.getAverageBitrate() >= 96) { audio = a.getUrl(); break; }
            }
            if (audio.isEmpty() && !info.getAudioStreams().isEmpty()) {
                audio = info.getAudioStreams().get(0).getUrl();
            }
            if (video.isEmpty()) return null;

            prefs(c).edit().putString("v|" + videoId, video)
                    .putString("a|" + videoId, audio)
                    .putLong("at|" + videoId, System.currentTimeMillis()).apply();
            return new Resolved(video, audio, info.getDuration() * 1000L);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Best-matching video id for a title, via YouTube search. Blocking. */
    static String search(Context c, String query) {
        if (query == null || query.isEmpty()) return "";
        String key = "q|" + query;
        String cached = prefs(c).getString(key, "");
        if (!cached.isEmpty()) return cached;
        try {
            init();
            SearchInfo search = SearchInfo.getInfo(ServiceList.YouTube,
                    ServiceList.YouTube.getSearchQHFactory().fromQuery(query, new java.util.ArrayList<String>(), ""));
            for (Object item : search.getRelatedItems()) {
                if (!(item instanceof org.schabi.newpipe.extractor.stream.StreamInfoItem)) continue;
                org.schabi.newpipe.extractor.stream.StreamInfoItem stream =
                        (org.schabi.newpipe.extractor.stream.StreamInfoItem) item;
                String id = stream.getUrl() == null ? "" : stream.getUrl();
                int cut = id.indexOf("v=");
                if (cut >= 0) id = id.substring(cut + 2);
                if (id.isEmpty()) continue;
                prefs(c).edit().putString(key, id).apply();
                return id;
            }
        } catch (Throwable ignored) {}
        return "";
    }
}
