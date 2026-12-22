package io.github.rector_app.engine.dex;

import com.android.tools.smali.dexlib2.AccessFlags;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.ReferenceType;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedClassDef;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.dexbacked.raw.HeaderItem;
import com.android.tools.smali.dexlib2.formatter.DexFormatter;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Field;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.MethodImplementation;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.FieldReference;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.iface.reference.Reference;
import com.android.tools.smali.dexlib2.iface.reference.TypeReference;
import com.android.tools.smali.dexlib2.writer.io.FileDataStore;
import com.android.tools.smali.dexlib2.writer.io.FileDeferredOutputStream;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;
import com.reandroid.archive.InputSource;
import io.github.rector_app.engine.PatchContext;
import io.github.rector_app.engine.PatchException;
import io.github.rector_app.engine.PatchException.Reason;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * CODE (2): the dex hooks (smali.json) and our own dex (mod.dex).
 *
 * Each hooked class goes dex -> baksmali text -> text edits -> smali -> class, and the dex that held
 * it is written anew with dexlib2's DexPool. Classes under a moveToNewDex prefix go into a dex of
 * their own (classes2.dex is at the 64K method reference limit). mod.dex is added as the last dex;
 * the hooks only refer to our classes by name, and they resolve from there at runtime.
 */
public final class DexPatcher {
    private DexPatcher() { }

    private static final Pattern DEX_NAME = Pattern.compile("classes[0-9]*\\.dex");
    /** Highest dex version Android 8 (API 26, the patched app's minSdk) loads. */
    private static final int MAX_DEX_VERSION = 38;
    /** Packages a hook may call into besides our classes and the app's own. */
    private static final String[] FRAMEWORK = {"Landroid/", "Ljava/", "Ljavax/", "Ldalvik/", "Lorg/json/", "Lorg/w3c/", "Lorg/xml/"};

