package io.github.rector_app.engine;

import com.reandroid.apk.ApkModule;
import com.reandroid.archive.ByteInputSource;
import com.reandroid.archive.FileInputSource;
import com.reandroid.archive.InputSource;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Shared state of one patch run, handed to every step in turn. */
public final class PatchContext {
    public final Source source;
    public final Bundle bundle;
    public final Art art;
    public final Progress progress;
    /** Scratch directory for big intermediate files; deleted by the caller afterwards. */
    public final File workDir;

    /** The merged APK (base + splits) being patched. Set by the merge step. */
    public ApkModule apk;

    /**
     * Resource ID map from our compiled resources (bundle's rector-res.apk, package 0x7f as aapt2
     * assigned it) to the IDs they got in the patched app. Filled by the resources step, used by the
     * manifest step for the manifest fragment's references.
     */
    public final Map<Integer, Integer> resIdMap = new HashMap<>();

    public PatchContext(Source source, Bundle bundle, Art art, Progress progress, File workDir) {
        this.source = source;
        this.bundle = bundle;
        this.art = art;
        this.progress = progress;
        this.workDir = workDir;
    }

    public String oldPackage() { return bundle.sourcePackage; }
    public String newPackage() { return bundle.newPackage; }

    /** Detail line for the log. */
    public void log(String msg) { progress.detail(msg); }

    public void checkCancelled() throws PatchException.Cancelled { PatchException.check(progress); }

    // ---- entries of the APK -------------------------------------------------------------

    public boolean has(String path) { return apk.getZipEntryMap().contains(path); }

    /** Paths of all entries, in APK order. */
    public List<String> paths() {
        List<String> out = new ArrayList<>();
        for (InputSource s : apk.getZipEntryMap().listInputSources()) out.add(s.getAlias());
        return out;
    }

    /** Reads an entry fully. Fine for anything up to a few tens of MB (dex, assembly store). */
    public byte[] read(String path) throws IOException {
        InputSource s = apk.getZipEntryMap().getInputSource(path);
        if (s == null) return null;
        try (InputStream in = s.openStream()) {
            ByteArrayOutputStream o = new ByteArrayOutputStream((int) Math.max(1024, Math.min(s.getLength(), Integer.MAX_VALUE - 8)));
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) > 0) o.write(buf, 0, r);
            return o.toByteArray();
        }
    }

    /** Adds or replaces an entry from memory. {@code stored}: keep it uncompressed (.so, resources.arsc). */
    public void put(String path, byte[] data, boolean stored) {
        ByteInputSource s = new ByteInputSource(data, path);
        s.setUncompressed(stored);
        replace(path, s);
    }

    /** Adds or replaces an entry from a file in {@link #workDir} (for big data). */
    public void put(String path, File file, boolean stored) {
        FileInputSource s = new FileInputSource(file, path);
        s.setUncompressed(stored);
        replace(path, s);
    }

    private void replace(String path, InputSource s) {
        InputSource old = apk.getZipEntryMap().getInputSource(path);
        if (old != null) {
            s.setSort(old.getSort());
            apk.getZipEntryMap().remove(path);
        }
        apk.getZipEntryMap().add(s);
    }

    public void remove(String path) { apk.getZipEntryMap().remove(path); }
}
