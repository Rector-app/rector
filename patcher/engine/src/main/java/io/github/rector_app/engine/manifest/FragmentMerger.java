package io.github.rector_app.engine.manifest;

import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedClassDef;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock;
import com.reandroid.arsc.chunk.xml.ResXmlAttribute;
import com.reandroid.arsc.chunk.xml.ResXmlElement;
import com.reandroid.arsc.model.ResourceEntry;
import com.reandroid.arsc.value.ValueType;
import io.github.rector_app.engine.PatchContext;
import io.github.rector_app.engine.PatchException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static io.github.rector_app.engine.manifest.ManifestPatcher.*;

/**
 * Merges the bundle's manifest fragment (the AndroidManifest.xml of rector-res.apk, source in
 * patcher/bundle-src/AndroidManifest.xml) into Magister's manifest:
 * <ul>
 *   <li>attributes of the fragment's {@code <application>} are set on Magister's;</li>
 *   <li>a child with the same tag and android:name as one of Magister's is merged into it:
 *       android:configChanges is OR-ed, other attributes are set, and its children are merged the
 *       same way (a child without a match is appended);</li>
 *   <li>any other child is appended with everything in it. Children of the fragment's
 *       {@code <manifest>} other than {@code <application>} and {@code <uses-sdk>} (which only
 *       repeats aapt2's flags) are handled alike and go before {@code <application>}.</li>
 * </ul>
 * An added activity-alias that is a launcher entry takes the place of the launcher entry of its target.
 * A component (activity, service, ...) is only added if its class is one of ours (in mod.dex).
 * Any other component in the fragment is meant to change one of Magister's, so if Magister no
 * longer has it, that is SOURCE_CHANGED rather than a declaration of a class that doesn't exist.
 * <p>
 * Attributes are copied with their resource id and value type. References to our resources
 * (0x7f) are remapped through {@code ctx.resIdMap}; the placeholder in strings becomes the new
 * package name. The whole fragment is checked in {@link #load} before anything is changed.
 */
final class FragmentMerger {
    private final PatchContext ctx;
    private final ResXmlElement fragManifest, fragApp;
    /** Classes defined in mod.dex, as "nl.magistermod.Prewarm". */
    private final Set<String> ourClasses;
    private ResXmlElement targetManifest, targetApp;
    private int attrsSet, merged, added;

    private FragmentMerger(PatchContext ctx, ResXmlElement fragManifest, ResXmlElement fragApp, Set<String> ourClasses) {
        this.ctx = ctx;
        this.fragManifest = fragManifest;
        this.fragApp = fragApp;
        this.ourClasses = ourClasses;
    }

