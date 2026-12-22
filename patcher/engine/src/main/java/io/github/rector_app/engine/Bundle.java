package io.github.rector_app.engine;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * A patch bundle (bundle.zip), built on the PC by tools/bundle.sh from our own code only.
 * Layout: see tools/bundle.sh. Held in memory (it is about 1 MB).
 */
public final class Bundle {
    /** Highest bundle format this engine understands. */
    public static final int FORMAT = 1;

    private final Map<String, byte[]> files;
    public final Map<String, Object> info;

    /** bundle number: major * 1000 + minor of the name people see (0.2 -> 2, 1.0 -> 1000) */
    public final int version;
    /** label of the patched app ("Rector") */
    public final String label;
    /** package name of the patched app */
    public final String newPackage;
    /** package name of the original app */
    public final String sourcePackage;
    /** versionCodes of the original this bundle was tested on */
    public final List<Long> testedVersions;
    /** SHA-256 (lower-case hex) of the original app's signing certificate */
    public final String sourceCertSha256;
    /** lowest patcher version (Patcher.VERSION) that may apply this bundle */
    public final int minPatcher;
    /** string in our resources/manifest fragment that stands for the new package name */
    public final String placeholder;

    /** The name people see for a bundle number: 2 -> "0.2", 1000 -> "1.0", 1013 -> "1.13". */
    /** The name people see for a bundle/patcher number: major * 1000000 + minor * 1000 + test gives
     *  "1.2" (public release) or "1.2.1" (test build). Numbers below 1000000 are from before that
     *  scheme: major * 1000 + minor (1.0 = 1000, 1.1 = 1001). */
    public static String name(int version) {
        if (version < 1_000_000) return (version / 1000) + "." + (version % 1000);
        int test = version % 1000;
        return (version / 1_000_000) + "." + (version / 1000 % 1000) + (test == 0 ? "" : "." + test);
    }

    private Bundle(Map<String, byte[]> files) throws PatchException {
        this.files = files;
        byte[] j = files.get("bundle.json");
        if (j == null) throw new PatchException(PatchException.Reason.BAD_BUNDLE, "bundle.json missing");
        try {
            info = Json.object(new String(j, StandardCharsets.UTF_8));
            int format = num(info.get("format"));
            if (format > FORMAT) throw new PatchException(PatchException.Reason.BAD_BUNDLE, "bundle format " + format + " > " + FORMAT);
            version = num(info.get("version"));
            label = (String) info.get("label");
            newPackage = (String) info.get("package");
            @SuppressWarnings("unchecked") Map<String, Object> src = (Map<String, Object>) info.get("source");
            sourcePackage = (String) src.get("package");
            List<Long> tv = new ArrayList<>();
            for (Object o : (List<?>) src.get("tested")) tv.add(((Number) o).longValue());
            testedVersions = Collections.unmodifiableList(tv);
            sourceCertSha256 = ((String) src.get("certSha256")).toLowerCase();
            minPatcher = num(info.get("minPatcher"));
            placeholder = (String) info.get("placeholder");
        } catch (PatchException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new PatchException(PatchException.Reason.BAD_BUNDLE, "bundle.json: " + e, e);
        }
        if (label == null || newPackage == null || sourcePackage == null || placeholder == null)
            throw new PatchException(PatchException.Reason.BAD_BUNDLE, "bundle.json incomplete");
    }

    private static int num(Object o) { return ((Number) o).intValue(); }

    public static Bundle open(File zip) throws IOException, PatchException {
        try (InputStream in = new java.io.FileInputStream(zip)) { return open(in); }
    }

    public static Bundle open(InputStream zip) throws IOException, PatchException {
        Map<String, byte[]> m = new HashMap<>();
        try (ZipInputStream z = new ZipInputStream(zip)) {
            ZipEntry e;
            byte[] buf = new byte[65536];
            while ((e = z.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String n = e.getName();
                if (n.startsWith("/") || n.contains("..")) throw new PatchException(PatchException.Reason.BAD_BUNDLE, "bad path " + n);
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                int r;
                while ((r = z.read(buf)) > 0) o.write(buf, 0, r);
                m.put(n, o.toByteArray());
            }
        }
        return new Bundle(m);
    }

    /** A file from the bundle, or null. */
    public byte[] file(String path) { return files.get(path); }

    /** A required file; a missing one means a damaged bundle. */
    public byte[] require(String path) throws PatchException {
        byte[] b = files.get(path);
        if (b == null) throw new PatchException(PatchException.Reason.BAD_BUNDLE, path + " missing from bundle");
        return b;
    }

    /** All paths under a prefix ("assets/mod/"), sorted. */
    public List<String> list(String prefix) {
        List<String> out = new ArrayList<>();
        for (String k : files.keySet()) if (k.startsWith(prefix)) out.add(k);
        Collections.sort(out);
        return out;
    }
}