    public static void apply(PatchContext ctx) throws PatchException, IOException {
        long t0 = System.nanoTime();
        SmaliEdits edits = SmaliEdits.parse(ctx.bundle.require("smali.json"));
        byte[] modBytes = ctx.bundle.require("mod.dex");
        Map<String, ClassDef> modClasses = modClasses(modBytes);

        // 1. where every class of the app is
        List<String> names = dexNames(ctx);
        Map<String, Integer> where = new HashMap<>();
        Set<String> dups = new TreeSet<>();
        int[] moved = new int[names.size()];
        int movedVersion = 0;
        for (int i = 0; i < names.size(); i++) {
            DexBackedDexFile dex = load(ctx, names.get(i));
            for (DexBackedClassDef c : dex.getClasses()) {
                String t = c.getType();
                Integer prev = where.put(t, i);
                if (prev != null) {
                    where.put(t, prev); // the first dex wins at runtime
                    dups.add(t);
                }
                if (edits.moved(t)) {
                    moved[i]++;
                    movedVersion = Math.max(movedVersion, version(dex));
                }
            }
            ctx.checkCancelled();
        }
        int movedTotal = 0;
        for (int m : moved) movedTotal += m;
        for (String t : dups) {
            if (edits.moved(t) || edits.classes().contains(t))
                throw new PatchException(Reason.SOURCE_CHANGED, "class " + t + " is defined in more than one dex");
            ctx.log("dex: note: " + t + " is defined in more than one dex (left alone)");
        }
        for (String t : modClasses.keySet())
            if (where.containsKey(t))
                throw new PatchException(Reason.SOURCE_CHANGED, "the app already has class " + t + ", which mod.dex defines too");
        Map<Integer, List<String>> hooked = new HashMap<>();
        for (String t : edits.classes()) {
            Integer i = where.get(t);
            if (i == null) throw new PatchException(Reason.SOURCE_CHANGED, "class " + t + " not found in the app's dex files");
            hooked.computeIfAbsent(i, k -> new ArrayList<>()).add(t);
        }
        if (movedTotal == 0) ctx.log("dex: no classes under " + edits.moveToNewDex + ", nothing to move");

        // 2. rewrite every dex that has hooked or moved classes
        File dir = new File(ctx.workDir, "dex");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        String movedName = movedTotal > 0 ? dexName(names.size()) : null;
        DexPool movedPool = movedTotal > 0 ? new DexPool(Opcodes.forDexVersion(movedVersion)) : null;
        List<String> movedTypes = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            List<String> mine = hooked.get(i);
            if (mine == null && moved[i] == 0) continue;
            String name = names.get(i);
            DexBackedDexFile dex = load(ctx, name);
            Map<String, ClassDef> patched = mine == null ? new HashMap<String, ClassDef>()
                    : patchClasses(ctx, dex, mine, edits, modClasses, where);
            DexPool pool = new DexPool(dex.getOpcodes());
            List<String> kept = new ArrayList<>();
            int n = 0;
            for (DexBackedClassDef c : dex.getClasses()) {
                String t = c.getType();
                ClassDef def = patched.containsKey(t) ? patched.get(t) : c;
                if (edits.moved(t)) {
                    movedPool.internClass(def);
                    movedTypes.add(t);
                } else {
                    pool.internClass(def);
                    kept.add(t);
                }
                if ((++n & 511) == 0) ctx.checkCancelled();
            }
            if (kept.isEmpty()) throw new PatchException(Reason.INTERNAL, name + " would be empty after moving its classes");
            File f = write(ctx, pool, dir, name, kept, version(dex));
            pool = null;
            dex = null;
            ctx.put(name, f, stored(ctx, name));
            ctx.log("dex: " + name + ": " + (mine == null ? 0 : mine.size()) + " classes hooked, "
                    + moved[i] + " moved to " + movedName + ", " + kept.size() + " classes, " + f.length() + " bytes");
        }
        if (movedPool != null) {
            File f = write(ctx, movedPool, dir, movedName, movedTypes, movedVersion);
            movedPool = null;
            ctx.put(movedName, f, stored(ctx, dexName(0)));
            ctx.log("dex: " + movedName + ": " + movedTypes.size() + " moved classes, " + f.length() + " bytes");
        }