    /** Reads the fragment from the bundle and checks all of it. */
    static FragmentMerger load(PatchContext ctx) throws PatchException, IOException {
        byte[] xml = null, arsc = null;
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(ctx.bundle.require("rector-res.apk")))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                if (e.getName().equals("AndroidManifest.xml")) xml = readAll(z);
                else if (e.getName().equals("resources.arsc")) arsc = readAll(z);
            }
        } catch (IOException e) {
            throw badBundle("rector-res.apk unreadable: " + e);
        }
        if (xml == null) throw badBundle("rector-res.apk has no AndroidManifest.xml");
        if (arsc == null) throw badBundle("rector-res.apk has no resources.arsc");
        AndroidManifestBlock frag;
        TableBlock table;
        try {
            frag = AndroidManifestBlock.load(new ByteArrayInputStream(xml));
            table = TableBlock.load(new ByteArrayInputStream(arsc));
        } catch (IOException | RuntimeException e) {
            throw badBundle("rector-res.apk: " + e);
        }
        ResXmlElement manifest = frag.getManifestElement();
        if (frag.getElementsCount() != 1 || manifest == null) throw badBundle("expected one <manifest> root element");
        List<ResXmlElement> apps = children(manifest, "application");
        if (apps.size() != 1) throw badBundle("expected one <application>, found " + apps.size());

        FragmentMerger m = new FragmentMerger(ctx, manifest, apps.get(0), dexClasses(ctx.bundle.require("mod.dex")));
        m.check(table.pickOne(0x7f));
        return m;
    }

    private void check(PackageBlock ourTable) throws PatchException {
        if (ourTable == null) throw badBundle("rector-res.apk has no package 0x7f");
        for (ResXmlElement top : children(fragManifest, null)) {
            if (top.equalsName("uses-sdk")) continue;
            for (ResXmlElement el : tree(top)) {
                String tag = el.getName();
                if (tag == null || tag.isEmpty()) throw badBundle("element without a name");
                for (ResXmlAttribute a : attrs(el)) checkAttr(el, a, ourTable);
            }
        }
        for (ResXmlElement c : children(fragApp, null)) {
            if (contains(COMPONENTS, c.getName()) && stringAttr(c, ATTR_NAME) == null)
                throw badBundle("<" + c.getName() + "> without android:name");
        }
    }

    private void checkAttr(ResXmlElement el, ResXmlAttribute a, PackageBlock ourTable) throws PatchException {
        int id = a.getNameId();
        String what = where(el) + " " + a.getName();
        // only framework attributes mean something in a manifest; anything else is a mistake
        if ((id >>> 24) != 0x01) throw badBundle(what + " is not an android: attribute (id " + hex(id) + ")");
        ValueType t = a.getValueType();
        if (t == null) throw badBundle(what + " has an unknown value type");
        if (t == ValueType.STRING) {
            String v = a.getValueAsString();
            if (v == null) throw badBundle(what + " has a broken string");
            if (isClassName(el, a) && (v.startsWith(".") || v.indexOf('.') < 0))
                throw badBundle(what + " must be a full class name, not '" + v + "'");
        } else if (isReference(t) && a.getData() != 0) {
            int ref = a.getData(), pkg = ref >>> 24;
            if (pkg == 0x7f) {
                ResourceEntry e = ourTable.getResource(ref);
                if (e == null || !e.isDeclared()) throw badBundle(what + " refers to " + hex(ref) + ", which rector-res.apk doesn't have");
                if (!ctx.resIdMap.containsKey(ref))
                    throw internal(what + " refers to " + e.getType() + "/" + e.getName() + " (" + hex(ref)
                            + "), which the resources step did not add");
            } else if (pkg != 0x01) {
                throw badBundle(what + " refers to " + hex(ref) + " (neither android nor ours)");
            }
        }
        if (id == ATTR_CONFIG_CHANGES && t != ValueType.DEC && t != ValueType.HEX)
            throw badBundle(what + " must be flags");
    }

    void merge(ResXmlElement manifest, ResXmlElement app) throws PatchException {
        targetManifest = manifest;
        targetApp = app;
        for (ResXmlAttribute a : attrs(fragApp)) {
            set(app, a);
            attrsSet++;
        }
        for (ResXmlElement c : children(fragApp, null)) mergeChild(app, c, true);
        for (ResXmlElement c : children(fragManifest, null)) {
            if (c == fragApp || c.equalsName("uses-sdk")) continue;
            mergeChild(manifest, c, false);
        }
        ctx.log("manifest fragment: " + attrsSet + " <application> attributes set, " + merged + " elements merged, "
                + added + " added");
    }

    /** @param topLevel a direct child of the fragment's {@code <application>} */
    private void mergeChild(ResXmlElement target, ResXmlElement f, boolean topLevel) throws PatchException {
        String tag = f.getName();
        String name = stringAttr(f, ATTR_NAME);
        if (name != null) {
            name = name.replace(ctx.bundle.placeholder, ctx.newPackage());
            List<ResXmlElement> same = named(target, tag, name);
            if (same.size() > 1) throw changed(where(target) + " has " + same.size() + " <" + tag + " " + name + ">");
            if (same.size() == 1) {
                mergeInto(same.get(0), f);
                merged++;
                return;
            }
            if (topLevel && "activity-alias".equals(tag)) alias(f, name);
            else if (topLevel && contains(COMPONENTS, tag) && !ourClasses.contains(name))
                throw changed("Magister's manifest has no <" + tag + " " + name + "> for Rector to change");
        }
        // keep Magister's <application> last among the <manifest> children
        int at = target == targetManifest ? targetManifest.indexOf(targetApp) : -1;
        copyInto(target, f, at);
        added++;
    }

    /**
     * An alias has no class of its own; the activity it opens must be there. When it is a launcher entry, it
     * replaces the one of that activity (else the app would be in the list of apps twice).
     */
    private void alias(ResXmlElement f, String name) throws PatchException {
        String to = stringAttr(f, ATTR_TARGET_ACTIVITY);
        if (to == null) throw badBundle("<activity-alias " + name + "> without android:targetActivity");
        List<ResXmlElement> targets = named(targetApp, "activity", to);
        if (targets.size() != 1) throw changed("Magister's manifest has no <activity " + to + "> for " + name);
        if (!hasLauncher(f)) return;
        for (ResXmlElement filter : children(targets.get(0), "intent-filter")) {
            if (!named(filter, "category", LAUNCHER).isEmpty()) {
                filter.removeSelf();
                ctx.log("manifest: launcher entry of " + to + " replaced by aliases");
            }
        }
    }

    private static boolean hasLauncher(ResXmlElement component) {
        for (ResXmlElement filter : children(component, "intent-filter")) if (!named(filter, "category", LAUNCHER).isEmpty()) return true;
        return false;
    }

    private static final String LAUNCHER = "android.intent.category.LAUNCHER";
    private static final int ATTR_TARGET_ACTIVITY = 0x01010202;

    private void mergeInto(ResXmlElement target, ResXmlElement f) throws PatchException {
        for (ResXmlAttribute a : attrs(f)) set(target, a);
        for (ResXmlElement c : children(f, null)) mergeChild(target, c, false);
    }

    private void copyInto(ResXmlElement parent, ResXmlElement f, int at) throws PatchException {
        ResXmlElement el = at >= 0 ? parent.newElementAt(at, f.getName()) : parent.newElement(f.getName());
        for (ResXmlAttribute a : attrs(f)) set(el, a);
        for (ResXmlElement c : children(f, null)) copyInto(el, c, -1);
    }

    /** Sets one of the fragment's attributes on a target element: same id, same value type. */
    private void set(ResXmlElement target, ResXmlAttribute a) throws PatchException {
        int id = a.getNameId();
        ValueType t = a.getValueType();
        ResXmlAttribute ta = target.searchAttributeByResourceId(id);
        if (id == ATTR_CONFIG_CHANGES && ta != null) {
            if (ta.getValueType() != ValueType.DEC && ta.getValueType() != ValueType.HEX)
                throw changed(where(target) + " android:configChanges is not a number");
            ta.setData(ta.getData() | a.getData());
            return;
        }
        if (ta == null) ta = target.getOrCreateAndroidAttribute(a.getName(), id);
        if (t == ValueType.STRING) {
            ta.setValueAsString(a.getValueAsString().replace(ctx.bundle.placeholder, ctx.newPackage()));
        } else {
            int d = a.getData();
            if (isReference(t) && (d >>> 24) == 0x7f) d = ctx.resIdMap.get(d);
            // type first: it unlinks a string the attribute may have held
            ta.setValueType(t);
            ta.setData(d);
        }
    }

    private static Set<String> dexClasses(byte[] dex) throws PatchException {
        Set<String> out = new HashSet<>();
        try {
            for (DexBackedClassDef c : new DexBackedDexFile(Opcodes.getDefault(), dex).getClasses()) {
                String t = c.getType(); // "Lnl/magistermod/Prewarm;"
                out.add(t.substring(1, t.length() - 1).replace('/', '.'));
            }
        } catch (RuntimeException e) {
            throw new PatchException(PatchException.Reason.BAD_BUNDLE, "mod.dex unreadable: " + e, e);
        }
        return out;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int r;
        while ((r = in.read(buf)) > 0) o.write(buf, 0, r);
        return o.toByteArray();
    }

    private static String hex(int v) {
        return String.format("0x%08x", v);
    }
}
