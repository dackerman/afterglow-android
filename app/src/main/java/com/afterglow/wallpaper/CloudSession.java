package com.afterglow.wallpaper;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class CloudSession {
    private static final String ALIAS = "afterglow-cloud-session";
    private static final String ENTRY = "session";
    private static final String IV = "iv";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    record Connection(String origin, String handle, String token, String accountId) {
        String scope() { return accountId.isEmpty() ? "" : origin + "/" + accountId + "/"; }
        String prefix() { return "cloud:" + origin + "/" + handle + "/"; }
        boolean writable() { return !accountId.isEmpty() && token.startsWith("sync1_"); }
    }

    private final SharedPreferences prefs;

    CloudSession(Context context) {
        prefs = context.getSharedPreferences("cloud", Context.MODE_PRIVATE);
    }

    Connection load() throws IOException {
        String saved = prefs.getString(ENTRY, null);
        if (saved == null) return null;
        try {
            byte[] iv = Base64.decode(prefs.getString(IV, ""), Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, iv));
            byte[] data = cipher.doFinal(Base64.decode(saved, Base64.NO_WRAP));
            JSONObject json = new JSONObject(new String(data, StandardCharsets.UTF_8));
            return new Connection(CloudSyncClient.httpsOrigin(json.getString("origin")),
                    json.getString("handle"), json.getString("token"), json.optString("accountId"));
        } catch (GeneralSecurityException | IllegalArgumentException | JSONException error) {
            throw new IOException("This phone’s connection could not be opened. Pair it again.", error);
        }
    }

    void save(Connection connection) throws IOException {
        try {
            JSONObject json = new JSONObject()
                    .put("origin", connection.origin())
                    .put("handle", connection.handle())
                    .put("accountId", connection.accountId())
                    .put("token", connection.token());
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            byte[] data = cipher.doFinal(json.toString().getBytes(StandardCharsets.UTF_8));
            if (!prefs.edit()
                    .putString("prefix", connection.prefix())
                    .putString("scope", connection.writable() ? connection.scope() : "")
                    .putString(ENTRY, Base64.encodeToString(data, Base64.NO_WRAP))
                    .putString(IV, Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                    .commit()) {
                throw new IOException("Could not save this phone’s connection.");
            }
        } catch (GeneralSecurityException | JSONException error) {
            throw new IOException("Could not save this phone’s connection.", error);
        }
    }

    void clear() throws IOException {
        if (!prefs.edit().remove("prefix").remove("scope").remove(ENTRY).remove(IV).commit()) {
            throw new IOException("Could not clear this phone’s connection.");
        }
    }

    private static SecretKey key(boolean create) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.getKey(ALIAS, null) instanceof SecretKey key) return key;
        if (!create) throw new GeneralSecurityException("No cloud session key");

        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }
}
