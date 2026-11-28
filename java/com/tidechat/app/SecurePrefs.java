package com.tidechat.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Stores the API key encrypted with an Android Keystore AES-GCM key.
 * Falls back to a clearly marked plain value only if the keystore is unavailable.
 */
public final class SecurePrefs {
    private static final String STORE = "deepseek_secure";
    private static final String ALIAS = "deepseek_api_key_v1";
    private static final String PREFIX_ENC = "enc:";
    private static final String PREFIX_PLAIN = "plain:";
    private final SharedPreferences sp;
    private final Context context;

    public SecurePrefs(Context c) {
        context = c.getApplicationContext();
        sp = c.getSharedPreferences(STORE, Context.MODE_PRIVATE);
    }

    public String get(String name) {
        String raw = sp.getString(name, "");
        if (raw == null || raw.isEmpty()) return "";
        if (raw.startsWith(PREFIX_PLAIN)) return raw.substring(PREFIX_PLAIN.length());
        if (!raw.startsWith(PREFIX_ENC)) return raw;
        try {
            byte[] all = Base64.decode(raw.substring(PREFIX_ENC.length()), Base64.NO_WRAP);
            byte[] iv = new byte[12];
            byte[] body = new byte[all.length - 12];
            System.arraycopy(all, 0, iv, 0, 12);
            System.arraycopy(all, 12, body, 0, body.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(body), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    public void put(String name, String value) {
        if (value == null) value = "";
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = cipher.getIV();
            byte[] body = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + body.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(body, 0, all, iv.length, body.length);
            sp.edit().putString(name, PREFIX_ENC + Base64.encodeToString(all, Base64.NO_WRAP)).apply();
        } catch (Exception e) {
            sp.edit().putString(name, PREFIX_PLAIN + value).apply();
        }
    }

    private SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) {
            return (SecretKey) ks.getKey(ALIAS, null);
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }
}
