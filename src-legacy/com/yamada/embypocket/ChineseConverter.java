package com.yamada.embypocket;

import android.content.Context;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/** Offline OpenCC 1.1.9 dictionaries, longest phrase first; no JNI or network.
 * Modes: 0 unchanged, 1 traditional->simplified, 2 simplified->traditional.
 * First load (including static convert) MUST run on the caller's worker executor.
 * Uses OpenCC's first alternative. Longest-forward matching is deliberately
 * simpler than OpenCC's mmseg segmenter, and is not claimed byte-identical.
 */
public final class ChineseConverter {
    public interface AssetLoader { InputStream open(String path) throws IOException; }
    private final AssetLoader loader;
    private volatile Dictionary toSimple, toTraditional;
    private static volatile ChineseConverter shared;

    public ChineseConverter(final Context context) {
        if (context == null) throw new IllegalArgumentException("Context is required for OpenCC assets");
        final android.content.res.AssetManager assets = context.getApplicationContext().getAssets();
        loader = new AssetLoader() {
            @Override public InputStream open(String path) throws IOException { return assets.open(path); }
        };
    }

    /** JVM tests or alternate asset source; paths include opencc/ and .txt.gz. */
    public ChineseConverter(AssetLoader loader) {
        if (loader == null) throw new IllegalArgumentException("AssetLoader is required");
        this.loader = loader;
    }

    public static String convert(Context context, String text, int mode) throws IOException {
        checkMode(mode);
        if (mode == 0 || text == null || text.isEmpty()) return text;
        ChineseConverter instance = shared;
        if (instance == null) {
            synchronized (ChineseConverter.class) {
                instance = shared;
                if (instance == null) {
                    if (context == null) throw new IOException("OpenCC assets require application Context");
                    shared = instance = new ChineseConverter(context);
                }
            }
        }
        return instance.convert(text, mode);
    }

    public String convert(String text, int mode) throws IOException {
        checkMode(mode);
        if (mode == 0 || text == null || text.isEmpty()) return text;
        Dictionary dict = dictionary(mode);
        StringBuilder out = new StringBuilder(text.length());
        for (int pos = 0; pos < text.length();) {
            String replacement = null;
            int consumed = 0;
            for (int length : dict.lengths) {
                if (pos + length > text.length()) continue;
                // Do not split supplementary Unicode characters at either end.
                int end = pos + length;
                if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) continue;
                replacement = dict.entries.get(text.substring(pos, end));
                if (replacement != null) { consumed = length; break; }
            }
            if (replacement != null) {
                out.append(replacement);
                pos += consumed;
            } else {
                int cp = text.codePointAt(pos);
                out.appendCodePoint(cp);
                pos += Character.charCount(cp);
            }
        }
        return out.toString();
    }

    private Dictionary dictionary(int mode) throws IOException {
        Dictionary dict = mode == 1 ? toSimple : toTraditional;
        if (dict != null) return dict;
        synchronized (this) {
            dict = mode == 1 ? toSimple : toTraditional;
            if (dict == null) {
                Map<String, String> entries = new HashMap<>();
                String prefix = mode == 1 ? "TS" : "ST";
                load(entries, prefix + "Characters");
                load(entries, prefix + "Phrases"); // phrases override character alternatives
                dict = new Dictionary(entries);
                if (mode == 1) toSimple = dict; else toTraditional = dict;
            }
        }
        return dict;
    }

    private void load(Map<String, String> target, String name) throws IOException {
        int chars = 0, lines = 0, accepted = 0;
        try (InputStream in = loader.open("opencc/" + name + ".txt.gz");
             GZIPInputStream gzip = new GZIPInputStream(in);
             BufferedReader reader = new BufferedReader(new InputStreamReader(gzip, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (++lines > 100000 || (chars += line.length()) > 4000000 || line.length() > 1024)
                    throw new IOException("OpenCC dictionary exceeds safety limit");
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                int tab = line.indexOf('\t');
                if (tab <= 0 || tab == line.length() - 1) throw new IOException("Invalid OpenCC dictionary");
                String key = line.substring(0, tab);
                String values = line.substring(tab + 1);
                int space = values.indexOf(' ');
                String value = space < 0 ? values : values.substring(0, space);
                if (key.length() > 128 || value.isEmpty()) throw new IOException("Invalid OpenCC entry");
                target.put(key, value);
                accepted++;
            }
        }
        if (accepted == 0) throw new IOException("Empty OpenCC dictionary");
    }

    private static final class Dictionary {
        final Map<String, String> entries;
        final int[] lengths;
        Dictionary(Map<String, String> map) {
            entries = Collections.unmodifiableMap(map);
            Set<Integer> sizes = new HashSet<>();
            for (String key : map.keySet()) sizes.add(key.length());
            java.util.List<Integer> list = new java.util.ArrayList<>(sizes);
            Collections.sort(list, Collections.reverseOrder());
            lengths = new int[list.size()];
            for (int i = 0; i < lengths.length; i++) lengths[i] = list.get(i);
        }
    }

    public static void checkMode(int mode) {
        if (mode < 0 || mode > 2) throw new IllegalArgumentException("Conversion mode must be 0, 1 or 2");
    }
}
