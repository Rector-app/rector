package io.github.rector_app.engine.res;

import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.xml.ResXmlAttribute;
import com.reandroid.arsc.chunk.xml.ResXmlDocument;
import com.reandroid.arsc.chunk.xml.ResXmlElement;
import com.reandroid.arsc.model.ResourceEntry;
import com.reandroid.arsc.value.Entry;
import com.reandroid.arsc.value.ResValue;
import com.reandroid.arsc.value.ValueType;
import io.github.rector_app.engine.Art;
import io.github.rector_app.engine.PatchContext;
import io.github.rector_app.engine.PatchException;
import io.github.rector_app.engine.PatchException.Reason;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Step RESOURCES: our resources (the bundle's rector-res.apk, compiled by aapt2) are added to
 * Magister's table under new ids (existing ids never move: Magister's code holds them), references
 * inside them are remapped, and the launcher icon and splash are redrawn as Rector's.
 */
public final class ResourcePatcher {
    private ResourcePatcher() { }

    public static void apply(PatchContext ctx) throws PatchException, IOException {
        Map<String, byte[]> files = unzip(ctx.bundle.require("rector-res.apk"));
        byte[] arsc = files.get("resources.arsc");
        if (arsc == null) throw bad("rector-res.apk has no resources.arsc");
        PackageBlock src = TableBlock.load(new ByteArrayInputStream(arsc)).pickOne(0x7f);
        PackageBlock dst = ctx.apk.getTableBlock().pickOne(0x7f);
        if (src == null) throw bad("rector-res.apk has no package 0x7f");
        if (dst == null) throw new PatchException(Reason.SOURCE_CHANGED, "the app has no resource package 0x7f");

        // 1. create every entry (all configs) so all new ids are known before values are copied
        List<Entry[]> pairs = new ArrayList<>();
        for (Iterator<ResourceEntry> it = src.getResources(); it.hasNext(); ) {
            ResourceEntry re = it.next();
            if (dst.getResource(re.getType(), re.getName()) != null)
                throw new PatchException(Reason.SOURCE_CHANGED, "the app already has " + re.getType() + "/" + re.getName());
            int newId = 0;
            for (Iterator<Entry> es = re.iterator(true); es.hasNext(); ) {
                Entry e = es.next();
                Entry d = dst.getOrCreate(e.getResConfig(), re.getType(), re.getName());
                if (newId == 0) newId = d.getResourceId();
                else if (d.getResourceId() != newId) throw new PatchException(Reason.INTERNAL, re.getName() + ": configs got different ids");
                pairs.add(new Entry[] { e, d });
            }
            ctx.resIdMap.put(re.getResourceId(), newId);
        }

        // 2. values; files are copied (XML with remapped references)
        int nFiles = 0;
        for (Entry[] p : pairs) {
            ResValue v = p[0].getResValue();
            if (v == null) throw bad(p[0].getName() + ": bags/styles are not supported");
            ValueType t = v.getValueType();
            if (t == ValueType.STRING) {
                String s = v.getValueAsString();
                if (s.startsWith("res/")) {
                    byte[] b = files.get(s);
                    if (b == null) throw bad(s + " missing from rector-res.apk");
                    if (ctx.has(s)) throw new PatchException(Reason.SOURCE_CHANGED, "the app already has a file " + s);
                    if (s.endsWith(".xml")) b = fixXml(ctx, b, s);
                    ctx.put(s, b, false);
                    nFiles++;
                }
                p[1].setValueAsString(s.replace(ctx.bundle.placeholder, ctx.newPackage()));
            } else if ((t == ValueType.REFERENCE || t == ValueType.ATTRIBUTE) && (v.getData() >>> 24) == 0x7f) {
                p[1].setValueAsRaw(t, map(ctx, v.getData(), p[0].getName()));
            } else {
                p[1].setValueAsRaw(t, v.getData());
            }
        }
        ctx.log("resources: " + ctx.resIdMap.size() + " added (" + pairs.size() + " values, " + nFiles + " files)");

        icons(ctx, dst);
        ctx.apk.getTableBlock().refresh();
    }

