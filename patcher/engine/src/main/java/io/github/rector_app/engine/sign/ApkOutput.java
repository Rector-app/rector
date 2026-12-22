package io.github.rector_app.engine.sign;

import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;
import com.reandroid.archive.InputSource;
import io.github.rector_app.engine.PatchContext;
import io.github.rector_app.engine.PatchException;
import io.github.rector_app.engine.PatchException.Reason;
import io.github.rector_app.engine.SigningKey;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Collections;

/** Writes the patched APK, signs it (v2+v3, aligned) and verifies it. {@code out} only appears on success. */
public final class ApkOutput {
    private ApkOutput() { }

    public static void write(PatchContext ctx, SigningKey key, File out) throws PatchException, IOException {
        File unsigned = new File(ctx.workDir, "unsigned.apk");
        File signed = new File(ctx.workDir, "signed.apk");
        File tmp = new File(out.getPath() + ".tmp");
        try {
            // extractNativeLibs=false needs stored .so; Android 11+ needs a stored resources.arsc
            for (InputSource s : ctx.apk.getZipEntryMap().listInputSources()) {
                String p = s.getAlias();
                if (p.endsWith(".so") || p.equals("resources.arsc")) s.setUncompressed(true);
            }
            ctx.apk.writeApk(unsigned);
            ctx.checkCancelled();

            ApkSigner.SignerConfig sc = new ApkSigner.SignerConfig.Builder("rector", key.privateKey, key.certificates).build();
            ApkSigner signer = new ApkSigner.Builder(Collections.singletonList(sc))
                    .setInputApk(unsigned)
                    .setOutputApk(signed)
                    .setMinSdkVersion(26)
                    .setV1SigningEnabled(false)
                    .setV2SigningEnabled(true)
                    .setV3SigningEnabled(true)
                    .setAlignmentPreserved(false)
                    .setLibraryPageAlignmentBytes(16384)
                    .setCreatedBy("Rector")
                    .build();
            try {
                signer.sign();
            } catch (Exception e) {
                throw new PatchException(Reason.INTERNAL, "signing failed: " + e, e);
            }
            unsigned.delete();

            ApkVerifier.Result r;
            try {
                r = new ApkVerifier.Builder(signed).setMinCheckedPlatformVersion(26).build().verify();
            } catch (Exception e) {
                throw new PatchException(Reason.INTERNAL, "verifying failed: " + e, e);
            }
            if (!r.isVerified()) throw new PatchException(Reason.INTERNAL, "signature does not verify: " + r.getErrors());

            if (!signed.renameTo(out)) {           // other file system: copy, then rename
                try (InputStream in = new FileInputStream(signed); OutputStream o = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                }
                if (!tmp.renameTo(out)) throw new IOException("can't write " + out);
            }
            ctx.log("signed APK: " + out.length() / 1024 + " KB");
        } finally {
            unsigned.delete();
            signed.delete();
            tmp.delete();
        }
    }
}
