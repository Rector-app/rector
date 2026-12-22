package io.github.rector_app.engine.res;

import com.android.apksig.ApkVerifier;
import com.android.apksig.SigningCertificateLineage;
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock;
import com.reandroid.arsc.chunk.xml.ResXmlAttribute;
import com.reandroid.arsc.chunk.xml.ResXmlElement;
import io.github.rector_app.engine.PatchContext;
import io.github.rector_app.engine.PatchException;
import io.github.rector_app.engine.PatchException.Reason;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Step CHECK: are base.apk and the splits really the installed Magister, complete and undamaged?
 * Runs before anything is merged, so a wrong input fails with a clear BAD_SOURCE message
 * instead of a confusing error halfway through.
 */
public final class SourceCheck {
    private SourceCheck() { }

    /** The file the .NET assemblies live in; one per ABI (lib/arm64-v8a/..., lib/armeabi-v7a/...). */
    static final String STORE = "libassembly-store.so";

    // android: attribute ids of the manifest
    private static final int ATTR_VERSION_CODE = 0x0101021b;
    private static final int ATTR_VERSION_CODE_MAJOR = 0x01010576;

    public static void check(PatchContext ctx) throws PatchException, IOException {
        String pkg = ctx.bundle.sourcePackage;

        // 1. base.apk: readable APK of the right package, not a split. Cheap checks first, so a
        //    wrong file gets the message that fits it before the (slower) signature check.
        Apk base = open(ctx.source.base, "base.apk");
        if (!pkg.equals(base.pkg))
            throw bad(name(ctx.source.base) + " is the app " + base.pkg + ", not Magister (" + pkg + ")");
        if (base.split != null)
            throw bad(name(ctx.source.base) + " is a split APK (" + base.split + "), not Magister's base.apk");
        for (String required : new String[]{"AndroidManifest.xml", "resources.arsc", "classes.dex"})
            if (!base.entries.contains(required))
                throw bad(name(ctx.source.base) + " has no " + required + "; it is not a complete app");

        // 2. its signer must be Iddink's
        verifySigner(ctx, ctx.source.base, "base.apk", true);

        // 3. version: the PackageManager's number must be the file's (else Magister was updated
        //    while we read it); an untested version is only logged, the anchors decide
        if (ctx.source.versionCode != -1 && ctx.source.versionCode != base.versionCode)
            throw bad("Magister changed while it was read (version " + ctx.source.versionCode
                    + " installed, " + base.versionCode + " in base.apk); try again");
        if (ctx.bundle.testedVersions.contains(base.versionCode))
            ctx.log("Magister versionCode " + base.versionCode + " (tested)");
        else
            ctx.log("Magister versionCode " + base.versionCode + " is not in the tested list "
                    + ctx.bundle.testedVersions + "; trying anyway");

        // 4. splits: same app, real splits, no duplicates, same signer
        Set<String> splitNames = new HashSet<>();
        List<Apk> all = new ArrayList<>();
        all.add(base);
        for (File f : ctx.source.splits) {
            ctx.checkCancelled();
            Apk s = open(f, "split");
            if (!pkg.equals(s.pkg))
                throw bad("split " + name(f) + " belongs to " + s.pkg + ", not to Magister (" + pkg + ")");
            if (s.split == null)
                throw bad(name(f) + " is a base APK, not a split of Magister");
            if (!splitNames.add(s.split))
                throw bad("split " + s.split + " was given twice");
            if (s.versionCode != base.versionCode)
                // Android never installs that combination; seen with hand-copied test files
                ctx.log("warning: split " + s.split + " has versionCode " + s.versionCode
                        + ", base " + base.versionCode);
            verifySigner(ctx, f, "split " + s.split, false);
            all.add(s);
        }

        // 5. native code: every lib/<abi>/ holds an assembly store, at least one ABI exists,
        //    and no file comes from two APKs
        Map<String, String> libOwner = new HashMap<>();
        Map<String, Boolean> abis = new TreeMap<>();
        for (Apk a : all) {
            for (String e : a.entries) {
                if (!e.startsWith("lib/")) continue;
                String prev = libOwner.put(e, a.label);
                if (prev != null) throw bad(e + " is in both " + prev + " and " + a.label);
                int slash = e.indexOf('/', 4);
                if (slash < 0) continue;
                String abi = e.substring(4, slash);
                boolean store = e.equals("lib/" + abi + "/" + STORE);
                abis.put(abi, abis.getOrDefault(abi, false) || store);
            }
        }
        if (abis.isEmpty())
            throw bad("no native libraries found: the split with Magister's code for this phone's "
                    + "processor (split_config.arm64_v8a.apk or similar) is missing");
        for (Map.Entry<String, Boolean> e : abis.entrySet())
            if (!e.getValue())
                throw new PatchException(Reason.SOURCE_CHANGED,
                        "lib/" + e.getKey() + "/ has no " + STORE + " (Magister's .NET code moved)");
        ctx.log("source: base + " + ctx.source.splits.size() + " splits " + new TreeSet<>(splitNames)
                + ", ABIs " + abis.keySet());
    }

