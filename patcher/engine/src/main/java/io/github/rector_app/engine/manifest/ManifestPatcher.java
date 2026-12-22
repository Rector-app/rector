package io.github.rector_app.engine.manifest;

import com.reandroid.archive.BlockInputSource;
import com.reandroid.archive.InputSource;
import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock;
import com.reandroid.arsc.chunk.xml.ResXmlAttribute;
import com.reandroid.arsc.chunk.xml.ResXmlElement;
import com.reandroid.arsc.model.ResourceEntry;
import com.reandroid.arsc.value.ValueType;
import io.github.rector_app.engine.PatchContext;
import io.github.rector_app.engine.PatchException;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * MANIFEST step: turns Magister's merged manifest into Rector's, in place on
 * {@code ctx.apk}:
 * <ol>
 *   <li>drop split leftovers (the merge step should have done it already),</li>
 *   <li>make relative class names absolute, because they resolve against the package name,</li>
 *   <li>rename the package and every value that embeds it (authorities, permissions, ...),</li>
 *   <li>drop {@code autoVerify} (the https app link can never verify for our signature),</li>
 *   <li>merge the bundle's manifest fragment ({@link FragmentMerger}),</li>
 *   <li>verify the result.</li>
 * </ol>
 * The step runs once per patch run, on a fresh merge. Applied to a manifest that is already
 * patched it throws INTERNAL before changing anything, rather than adding our components twice.
 */
public final class ManifestPatcher {
    private ManifestPatcher() { }

    // framework attribute ids (android.R.attr)
    static final int ATTR_LABEL = 0x01010001;
    static final int ATTR_NAME = 0x01010003;
    static final int ATTR_SHARED_USER_ID = 0x0101000b;
    static final int ATTR_AUTHORITIES = 0x01010018;
    static final int ATTR_CONFIG_CHANGES = 0x0101001f;
    static final int ATTR_VALUE = 0x01010024;
    static final int ATTR_AUTO_VERIFY = 0x010104ee;

    /** Attributes that hold a class name on any element (resolved with the package if relative). */
    private static final int[] CLASS_ATTRS = {
            0x01010004, // manageSpaceActivity
            0x01010202, // targetActivity
            0x0101027f, // backupAgent
            0x010103a7, // parentActivityName
            0x0101057a, // appComponentFactory
            0x0101059d, // zygotePreloadName
    };
    /** Elements whose android:name is a class name. */
    private static final String[] CLASS_NAMED = {
            "application", "activity", "activity-alias", "service", "receiver", "provider", "instrumentation"
    };
    static final String[] COMPONENTS = {"activity", "activity-alias", "service", "receiver", "provider"};

    // split leftovers: requiredSplitTypes/splitTypes also by their staged ids (0x01df...)
    private static final String[] SPLIT_ATTR_NAMES = {"split", "requiredSplitTypes", "splitTypes", "isSplitRequired"};
    private static final int[] SPLIT_ATTR_IDS = {0x0101064e, 0x0101064f, 0x01df0001, 0x01df0002, 0x01010591};
    private static final String[] SPLIT_META = {
            "com.android.vending.splits", "com.android.vending.splits.required",
            "com.android.stamp.source", "com.android.stamp.type", "com.android.vending.derived.apk.id"
    };

    /** meta-data with the bundle number; the patcher app reads it from the installed Rector. */
    static final String META_BUNDLE = "rector.bundle";

    public static void apply(PatchContext ctx) throws PatchException, IOException {
        String oldPkg = ctx.oldPackage(), newPkg = ctx.newPackage();
        AndroidManifestBlock doc = ctx.apk.getAndroidManifest();
        if (doc == null) throw changed("AndroidManifest.xml missing");
        if (doc.getElementsCount() != 1 || doc.getManifestElement() == null)
            throw changed("AndroidManifest.xml: expected one <manifest> root element");
        ResXmlElement manifest = doc.getManifestElement();
        ResXmlElement app = only(manifest, "application", "Magister's manifest");
        ResXmlAttribute pkgAttr = packageAttr(manifest);
        String pkg = pkgAttr.getValueAsString();
        if (newPkg.equals(pkg))
            throw new PatchException(PatchException.Reason.INTERNAL,
                    "manifest is already patched (package " + pkg + "); the manifest step runs once, on a fresh merge");
        if (!oldPkg.equals(pkg)) throw changed("manifest package is " + pkg + ", expected " + oldPkg);

        // read and check the fragment before changing anything
        FragmentMerger fragment = FragmentMerger.load(ctx);

        int splitLeft = removeSplitLeftovers(manifest, app);
        if (splitLeft > 0) ctx.log("manifest: removed " + splitLeft + " split attributes/meta-data the merge left");
        int expanded = expandClassNames(manifest, oldPkg);
        if (expanded > 0) ctx.log("manifest: " + expanded + " relative class names made absolute");
        int renamed = renamePackage(manifest, oldPkg, newPkg);
        pkgAttr.setValueAsString(newPkg);
        int autoVerify = removeAutoVerify(manifest);
        ctx.log("manifest: package " + oldPkg + " -> " + newPkg + ", " + renamed + " other values renamed, autoVerify removed from "
                + autoVerify + " intent-filter(s)");

        fragment.merge(manifest, app);
        ctx.checkCancelled();

        verify(ctx, manifest, app);
        // sorts attributes by resource id (the framework's attribute lookup relies on it) and
        // drops strings nothing uses any more
        doc.refreshFull();
    }

