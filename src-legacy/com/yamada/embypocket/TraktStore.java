package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Private preferences contain only AES-GCM envelopes, never bearer/refresh plaintext. */
public final class TraktStore {
    private static final String ALIAS="bp.player.trakt.v1";
    private final SharedPreferences prefs;
    public TraktStore(Context c) {prefs=c.getApplicationContext().getSharedPreferences("bp_trakt_secure_v1",Context.MODE_PRIVATE);}
    private SecretKey key() throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore"); ks.load(null);
        if(!ks.containsAlias(ALIAS)) {
            KeyGenerator g=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
            g.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build()); g.generateKey();
        }
        return (SecretKey)ks.getKey(ALIAS,null);
    }
    public synchronized String read(String name) {
        String data=prefs.getString(name,null); if(data==null)return "";
        try {
            String[] parts=data.split(":"); Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)));
            c.updateAAD(name.getBytes(StandardCharsets.UTF_8));
            return new String(c.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
        } catch(Exception e) {prefs.edit().remove(name).commit();return "";}
    }
    public synchronized void write(String name,String value) throws Exception {
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE,key()); c.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        String data=Base64.encodeToString(c.getIV(),Base64.NO_WRAP)+":"+Base64.encodeToString(c.doFinal(value.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
        if(!prefs.edit().putString(name,data).commit())throw new java.io.IOException("安全存储失败");
    }
    public synchronized void clearAccount() {
        SharedPreferences.Editor e=prefs.edit(); for(String k:prefs.getAll().keySet())if(!k.equals("client_id"))e.remove(k);e.commit();
    }
    static String scope(String account) {
        try {byte[] b=MessageDigest.getInstance("SHA-256").digest(account.getBytes(StandardCharsets.UTF_8));StringBuilder s=new StringBuilder();for(byte x:b)s.append(String.format(java.util.Locale.US,"%02x",x&255));return s.toString();}
        catch(Exception e){throw new IllegalStateException(e);}
    }
}