        // 3. our classes as the last dex
        String modName = dexName(names.size() + (movedTotal > 0 ? 1 : 0));
        if (ctx.has(modName)) throw new PatchException(Reason.INTERNAL, modName + " exists already");
        ctx.put(modName, modBytes, stored(ctx, dexName(0)));
        ctx.log("dex: mod.dex -> " + modName + " (" + modClasses.size() + " classes); "
                + (System.nanoTime() - t0) / 1000000 + " ms");
    }

    // ---- hooks --------------------------------------------------------------------------

    /** baksmali -> edits -> smali for the hooked classes of one dex, with checks that nothing else changed. */
    private static Map<String, ClassDef> patchClasses(PatchContext ctx, DexBackedDexFile dex, List<String> types,
                                                      SmaliEdits edits, Map<String, ClassDef> mod,
                                                      Map<String, Integer> where) throws PatchException, IOException {
        int api = dex.getOpcodes().api;
        Map<String, DexBackedClassDef> originals = new LinkedHashMap<>();
        Set<String> wanted = new HashSet<>(types);
        for (DexBackedClassDef c : dex.getClasses()) if (wanted.contains(c.getType())) originals.put(c.getType(), c);

        Map<String, String> before = new HashMap<>();
        List<String> texts = new ArrayList<>();
        for (String t : types) {
            DexBackedClassDef c = originals.get(t);
            String text = SmaliCodec.disassemble(c, api);
            String lossy = SmaliCodec.lossyComment(text);
            if (lossy != null)
                throw new PatchException(Reason.SOURCE_CHANGED, "baksmali cannot represent all of " + t + ": " + lossy);
            before.put(t, text);
            for (SmaliEdits.Edit e : edits.forClass(t)) text = SmaliEdits.apply(text, e);
            texts.add(text);
        }
        Map<String, DexBackedClassDef> built;
        try {
            built = SmaliCodec.assemble(texts, api);
        } catch (SmaliCodec.AssemblyError e) {
            throw new PatchException(Reason.INTERNAL, "hooked class does not assemble: " + e.getMessage(), e);
        }

        Map<String, ClassDef> out = new HashMap<>();
        for (int i = 0; i < types.size(); i++) {
            String t = types.get(i);
            ClassDef c = built.get(t);
            if (c == null) throw new PatchException(Reason.INTERNAL, "smali output lacks " + t);
            checkRoundTrip(t, before.get(t), texts.get(i), SmaliCodec.disassemble(c, api));
            checkNewReferences(t, originals.get(t), c, mod, where);
            out.put(t, c);
            ctx.log("dex: hooked " + t + " (" + edits.forClass(t).size() + " edits)");
        }
        return out;
    }

    /**
     * The assembled class, disassembled again, must equal the edited text: methods and class-level
     * parts we didn't edit exactly, edited methods instruction by instruction (labels renamed).
     */
    private static void checkRoundTrip(String type, String before, String edited, String after) throws PatchException {
        Map<String, String> b = SmaliCodec.blocks(before), e = SmaliCodec.blocks(edited), a = SmaliCodec.blocks(after);
        if (!e.keySet().equals(a.keySet()))
            throw new PatchException(Reason.INTERNAL, "smali round trip changed the method list of " + type);
        for (Map.Entry<String, String> x : e.entrySet()) {
            String key = x.getKey(), want = x.getValue(), got = a.get(key);
            String what = key.isEmpty() ? "the class part" : key;
            if (want.equals(b.get(key))) {
                if (!want.equals(got))
                    throw new PatchException(Reason.INTERNAL, "smali round trip changed " + what + " of " + type);
            } else if (!SmaliCodec.instructions(want).equals(SmaliCodec.instructions(got))) {
                throw new PatchException(Reason.INTERNAL, "hooked " + what + " of " + type + " assembled differently");
            }
        }
    }

    /**
     * References the hooks added must resolve: to a public member of a public class in mod.dex (a
     * renamed method in our Java code must not become a crash in the app), to the app, or to the framework.
     */
    private static void checkNewReferences(String type, ClassDef original, ClassDef patched,
                                           Map<String, ClassDef> mod, Map<String, Integer> where) throws PatchException {
        Set<String> old = new HashSet<>();
        for (Method m : original.getMethods()) forEachRef(m, (op, ref) -> old.add(key(ref)));
        List<PatchException> errors = new ArrayList<>();
        for (Method m : patched.getMethods()) forEachRef(m, (op, ref) -> {
            if (old.contains(key(ref))) return;
            try {
                checkRef(type, op, ref, mod, where);
            } catch (PatchException e) {
                errors.add(e);
            }
        });
        if (!errors.isEmpty()) throw errors.get(0);
    }

    private interface RefVisitor { void visit(Opcode op, Reference ref); }

    private static void forEachRef(Method m, RefVisitor v) {
        MethodImplementation impl = m.getImplementation();
        if (impl == null) return;
        for (Instruction ins : impl.getInstructions())
            if (ins instanceof ReferenceInstruction) v.visit(ins.getOpcode(), ((ReferenceInstruction) ins).getReference());
    }

    private static String key(Reference ref) {
        if (ref instanceof MethodReference) return "M" + DexFormatter.INSTANCE.getMethodDescriptor((MethodReference) ref);
        if (ref instanceof FieldReference) return "F" + DexFormatter.INSTANCE.getFieldDescriptor((FieldReference) ref);
        if (ref instanceof TypeReference) return "T" + ((TypeReference) ref).getType();
        return "?" + ref;
    }

    private static void checkRef(String type, Opcode op, Reference ref, Map<String, ClassDef> mod,
                                 Map<String, Integer> where) throws PatchException {
        String owner;
        if (ref instanceof MethodReference) owner = ((MethodReference) ref).getDefiningClass();
        else if (ref instanceof FieldReference) owner = ((FieldReference) ref).getDefiningClass();
        else if (ref instanceof TypeReference) owner = ((TypeReference) ref).getType();
        else return; // strings
        while (owner.startsWith("[")) owner = owner.substring(1);
        if (!owner.startsWith("L")) return; // primitive array
        String desc = key(ref).substring(1);
        ClassDef c = mod.get(owner);
        if (c != null) {
            if (!AccessFlags.PUBLIC.isSet(c.getAccessFlags()))
                throw badHook(type, desc, owner + " is not public in mod.dex");
            if (ref instanceof MethodReference) {
                Method m = findMethod(c, (MethodReference) ref);
                if (m == null) throw badHook(type, desc, "mod.dex has no such method");
                if (!AccessFlags.PUBLIC.isSet(m.getAccessFlags())) throw badHook(type, desc, "not public in mod.dex");
                boolean isStatic = AccessFlags.STATIC.isSet(m.getAccessFlags());
                boolean staticCall = op == Opcode.INVOKE_STATIC || op == Opcode.INVOKE_STATIC_RANGE;
                if (isStatic != staticCall) throw badHook(type, desc, staticCall ? "not static in mod.dex" : "static in mod.dex");
            } else if (ref instanceof FieldReference) {
                Field f = findField(c, (FieldReference) ref);
                if (f == null) throw badHook(type, desc, "mod.dex has no such field");
                if (!AccessFlags.PUBLIC.isSet(f.getAccessFlags())) throw badHook(type, desc, "not public in mod.dex");
            }
            return;
        }
        if (where.containsKey(owner)) return;
        for (String p : FRAMEWORK) if (owner.startsWith(p)) return;
        throw badHook(type, desc, owner + " is in neither mod.dex nor the app");
    }

    private static Method findMethod(ClassDef c, MethodReference r) {
        for (Method m : c.getMethods()) {
            if (!m.getName().equals(r.getName()) || !m.getReturnType().equals(r.getReturnType())) continue;
            List<? extends CharSequence> a = m.getParameterTypes(), b = r.getParameterTypes();
            if (a.size() != b.size()) continue;
            boolean same = true;
            for (int i = 0; i < a.size() && same; i++) same = a.get(i).toString().equals(b.get(i).toString());
            if (same) return m;
        }
        return null;
    }

    private static Field findField(ClassDef c, FieldReference r) {
        for (Field f : c.getFields()) if (f.getName().equals(r.getName()) && f.getType().equals(r.getType())) return f;
        return null;
    }

    private static PatchException badHook(String type, String ref, String why) {
        return new PatchException(Reason.BAD_BUNDLE, "dex hook in " + type + " refers to " + ref + ": " + why);
    }

    // ---- dex files ----------------------------------------------------------------------

    /** classes.dex, classes2.dex, ... as in the APK; they must be numbered without gaps (Android stops at a gap). */
    private static List<String> dexNames(PatchContext ctx) throws PatchException {
        Set<String> found = new TreeSet<>();
        for (String p : ctx.paths()) if (DEX_NAME.matcher(p).matches()) found.add(p);
        List<String> names = new ArrayList<>();
        for (int i = 0; i < found.size(); i++) names.add(dexName(i));
        if (found.isEmpty() || !found.equals(new TreeSet<>(names)))
            throw new PatchException(Reason.SOURCE_CHANGED, "unexpected dex files in the app: " + found);
        return names;
    }

    /** 0 -> classes.dex, 1 -> classes2.dex, ... */
    static String dexName(int index) { return index == 0 ? "classes.dex" : "classes" + (index + 1) + ".dex"; }

    private static DexBackedDexFile load(PatchContext ctx, String name) throws PatchException, IOException {
        byte[] b = ctx.read(name);
        if (b == null) throw new PatchException(Reason.INTERNAL, name + " disappeared");
        try {
            DexBackedDexFile dex = new DexBackedDexFile(null, b);
            if (version(dex) > MAX_DEX_VERSION) // can't happen for an app that runs on API 26
                throw new PatchException(Reason.SOURCE_CHANGED, name + " has dex version " + version(dex));
            return dex;
        } catch (RuntimeException e) {
            throw new PatchException(Reason.BAD_SOURCE, name + " is not a valid dex file: " + e.getMessage(), e);
        }
    }

    private static Map<String, ClassDef> modClasses(byte[] b) throws PatchException {
        Map<String, ClassDef> out = new HashMap<>();
        try {
            DexBackedDexFile dex = new DexBackedDexFile(null, b);
            if (version(dex) > MAX_DEX_VERSION)
                throw new PatchException(Reason.BAD_BUNDLE, "mod.dex has dex version " + version(dex) + " (Android 8 loads up to 038)");
            for (DexBackedClassDef c : dex.getClasses()) out.put(c.getType(), c);
        } catch (RuntimeException e) {
            throw new PatchException(Reason.BAD_BUNDLE, "mod.dex is not a valid dex file: " + e.getMessage(), e);
        }
        if (out.isEmpty()) throw new PatchException(Reason.BAD_BUNDLE, "mod.dex is empty");
        return out;
    }

    /** The version in the dex header magic ("dex\n038\0" -> 38). */
    private static int version(DexBackedDexFile dex) {
        return HeaderItem.getVersion(dex.getBuffer().getBuf(), dex.getBuffer().getBaseOffset());
    }

    /** Keep the original's compression (Magister stores its dex files uncompressed). */
    private static boolean stored(PatchContext ctx, String name) {
        InputSource s = ctx.apk.getZipEntryMap().getInputSource(name);
        return s != null && s.isUncompressed();
    }

    /** Writes a pool to {@code dir/name} and reads it back to check its class list and version. */
    private static File write(PatchContext ctx, DexPool pool, File dir, String name, List<String> types, int version)
            throws PatchException, IOException {
        if (pool.hasOverflowed())
            throw new PatchException(Reason.INTERNAL, name + " is over the 64K limit: " + counts(pool));
        ctx.checkCancelled();
        File out = new File(dir, name);
        final File temp = new File(dir, name + ".code");
        try {
            pool.writeTo(new FileDataStore(out), () -> new FileDeferredOutputStream(temp, 1 << 16));
        } catch (RuntimeException e) {
            throw new PatchException(Reason.INTERNAL, "writing " + name + " failed: " + e, e);
        } finally {
            if (temp.exists() && !temp.delete()) temp.deleteOnExit();
        }

        DexBackedDexFile dex;
        try (InputStream in = new BufferedInputStream(new FileInputStream(out))) {
            dex = DexBackedDexFile.fromInputStream(null, in);
        } catch (RuntimeException e) {
            throw new PatchException(Reason.INTERNAL, "written " + name + " does not parse: " + e, e);
        }
        if (version(dex) != version)
            throw new PatchException(Reason.INTERNAL, name + ": dex version " + version(dex) + " instead of " + version);
        Set<String> want = new HashSet<>(types), got = new HashSet<>();
        for (DexBackedClassDef c : dex.getClasses()) got.add(c.getType());
        if (want.size() != types.size() || !got.equals(want) || dex.getClasses().size() != types.size())
            throw new PatchException(Reason.INTERNAL, "written " + name + " has " + got.size() + " classes, expected " + types.size());
        return out;
    }

    private static String counts(DexPool p) {
        return "methods " + p.methodSection.getItemCount() + ", fields " + p.fieldSection.getItemCount()
                + ", types " + p.typeSection.getItemCount() + ", protos " + p.protoSection.getItemCount()
                + ", call sites " + p.callSiteSection.getItemCount() + ", method handles " + p.methodHandleSection.getItemCount()
                + " (max 65536 each)";
    }
}