    // ---- steps ---------------------------------------------------------------------------

    private static int removeSplitLeftovers(ResXmlElement manifest, ResXmlElement app) {
        int n = 0;
        for (ResXmlAttribute a : attrs(manifest)) {
            if (isSplitAttr(a)) { manifest.removeAttribute(a); n++; }
        }
        for (ResXmlAttribute a : attrs(app)) {
            if (contains(SPLIT_ATTR_IDS, a.getNameId())) { app.removeAttribute(a); n++; }
        }
        for (ResXmlElement md : children(app, "meta-data")) {
            if (contains(SPLIT_META, stringAttr(md, ATTR_NAME))) { md.removeSelf(); n++; }
        }
        return n;
    }

    /** The framework resolves ".Foo" and "Foo" against the package; after the rename they must not. */
    private static int expandClassNames(ResXmlElement root, String oldPkg) {
        int n = 0;
        for (ResXmlElement el : tree(root)) {
            for (ResXmlAttribute a : attrs(el)) {
                if (!isClassName(el, a) || a.getValueType() != ValueType.STRING) continue;
                String v = a.getValueAsString();
                String full = v.startsWith(".") ? oldPkg + v : v.indexOf('.') < 0 && !v.isEmpty() ? oldPkg + "." + v : v;
                if (!full.equals(v)) { a.setValueAsString(full); n++; }
            }
        }
        return n;
    }

    /** Replaces the old package prefix in every string value except class names and the package itself. */
    private static int renamePackage(ResXmlElement root, String oldPkg, String newPkg) {
        int n = 0;
        for (ResXmlElement el : tree(root)) {
            for (ResXmlAttribute a : attrs(el)) {
                if (a.getValueType() != ValueType.STRING || isClassName(el, a)) continue;
                if (el == root && a.getNameId() == 0 && "package".equals(a.getName())) continue;
                String v = a.getValueAsString();
                String nv;
                if (a.getNameId() == ATTR_AUTHORITIES) {
                    String[] parts = v.split(";", -1);
                    for (int i = 0; i < parts.length; i++) parts[i] = rename(parts[i], oldPkg, newPkg);
                    nv = String.join(";", parts);
                } else {
                    nv = rename(v, oldPkg, newPkg);
                }
                if (!nv.equals(v)) { a.setValueAsString(nv); n++; }
            }
        }
        return n;
    }

    static String rename(String v, String oldPkg, String newPkg) {
        if (v.equals(oldPkg)) return newPkg;
        if (v.startsWith(oldPkg + ".")) return newPkg + v.substring(oldPkg.length());
        return v;
    }

    private static int removeAutoVerify(ResXmlElement root) {
        int n = 0;
        for (ResXmlElement el : tree(root)) {
            if (el.equalsName("intent-filter") && el.removeAttributesWithId(ATTR_AUTO_VERIFY)) n++;
        }
        return n;
    }

    // ---- verification --------------------------------------------------------------------

