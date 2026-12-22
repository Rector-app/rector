package io.github.rector_app.patcher;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import io.github.rector_app.engine.SigningKey;
import io.github.rector_app.engine.sign.Keys;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * The key Rector is signed with, made once on this phone. Stored as PKCS12 (signing.p12) whose random
 * password is encrypted with an Android Keystore key, so a copy of the app's files alone is useless.
 */
final class KeyStorage {
    private static final String WRAP = "rector-wrap";

    static boolean exists(Context c) { return file(c).exists() && pass(c).exists(); }

    static synchronized SigningKey getOrCreate(Context c) throws Exception {
        if (exists(c)) {
            char[] pw = null;
            try { pw = password(c); }
            catch (javax.crypto.AEADBadTagException | java.security.UnrecoverableKeyException | java.security.InvalidKeyException e) {
                // made on another phone, or Android lost its key: this one can never be read again. Make a new one
                // (an installed Rector then has to go first; the installer says so).
                State.log("signing key can't be read: " + e);
                file(c).renameTo(new File(c.getFilesDir(), "signing.p12.unreadable"));
                pass(c).renameTo(new File(c.getFilesDir(), "signing.pass.unreadable"));
            }
            if (pw != null) try (InputStream in = new FileInputStream(file(c))) { return Keys.load(in, pw); }
        }
        SigningKey k = Keys.generate();
        store(c, k);
        return k;
    }

    static synchronized void store(Context c, SigningKey k) throws Exception {
        byte[] raw = new byte[24];
        new SecureRandom().nextBytes(raw);
        char[] pw = Base64.encodeToString(raw, Base64.NO_WRAP).toCharArray();
        File tmp = new File(c.getFilesDir(), "signing.p12.tmp");
        try (OutputStream o = new FileOutputStream(tmp)) { Keys.save(k, pw, o); }
        Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
        ci.init(Cipher.ENCRYPT_MODE, wrapKey());
        byte[] enc = ci.doFinal(new String(pw).getBytes(StandardCharsets.UTF_8));
        byte[] iv = ci.getIV();
        File ptmp = new File(c.getFilesDir(), "signing.pass.tmp");
        try (OutputStream o = new FileOutputStream(ptmp)) { o.write(iv.length); o.write(iv); o.write(enc); }
        if (!tmp.renameTo(file(c)) || !ptmp.renameTo(pass(c))) throw new java.io.IOException("can't store key");
    }

    static void backup(Context c, OutputStream out, char[] pw) throws Exception {
        Keys.save(getOrCreate(c), pw, out);
    }

    static void restore(Context c, InputStream in, char[] pw) throws Exception {
        store(c, Keys.load(in, pw));
    }

    private static char[] password(Context c) throws Exception {
        byte[] all;
        try (InputStream in = new FileInputStream(pass(c))) { all = PatchService.readAll(in); }   // readAllBytes is API 33
        int n = all[0];
        Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
        ci.init(Cipher.DECRYPT_MODE, wrapKey(), new GCMParameterSpec(128, all, 1, n));
        byte[] pw = ci.doFinal(all, 1 + n, all.length - 1 - n);
        return new String(pw, StandardCharsets.UTF_8).toCharArray();
    }

    private static SecretKey wrapKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(WRAP)) return (SecretKey) ks.getKey(WRAP, null);
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(WRAP, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return g.generateKey();
    }

    private static File file(Context c) { return new File(c.getFilesDir(), "signing.p12"); }
    private static File pass(Context c) { return new File(c.getFilesDir(), "signing.pass"); }

    private KeyStorage() { }
}