    /** What we need to know of one input APK. */
    private static final class Apk {
        String label;
        String pkg;
        String split;
        long versionCode;
        final Set<String> entries = new HashSet<>();
    }

    private static Apk open(File f, String what) throws PatchException {
        if (f == null) throw bad(what + " missing");
        if (!f.isFile() || !f.canRead() || f.length() == 0)
            throw bad(what + " cannot be read: " + f);
        Apk a = new Apk();
        a.label = name(f);
        try (ZipFile z = new ZipFile(f)) {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (!a.entries.add(n)) throw bad(name(f) + " contains " + n + " twice");
            }
            ZipEntry m = z.getEntry("AndroidManifest.xml");
            if (m == null) throw bad(name(f) + " has no AndroidManifest.xml; it is not an APK");
            AndroidManifestBlock manifest;
            try (InputStream in = z.getInputStream(m)) {
                manifest = AndroidManifestBlock.load(in);
            } catch (IOException | RuntimeException e) {
                throw bad(name(f) + ": AndroidManifest.xml cannot be read (" + e + ")");
            }
            ResXmlElement root = manifest.getManifestElement();
            if (root == null) throw bad(name(f) + ": AndroidManifest.xml has no <manifest>");
            a.pkg = manifest.getPackageName();
            a.split = manifest.getSplit();
            a.versionCode = versionCode(root);
        } catch (PatchException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // ZipException for a truncated or otherwise damaged file
            throw bad(name(f) + " is damaged or not an APK (" + e.getMessage() + ")");
        }
        if (a.pkg == null) throw bad(name(f) + ": AndroidManifest.xml has no package name");
        return a;
    }

    /** PackageInfo.getLongVersionCode(): versionCodeMajor in the high 32 bits. */
    private static long versionCode(ResXmlElement manifest) {
        long low = intAttr(manifest, ATTR_VERSION_CODE) & 0xffffffffL;
        long high = intAttr(manifest, ATTR_VERSION_CODE_MAJOR) & 0xffffffffL;
        return (high << 32) | low;
    }

    private static int intAttr(ResXmlElement e, int id) {
        ResXmlAttribute a = e.searchAttributeByResourceId(id);
        return a == null ? 0 : a.getData();
    }

    /**
     * The APK's v2/v3 signature must verify, and its signer (or, after a key rotation, an
     * ancestor in its v3 lineage) must be the certificate the bundle names.
     */
    private static void verifySigner(PatchContext ctx, File f, String what, boolean isBase) throws PatchException {
        ApkVerifier.Result r;
        try {
            ApkVerifier.Builder b = new ApkVerifier.Builder(f);
            // splits declare no minSdk; they are only ever installed with the base (minSdk 26)
            if (!isBase) b.setMinCheckedPlatformVersion(26);
            r = b.build().verify();
        } catch (Exception e) {
            throw bad(what + " (" + name(f) + ") is damaged or not signed: " + e.getMessage());
        }
        if (!r.isVerified())
            throw bad(what + " (" + name(f) + ") is not the original Magister: its signature does not verify "
                    + summary(r.getAllErrors()));
        if (!(r.isVerifiedUsingV2Scheme() || r.isVerifiedUsingV3Scheme()))
            throw bad(what + " (" + name(f) + ") has no v2/v3 signature; not the original Magister");
        String want = ctx.bundle.sourceCertSha256;
        List<String> got = new ArrayList<>();
        for (X509Certificate c : r.getSignerCertificates()) got.add(sha256(c));
        if (got.contains(want)) return;
        SigningCertificateLineage lineage = r.getSigningCertificateLineage();
        if (lineage != null) {
            for (X509Certificate c : lineage.getCertificatesInLineage()) {
                if (sha256(c).equals(want)) {
                    ctx.log(what + ": signed with a rotated key whose lineage includes Magister's");
                    return;
                }
            }
        }
        throw bad(what + " (" + name(f) + ") is not the original Magister: signed by " + got
                + ", expected " + want);
    }

    private static String summary(List<?> errors) {
        StringBuilder b = new StringBuilder("(");
        for (int i = 0; i < errors.size() && i < 3; i++) b.append(i > 0 ? "; " : "").append(errors.get(i));
        return b.append(")").toString();
    }

    static String sha256(X509Certificate c) throws PatchException {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(c.getEncoded());
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format("%02x", x & 0xff));
            return b.toString();
        } catch (Exception e) {
            throw new PatchException(Reason.INTERNAL, "certificate digest: " + e, e);
        }
    }

    private static String name(File f) { return f.getName(); }

    private static PatchException bad(String msg) { return new PatchException(Reason.BAD_SOURCE, msg); }
}
