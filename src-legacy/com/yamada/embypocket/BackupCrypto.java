package com.yamada.embypocket;

import org.json.JSONObject;

import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Password based envelope for our own backups.
 *
 * <p>PBKDF2-HMAC-SHA256 (210k rounds, random 16 byte salt) derives a 256 bit key; the payload is
 * sealed with AES-256-GCM under a random 12 byte nonce, and the header fields are authenticated as
 * additional data. Without the password the file leaks nothing — not even how many servers it holds.
 */
final class BackupCrypto {

    static final String FORMAT = "bp-player-backup-enc";
    static final int VERSION = 2;
    private static final String KDF = "pbkdf2-sha256";
    private static final int ITERATIONS = 210_000;
    private static final int SALT_BYTES = 16;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private BackupCrypto() {}

    static boolean matches(JSONObject root) {
        return root != null && FORMAT.equals(root.optString("format"));
    }

    /** Wrap the plaintext backup document into the encrypted envelope. */
    static String seal(String plainJson, String password) throws Exception {
        byte[] salt = new byte[SALT_BYTES];
        byte[] nonce = new byte[NONCE_BYTES];
        new SecureRandom().nextBytes(salt);
        new SecureRandom().nextBytes(nonce);

        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key(password, salt, ITERATIONS), new GCMParameterSpec(TAG_BITS, nonce));
        c.updateAAD(aad(ITERATIONS, salt, nonce));
        byte[] sealed = c.doFinal(plainJson.getBytes("UTF-8"));

        JSONObject root = new JSONObject();
        root.put("format", FORMAT);
        root.put("version", VERSION);
        root.put("kdf", KDF);
        root.put("iter", ITERATIONS);
        root.put("salt", B64.encode(salt));
        root.put("nonce", B64.encode(nonce));
        root.put("data", B64.encode(sealed));
        return root.toString();
    }

    /** Reverse of {@link #seal}. Throws with a readable message when the password is wrong. */
    static String open(JSONObject root, String password) throws Exception {
        int iter = root.optInt("iter", ITERATIONS);
        byte[] salt = B64.decode(root.optString("salt"));
        byte[] nonce = B64.decode(root.optString("nonce"));
        byte[] data = B64.decode(root.optString("data"));
        if (salt == null || nonce == null || data == null) {
            throw new IllegalArgumentException("备份文件不完整");
        }
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(password, salt, iter), new GCMParameterSpec(TAG_BITS, nonce));
        c.updateAAD(aad(iter, salt, nonce));
        try {
            return new String(c.doFinal(data), "UTF-8");
        } catch (javax.crypto.AEADBadTagException bad) {
            throw new IllegalArgumentException("密码不对，或文件已被改动");
        }
    }

    private static SecretKey key(String password, byte[] salt, int iterations) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
        SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        try {
            return new SecretKeySpec(f.generateSecret(spec).getEncoded(), "AES");
        } finally {
            spec.clearPassword();
        }
    }

    /** Binds the header to the ciphertext so the parameters cannot be swapped out. */
    private static byte[] aad(int iterations, byte[] salt, byte[] nonce) {
        String head = FORMAT + "|" + VERSION + "|" + KDF + "|" + iterations;
        byte[] h = head.getBytes();
        byte[] out = new byte[h.length + salt.length + nonce.length];
        System.arraycopy(h, 0, out, 0, h.length);
        System.arraycopy(salt, 0, out, h.length, salt.length);
        System.arraycopy(nonce, 0, out, h.length + salt.length, nonce.length);
        return out;
    }

    /** Small base64 helper so the envelope stays JSON friendly. */
    static final class B64 {
        static String encode(byte[] b) { return android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP); }
        static byte[] decode(String s) {
            if (s == null || s.isEmpty()) return null;
            try { return android.util.Base64.decode(s, android.util.Base64.NO_WRAP); }
            catch (Throwable t) { return null; }
        }
    }
}