    private static void verify(PatchContext ctx, ResXmlElement manifest, ResXmlElement app) throws PatchException, IOException {
        String oldPkg = ctx.oldPackage(), newPkg = ctx.newPackage(), ph = ctx.bundle.placeholder;
        if (!newPkg.equals(packageAttr(manifest).getValueAsString())) throw internal("package was not set");
        Set<Integer> refs = new TreeSet<>();
        for (ResXmlElement el : tree(manifest)) {
            for (ResXmlAttribute a : attrs(el)) {
                ValueType t = a.getValueType();
                if (t == ValueType.STRING) {
                    String v = a.getValueAsString();
                    if (v.contains(ph)) throw internal(where(el, a) + " still holds the placeholder " + ph);
                    if (!isClassName(el, a)) {
                        for (String part : a.getNameId() == ATTR_AUTHORITIES ? v.split(";", -1) : new String[]{v}) {
                            if (isOld(part, oldPkg, newPkg)) throw internal(where(el, a) + " still holds the old package");
                        }
                    }
                } else if (isReference(t) && (a.getData() >>> 24) == 0x7f) {
                    refs.add(a.getData());
                }
                if ((el == manifest && isSplitAttr(a)) || (el == app && contains(SPLIT_ATTR_IDS, a.getNameId())))
                    throw internal(where(el, a) + ": split attribute left");
                if (el.equalsName("intent-filter") && a.getNameId() == ATTR_AUTO_VERIFY)
                    throw internal("autoVerify left on an intent-filter");
            }
            // these must be ours alone: the same name as installed Magister's makes the install fail
            // (<provider> also occurs in <queries>, where it names another app's provider)
            if (el.equalsName("provider") && el.getParentElement() == app) {
                String auth = stringAttr(el, ATTR_AUTHORITIES);
                if (auth == null) throw changed(where(el) + " has no plain-text android:authorities");
                for (String part : auth.split(";", -1)) {
                    if (!part.equals(newPkg) && !part.startsWith(newPkg + "."))
                        throw changed(where(el) + " has authority '" + part + "', which doesn't contain the package name;"
                                + " Rector could not be installed next to Magister");
                }
            }
            if (el.getParentElement() == manifest
                    && (el.equalsName("permission") || el.equalsName("permission-group") || el.equalsName("permission-tree"))) {
                String name = stringAttr(el, ATTR_NAME);
                if (name == null || !name.startsWith(newPkg + "."))
                    throw changed("<" + el.getName() + " " + name + "> doesn't contain the package name;"
                            + " Rector could not be installed next to Magister");
            }
        }
        ResXmlAttribute shared = manifest.searchAttributeByResourceId(ATTR_SHARED_USER_ID);
        if (shared != null) throw changed("the manifest has android:sharedUserId; Rector can't share Magister's user id");
        for (ResXmlElement md : children(app, "meta-data")) {
            if (contains(SPLIT_META, stringAttr(md, ATTR_NAME))) throw internal("split meta-data left: " + stringAttr(md, ATTR_NAME));
        }

        checkReferences(ctx, refs);

        // the bundle's own consistency: the patcher app shows bundle.json, Android shows the manifest
        ResXmlAttribute label = app.searchAttributeByResourceId(ATTR_LABEL);
        if (label != null && label.getValueType() == ValueType.STRING && !ctx.bundle.label.equals(label.getValueAsString()))
            throw badBundle("app label is '" + label.getValueAsString() + "', bundle.json says '" + ctx.bundle.label + "'");
        List<ResXmlElement> nums = named(app, "meta-data", META_BUNDLE);
        if (nums.size() != 1) throw badBundle("expected one <meta-data " + META_BUNDLE + ">, found " + nums.size());
        ResXmlAttribute num = nums.get(0).searchAttributeByResourceId(ATTR_VALUE);
        if (num == null || (num.getValueType() != ValueType.DEC && num.getValueType() != ValueType.HEX)
                || num.getData() != ctx.bundle.version)
            throw badBundle("<meta-data " + META_BUNDLE + "> must be the integer " + ctx.bundle.version + " (bundle.json version)");

        // a launcher activity with its own label would show that instead of ours
        for (ResXmlElement el : tree(app)) {
            if ((el.equalsName("activity") || el.equalsName("activity-alias")) && isLauncher(el)
                    && el.searchAttributeByResourceId(ATTR_LABEL) != null)
                ctx.log("manifest: warning: launcher " + where(el) + " has its own label");
        }
    }

    /** Every 0x7f reference must exist in the patched app's resource table, or Android silently ignores it. */
    private static void checkReferences(PatchContext ctx, Set<Integer> refs) throws PatchException, IOException {
        if (refs.isEmpty()) return;
        TableBlock table = table(ctx);
        PackageBlock pkg = table.pickOne(0x7f);
        if (pkg == null) throw changed("resources.arsc has no package 0x7f");
        List<String> missing = new ArrayList<>();
        for (int id : refs) {
            ResourceEntry e = pkg.getResource(id);
            if (e == null || !e.isDefined()) missing.add(String.format("0x%08x", id));
        }
        if (!missing.isEmpty())
            throw internal("manifest refers to resources that are not in resources.arsc: " + missing);
    }

    /** The resource table as it is now: the loaded one, or a fresh read if a step replaced the entry. */
    private static TableBlock table(PatchContext ctx) throws PatchException, IOException {
        InputSource s = ctx.apk.getZipEntryMap().getInputSource(TableBlock.FILE_NAME);
        if (s == null) throw changed("resources.arsc missing");
        if (s instanceof BlockInputSource) return ctx.apk.getTableBlock();
        try (InputStream in = s.openStream()) {
            return TableBlock.load(in);
        }
    }

