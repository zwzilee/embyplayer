package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * Card-key activation for the hidden features.
 *
 * The token is a RS256 payload signed by the Cloudflare Worker; the private key never
 * leaves the Worker, so a modified client still cannot mint one. Verification is local,
 * which means an activated device keeps working offline until the token expires.
 */
final class License {
    /** Change this to your deployed Worker URL, e.g. https://bp-license.xxx.workers.dev */
    static final String ENDPOINT = "https://bp-license.bp-player-app.workers.dev";
    private static final String PREFS = "license";
    private static final String TOKEN = "token";

    /** Public half of the signing key. Safe to ship; useless without the private half. */
    private static final String PUBLIC_PEM =
            "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAwvLmqlTNEWmJpms3ciuE" +
            "BAn0MGmOMq66LgE21txPItYznUd+CFMdXDcGgF/YVNN0i1e7/TG/fZ7y3ssVClb5" +
            "r0G9ObLOAY2tH/1K2lx3p7Q4ggX7lsBJZLhqn5NS4zcldmCs/qmVcizBD8uDfQct" +
            "jlbgPFI/bfxmZjGIrnL0/4D6b1FLLMNBhWwRuh6E7gCB4uAyly0O/Mf/1WEPQqnl" +
            "Xa1IEaadYOud4bv4FjnUhEKtSeQP3iD6ytdvxYvAnPdxjcAtScA0GFkuFjvxkCmt" +
            "Lxtd83LI4VZJYGDmSObMmwBCx3+aR4SBAUE6wvgSmOlN2eYXFFk1o/oLN8UaWyYL" +
            "xQIDAQAB";

    private License() {}

    static String deviceId(Context c) {
        String android = "";
        try {
            android = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (RuntimeException ignored) {}
        String seed = (android == null ? "" : android) + "|" + c.getPackageName() + "|bp-license-v1";
        return Util.md5(seed);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** True when a stored token verifies and has not expired. No network needed. */
    static boolean licensed(Context c) {
        String token = prefs(c).getString(TOKEN, "");
        if (token == null || token.isEmpty()) return false;
        return verifyToken(token, deviceId(c)) != null;
    }

    static long expiry(Context c) {
        JSONObject payload = verifyToken(prefs(c).getString(TOKEN, ""), deviceId(c));
        return payload == null ? 0 : payload.optLong("exp", 0);
    }

    static void clear(Context c) {
        prefs(c).edit().remove(TOKEN).apply();
    }

    /** Returns the decoded payload when signature and device both check out. */
    private static JSONObject verifyToken(String token, String device) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3) return null;
            byte[] signed = (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);
            byte[] signature = Base64.getUrlDecoder().decode(parts[2]);
            PublicKey key = KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(PUBLIC_PEM)));
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(key);
            verifier.update(signed);
            if (!verifier.verify(signature)) return null;
            JSONObject payload = new JSONObject(new String(
                    Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8));
            if (!device.equals(payload.optString("d", ""))) return null;
            long exp = payload.optLong("exp", 0);
            if (exp > 0 && exp < System.currentTimeMillis()) return null;
            return payload;
        } catch (Exception | OutOfMemoryError ignored) {
            return null;
        }
    }

    interface Result { void done(boolean ok, String message); }

    /** Redeems a card key against the Worker. Runs on a background thread. */
    static void activate(final Context context, final String cardKey, final Result result) {
        final Context app = context.getApplicationContext();
        final String device = deviceId(app);
        new Thread(() -> {
            String message;
            boolean ok = false;
            HttpURLConnection connection = null;
            try {
                JSONObject body = new JSONObject().put("key", cardKey.trim()).put("device", device);
                connection = (HttpURLConnection) new URL(ENDPOINT + "/activate").openConnection();
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(12000);
                connection.setReadTimeout(15000);
                connection.setInstanceFollowRedirects(false);
                connection.setDoOutput(true);
                connection.setRequestProperty("content-type", "application/json; charset=utf-8");
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
                int status = connection.getResponseCode();
                InputStream in = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
                String text = in == null ? "" : read(in);
                JSONObject reply = text.isEmpty() ? new JSONObject() : new JSONObject(text);
                if (status >= 200 && status < 300 && reply.optBoolean("ok")) {
                    String token = reply.optString("token", "");
                    if (verifyToken(token, device) != null) {
                        prefs(app).edit().putString(TOKEN, token).apply();
                        ok = true;
                        message = "激活成功";
                    } else {
                        message = "服务器返回的令牌无效";
                    }
                } else {
                    message = reply.optString("error", "激活失败（HTTP " + status + "）");
                }
            } catch (Exception e) {
                message = "无法连接激活服务，请检查网络";
            } finally {
                if (connection != null) connection.disconnect();
            }
            final boolean success = ok;
            final String text = message;
            result.done(success, text);
        }, "license-activate").start();
    }

    private static String read(InputStream in) throws Exception {
        try (InputStream input = in; ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[4096];
            int n;
            int total = 0;
            while ((n = input.read(chunk)) != -1) {
                total += n;
                if (total > 64 * 1024) break;
                buffer.write(chunk, 0, n);
            }
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}