    /** Remaps our references and replaces the package placeholder in a compiled XML file. */
    private static byte[] fixXml(PatchContext ctx, byte[] xml, String path) throws PatchException, IOException {
        ResXmlDocument doc = new ResXmlDocument();
        doc.readBytes(new ByteArrayInputStream(xml));
        ResXmlElement root = doc.getDocumentElement();
        if (root == null) throw bad(path + ": no root element");
        List<ResXmlElement> all = new ArrayList<>();
        collect(root, all);
        for (ResXmlElement el : all) {
            for (Iterator<ResXmlAttribute> it = el.getAttributes(); it.hasNext(); ) {
                ResXmlAttribute a = it.next();
                if ((a.getNameId() >>> 24) == 0x7f) throw bad(path + ": own attributes are not supported");
                ValueType t = a.getValueType();
                if ((t == ValueType.REFERENCE || t == ValueType.ATTRIBUTE) && (a.getData() >>> 24) == 0x7f) {
                    a.setData(map(ctx, a.getData(), path));
                } else if (t == ValueType.STRING) {
                    String s = a.getValueAsString();
                    if (s != null && s.contains(ctx.bundle.placeholder))
                        a.setValueAsString(s.replace(ctx.bundle.placeholder, ctx.newPackage()));
                }
            }
        }
        doc.refresh();
        return doc.getBytes();
    }

    private static void collect(ResXmlElement el, List<ResXmlElement> out) {
        out.add(el);
        for (Iterator<ResXmlElement> it = el.getElements(); it.hasNext(); ) collect(it.next(), out);
    }

    private static int map(PatchContext ctx, int id, String where) throws PatchException {
        Integer n = ctx.resIdMap.get(id);
        if (n == null) throw bad(where + " refers to 0x" + Integer.toHexString(id) + ", which rector-res.apk doesn't define");
        return n;
    }

    /** Launcher icon (all densities) and splash image become Rector's. */
    private static void icons(PatchContext ctx, PackageBlock dst) throws PatchException, IOException {
        String[][] kinds = {
                { "mipmap", "appicon", "LEGACY" }, { "mipmap", "appicon_round", "LEGACY" },
                { "drawable", "appicon", "LEGACY" },        // the manifest's android:icon (installer dialogs, settings)
                { "mipmap", "appicon_background", "BACKGROUND" }, { "mipmap", "appicon_foreground", "FOREGROUND" },
                { "drawable", "splash", "SPLASH" } };
        Map<String, Integer> done = new HashMap<>();
        for (String[] k : kinds) {
            ResourceEntry re = dst.getResource(k[0], k[1]);
            if (re == null) continue;
            for (Iterator<Entry> es = re.iterator(true); es.hasNext(); ) {
                ResValue v = es.next().getResValue();
                if (v == null || v.getValueType() != ValueType.STRING) continue;
                String path = v.getValueAsString();
                if (path == null || !path.endsWith(".png")) continue;        // the adaptive-icon XML stays
                byte[] png = ctx.read(path);
                if (png == null || png.length < 24 || png[12] != 'I' || png[13] != 'H') {
                    throw new PatchException(Reason.SOURCE_CHANGED, path + " is not a PNG");
                }
                int w = be32(png, 16), h = be32(png, 20);
                ctx.put(path, ctx.art.render(Art.Kind.valueOf(k[2]), w, h, png), false);
                done.merge(k[0] + "/" + k[1], 1, Integer::sum);
            }
            ctx.checkCancelled();
        }
        if (!done.containsKey("mipmap/appicon_foreground") || !done.containsKey("mipmap/appicon"))
            throw new PatchException(Reason.SOURCE_CHANGED, "launcher icon not found (" + done + ")");
        ctx.log("icons redrawn: " + done);
    }

    private static int be32(byte[] b, int i) {
        return (b[i] & 0xFF) << 24 | (b[i + 1] & 0xFF) << 16 | (b[i + 2] & 0xFF) << 8 | (b[i + 3] & 0xFF);
    }

    private static Map<String, byte[]> unzip(byte[] zip) throws PatchException {
        Map<String, byte[]> m = new HashMap<>();
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(zip))) {
            byte[] buf = new byte[16384];
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                for (int r; (r = z.read(buf)) > 0; ) o.write(buf, 0, r);
                m.put(e.getName(), o.toByteArray());
            }
        } catch (IOException e) {
            throw bad("rector-res.apk unreadable: " + e);
        }
        return m;
    }

    private static PatchException bad(String m) { return new PatchException(Reason.BAD_BUNDLE, m); }
}