    private static boolean isLauncher(ResXmlElement activity) {
        for (ResXmlElement f : children(activity, "intent-filter")) {
            for (ResXmlElement c : children(f, "category")) {
                if ("android.intent.category.LAUNCHER".equals(stringAttr(c, ATTR_NAME))) return true;
            }
        }
        return false;
    }

    /** Still the old package (and not the new one, in case the new name extends the old). */
    private static boolean isOld(String v, String oldPkg, String newPkg) {
        boolean old = v.equals(oldPkg) || v.startsWith(oldPkg + ".");
        boolean nu = v.equals(newPkg) || v.startsWith(newPkg + ".");
        return old && !nu;
    }

    // ---- helpers (shared with FragmentMerger) --------------------------------------------

    static boolean isClassName(ResXmlElement el, ResXmlAttribute a) {
        int id = a.getNameId();
        if (id == ATTR_NAME) return contains(CLASS_NAMED, el.getName());
        return contains(CLASS_ATTRS, id);
    }

    private static boolean isSplitAttr(ResXmlAttribute a) {
        return contains(SPLIT_ATTR_IDS, a.getNameId()) || contains(SPLIT_ATTR_NAMES, a.getName());
    }

    static boolean isReference(ValueType t) {
        return t == ValueType.REFERENCE || t == ValueType.ATTRIBUTE
                || t == ValueType.DYNAMIC_REFERENCE || t == ValueType.DYNAMIC_ATTRIBUTE;
    }

    private static ResXmlAttribute packageAttr(ResXmlElement manifest) throws PatchException {
        ResXmlAttribute a = manifest.searchAttributeByName("package");
        if (a == null || a.getNameId() != 0 || a.getValueType() != ValueType.STRING)
            throw changed("<manifest> has no plain-text package attribute");
        return a;
    }

    /** The single child with this tag. */
    static ResXmlElement only(ResXmlElement parent, String tag, String what) throws PatchException {
        List<ResXmlElement> l = children(parent, tag);
        if (l.size() != 1) throw changed(what + ": expected one <" + tag + ">, found " + l.size());
        return l.get(0);
    }

    /** The element and all its descendant elements, in document order (a snapshot). */
    static List<ResXmlElement> tree(ResXmlElement root) {
        List<ResXmlElement> out = new ArrayList<>();
        addTree(root, out);
        return out;
    }

    private static void addTree(ResXmlElement el, List<ResXmlElement> out) {
        out.add(el);
        Iterator<ResXmlElement> it = el.getElements();
        while (it.hasNext()) addTree(it.next(), out);
    }

    /** Direct child elements with this tag (null: all), as a snapshot. */
    static List<ResXmlElement> children(ResXmlElement parent, String tag) {
        List<ResXmlElement> out = new ArrayList<>();
        Iterator<ResXmlElement> it = tag == null ? parent.getElements() : parent.getElements(tag);
        while (it.hasNext()) out.add(it.next());
        return out;
    }

    /** Direct children with this tag and android:name. */
    static List<ResXmlElement> named(ResXmlElement parent, String tag, String name) {
        List<ResXmlElement> out = new ArrayList<>();
        for (ResXmlElement el : children(parent, tag)) if (name.equals(stringAttr(el, ATTR_NAME))) out.add(el);
        return out;
    }

    static List<ResXmlAttribute> attrs(ResXmlElement el) {
        List<ResXmlAttribute> out = new ArrayList<>();
        Iterator<ResXmlAttribute> it = el.getAttributes();
        while (it.hasNext()) out.add(it.next());
        return out;
    }

    /** A framework attribute's value if it is a plain string, else null. */
    static String stringAttr(ResXmlElement el, int id) {
        ResXmlAttribute a = el.searchAttributeByResourceId(id);
        return a != null && a.getValueType() == ValueType.STRING ? a.getValueAsString() : null;
    }

    static String where(ResXmlElement el) {
        String name = stringAttr(el, ATTR_NAME);
        return "<" + el.getName() + (name != null ? " " + name : "") + ">";
    }

    private static String where(ResXmlElement el, ResXmlAttribute a) {
        return where(el) + " " + a.getName();
    }

    static boolean contains(String[] a, String s) {
        if (s == null) return false;
        for (String x : a) if (x.equals(s)) return true;
        return false;
    }

    static boolean contains(int[] a, int v) {
        for (int x : a) if (x == v) return true;
        return false;
    }

    static PatchException changed(String msg) {
        return new PatchException(PatchException.Reason.SOURCE_CHANGED, msg);
    }

    static PatchException badBundle(String msg) {
        return new PatchException(PatchException.Reason.BAD_BUNDLE, "manifest fragment: " + msg);
    }

    static PatchException internal(String msg) {
        return new PatchException(PatchException.Reason.INTERNAL, "manifest: " + msg);
    }
}
