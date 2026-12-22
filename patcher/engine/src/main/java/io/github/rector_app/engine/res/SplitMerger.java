package io.github.rector_app.engine.res;

import com.reandroid.apk.ApkBundle;
import com.reandroid.apk.ApkModule;
import com.reandroid.archive.InputSource;
import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.TypeBlock;
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock;
import com.reandroid.arsc.chunk.xml.ResXmlAttribute;
import com.reandroid.arsc.chunk.xml.ResXmlElement;
import com.reandroid.arsc.container.SpecTypePair;
import com.reandroid.arsc.value.Entry;
import io.github.rector_app.engine.PatchContext;
import io.github.rector_app.engine.PatchException;
import io.github.rector_app.engine.PatchException.Reason;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Step MERGE: base.apk + its config splits (language, density, ABI) become one APK, as apktool
 * and APKEditor do: one resources.arsc with every split's entries
 * under their original IDs (Magister's compiled code holds those numbers), the native
 * libraries next to the base's files, and a manifest without the split requirements.
 */
public final class SplitMerger {
    private SplitMerger() { }

    /** Manifest attributes that tie the APK to its splits (on manifest and application). */
    private static final Set<Integer> SPLIT_ATTR_IDS = new HashSet<>(Arrays.asList(
            0x0101064e /* requiredSplitTypes */, 0x0101064f /* splitTypes */,
            0x01010591 /* isSplitRequired */, 0x0101055b /* isFeatureSplit */, 0x0101054b /* isolatedSplits */));
    private static final Set<String> SPLIT_ATTR_NAMES = new HashSet<>(Arrays.asList(
            "split", "requiredSplitTypes", "splitTypes", "isSplitRequired", "isFeatureSplit", "isolatedSplits"));
    /** Application meta-data that Play adds for split installs and source stamps. */
    static final Set<String> SPLIT_META = new HashSet<>(Arrays.asList(
            "com.android.vending.splits", "com.android.vending.splits.required",
            "com.android.stamp.source", "com.android.stamp.type", "com.android.vending.derived.apk.id"));

    private static final int ATTR_NAME = 0x01010003;

    public static ApkModule merge(PatchContext ctx) throws PatchException, IOException {
        ApkBundle bundle = new ApkBundle();
        try {
            ApkModule merged = merge(ctx, bundle);
            // the merged APK reads its entries from the input files: keep them open until the
            // patch is done (Patcher closes ctx.apk, which closes them)
            merged.setCloseable(bundle);
            return merged;
        } catch (PatchException | IOException | RuntimeException | Error e) {
            try { bundle.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    private static ApkModule merge(PatchContext ctx, ApkBundle bundle) throws PatchException, IOException {
        ApkModule base = ApkModule.loadApkFile(ctx.source.base, "base");
        bundle.addModule(base);
        List<ApkModule> splits = new ArrayList<>();
        for (int i = 0; i < ctx.source.splits.size(); i++) {
            ApkModule m = ApkModule.loadApkFile(ctx.source.splits.get(i), "split" + i);
            bundle.addModule(m);
            splits.add(m);
        }
        // ARSCLib picks the base by "not a split and has a launcher activity"
        if (bundle.getBaseModule() != base)
            throw new PatchException(Reason.SOURCE_CHANGED, "base.apk has no launcher activity");

        // what the result must contain, taken from the inputs before merging
        AndroidManifestBlock baseManifest = base.getAndroidManifest();
        String pkg = baseManifest.getPackageName();
        Integer versionCode = baseManifest.getVersionCode();
        int removable = countSplitElements(baseManifest.getManifestElement());
        int elementsBefore = countElements(baseManifest.getManifestElement());
        List<String> dexBefore = new ArrayList<>();
        for (InputSource s : base.listDexFiles()) dexBefore.add(s.getAlias());
        Map<String, String> files = new LinkedHashMap<>();   // path -> APK it comes from
        for (ApkModule m : bundle.getApkModuleList())
            for (InputSource s : m.getZipEntryMap().listInputSources())
                if (!isSignatureFile(s.getAlias()) && !isDexOrTable(s.getAlias()))
                    files.putIfAbsent(s.getAlias(), m.getModuleName());

        // Keep @xml/splits0 and its ID: ARSCLib's default clean-up would delete it and trim the ID
        // (DESIGN: leaving it is fine). We remove the split attributes and meta-data ourselves.
        bundle.getManifestMerger().setSplitSanitizer(null);
        ctx.checkCancelled();
        ApkModule merged = bundle.mergeModules(false);
        ctx.checkCancelled();

        AndroidManifestBlock manifest = merged.getAndroidManifest();
        int removed = removeSplitInfo(manifest.getManifestElement());
        manifest.refresh();
        merged.setExtractNativeLibs(manifest.isExtractNativeLibs());

        // signature and source stamp files of the inputs would be stale; apktool drops them too
        int dropped = 0;
        for (InputSource s : merged.getZipEntryMap().toArray()) {
            String p = s.getAlias();
            if (isSignatureFile(p)) {
                merged.getZipEntryMap().remove(p);
                merged.getUncompressedFiles().removePath(p);
                dropped++;
            }
        }

        // native libraries: stored (extractNativeLibs=false maps them straight from the APK)
        int libs = 0;
        for (InputSource s : merged.listNativeLibraryFiles()) {
            s.setUncompressed(true);
            merged.getUncompressedFiles().addPath(s.getAlias());
            libs++;
        }

        // ---- verify the result -----------------------------------------------------------
        if (!pkg.equals(manifest.getPackageName()) || !java.util.Objects.equals(versionCode, manifest.getVersionCode()))
            throw new PatchException(Reason.INTERNAL, "merge changed the package or versionCode");
        if (manifest.getMainActivity() == null)
            throw new PatchException(Reason.INTERNAL, "merge lost the launcher activity");
        if (countSplitElements(manifest.getManifestElement()) != 0 || hasSplitAttributes(manifest.getManifestElement()))
            throw new PatchException(Reason.INTERNAL, "split attributes or meta-data left in the manifest");
        int elementsAfter = countElements(manifest.getManifestElement());
        if (removed != removable || elementsAfter != elementsBefore - removable)
            throw new PatchException(Reason.INTERNAL, "manifest merge: " + elementsBefore + " elements before, "
                    + elementsAfter + " after, " + removed + " removed (expected " + removable + ")");
        List<String> dexAfter = new ArrayList<>();
        for (InputSource s : merged.listDexFiles()) dexAfter.add(s.getAlias());
        if (!dexAfter.equals(dexBefore))
            throw new PatchException(Reason.INTERNAL, "dex files renamed by the merge: " + dexBefore + " -> " + dexAfter);
        for (Map.Entry<String, String> f : files.entrySet())
            if (!merged.getZipEntryMap().contains(f.getKey()))
                throw new PatchException(Reason.INTERNAL, "merge lost " + f.getKey() + " of " + f.getValue());
        TableBlock table = merged.getTableBlock();
        int entries = 0;
        for (ApkModule m : bundle.getApkModuleList()) {
            ctx.checkCancelled();
            if (m.hasTableBlock()) entries += checkEntriesKept(m.getTableBlock(), table, m.getModuleName());
        }
        // the inputs' tables are no longer needed; the merged one is a copy
        for (ApkModule m : bundle.getApkModuleList()) if (m.getLoadedTableBlock() != null) m.setTableBlock(null);

        ctx.log("merged base + " + splits.size() + " splits: " + entries + " resource entries kept, "
                + libs + " native libraries (stored), " + removed + " split meta-data removed, "
                + dropped + " signature/stamp files dropped; extractNativeLibs=" + manifest.isExtractNativeLibs());
        return merged;
    }

    /** Every non-null entry of an input table must be in the merged table: same ID, config and name. */
    private static int checkEntriesKept(TableBlock from, TableBlock merged, String module) throws PatchException {
        int n = 0;
        for (PackageBlock p : from.listPackages()) {
            PackageBlock mp = merged.pickOne(p.getId());
            if (mp == null)
                throw new PatchException(Reason.INTERNAL, "merge lost resource package 0x" + Integer.toHexString(p.getId()));
            for (SpecTypePair stp : p.listSpecTypePairs()) {
                SpecTypePair mstp = mp.getSpecTypePair(stp.getTypeId());
                Iterator<TypeBlock> types = stp.getTypeBlocks();
                while (types.hasNext()) {
                    TypeBlock tb = types.next();
                    for (Entry e : tb) {
                        if (e == null || e.isNull()) continue;
                        Entry me = mstp == null ? null : mstp.getEntry(tb.getResConfig(), e.getId());
                        if (me == null || me.isNull() || !e.getName().equals(me.getName())
                                || me.getValueType() != e.getValueType())
                            throw new PatchException(Reason.INTERNAL, "merge lost " + module + "'s " + e);
                        n++;
                    }
                }
            }
        }
        return n;
    }

    /** Removes the split attributes and Play's split/stamp meta-data. Returns the elements removed. */
    private static int removeSplitInfo(ResXmlElement root) {
        int removed = 0;
        removeSplitAttributes(root);
        Iterator<ResXmlElement> it = root.getElements();
        List<ResXmlElement> drop = new ArrayList<>();
        while (it.hasNext()) {
            ResXmlElement e = it.next();
            if ("uses-split".equals(e.getName())) drop.add(e);
            if ("application".equals(e.getName())) {
                removeSplitAttributes(e);
                Iterator<ResXmlElement> ai = e.getElements();
                while (ai.hasNext()) {
                    ResXmlElement c = ai.next();
                    if (isSplitMeta(c)) drop.add(c);
                }
            }
        }
        for (ResXmlElement e : drop) {
            e.removeSelf();
            removed++;
        }
        return removed;
    }

    private static void removeSplitAttributes(ResXmlElement e) {
        e.removeAttributeIf(SplitMerger::isSplitAttribute);
    }

    private static boolean isSplitAttribute(ResXmlAttribute a) {
        return SPLIT_ATTR_IDS.contains(a.getNameId()) || (a.getNameId() == 0 && SPLIT_ATTR_NAMES.contains(a.getName()));
    }

    private static boolean hasSplitAttributes(ResXmlElement root) {
        if (root.getAttributes(SplitMerger::isSplitAttribute).hasNext()) return true;
        ResXmlElement app = root.getElement("application");
        return app != null && app.getAttributes(SplitMerger::isSplitAttribute).hasNext();
    }

    private static boolean isSplitMeta(ResXmlElement e) {
        if (!"meta-data".equals(e.getName())) return false;
        ResXmlAttribute n = e.searchAttributeByResourceId(ATTR_NAME);
        return n != null && SPLIT_META.contains(n.getValueAsString());
    }

    /** uses-split elements and split meta-data of the application. */
    private static int countSplitElements(ResXmlElement root) {
        int n = 0;
        Iterator<ResXmlElement> it = root.getElements();
        while (it.hasNext()) {
            ResXmlElement e = it.next();
            if ("uses-split".equals(e.getName())) n++;
            if ("application".equals(e.getName())) {
                Iterator<ResXmlElement> ai = e.getElements();
                while (ai.hasNext()) if (isSplitMeta(ai.next())) n++;
            }
        }
        return n;
    }

    private static int countElements(ResXmlElement e) {
        int n = 1;
        Iterator<ResXmlElement> it = e.getElements();
        while (it.hasNext()) n += countElements(it.next());
        return n;
    }

    /** v1 signature files (META-INF/*.SF, .RSA, ..., MANIFEST.MF) and the source stamp. */
    static boolean isSignatureFile(String path) {
        if (path.equals("stamp-cert-sha256")) return true;
        if (!path.startsWith("META-INF/") || path.indexOf('/', 9) >= 0) return false;
        String n = path.substring(9).toUpperCase(java.util.Locale.ROOT);
        return n.equals("MANIFEST.MF") || n.endsWith(".SF") || n.endsWith(".RSA") || n.endsWith(".DSA")
                || n.endsWith(".EC") || n.startsWith("SIG-");
    }

    private static boolean isDexOrTable(String path) {
        return path.equals("resources.arsc") || path.equals("AndroidManifest.xml")
                || (path.startsWith("classes") && path.endsWith(".dex") && path.indexOf('/') < 0);
    }
}
