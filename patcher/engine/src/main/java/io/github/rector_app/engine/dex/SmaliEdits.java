package io.github.rector_app.engine.dex;

import io.github.rector_app.engine.Json;
import io.github.rector_app.engine.PatchException;
import io.github.rector_app.engine.PatchException.Reason;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The dex hooks from the bundle's smali.json: text edits on the baksmali text of whole classes,
 * in the notation of apktool's smali. Anchors are exact text; each must occur once.
 */
final class SmaliEdits {
    static final String INSERT_AFTER = "insertAfter", REPLACE = "replace", METHOD_GUARD = "methodGuard";

    static final class Edit {
        final String cls, kind;
        /** insertAfter / replace */
        final String anchor, text;
        /** methodGuard: the ".method ..." line, the call that returns a boolean, the early return */
        final String method, call, ret;

        Edit(String cls, String kind, String anchor, String text, String method, String call, String ret) {
            this.cls = cls; this.kind = kind; this.anchor = anchor; this.text = text;
            this.method = method; this.call = call; this.ret = ret;
        }

        /** Short description for error messages: "HybridWebViewClient insertAfter [invoke-direct ...]". */
        String describe() {
            String what = METHOD_GUARD.equals(kind) ? method : firstLine(anchor);
            return simpleName(cls) + " " + kind + " [" + what + "]";
        }
    }

    /** Type prefixes ("Lkotlinx/serialization/") whose classes go into a dex of their own. */
    final List<String> moveToNewDex;
    final List<Edit> edits;

    private SmaliEdits(List<String> moveToNewDex, List<Edit> edits) {
        this.moveToNewDex = moveToNewDex;
        this.edits = edits;
    }

    /** The edited classes, in the order they first appear. */
    Set<String> classes() {
        Set<String> out = new LinkedHashSet<>();
        for (Edit e : edits) out.add(e.cls);
        return out;
    }

    /** The edits of one class, in file order. */
    List<Edit> forClass(String type) {
        List<Edit> out = new ArrayList<>();
        for (Edit e : edits) if (e.cls.equals(type)) out.add(e);
        return out;
    }

    boolean moved(String type) {
        for (String p : moveToNewDex) if (type.startsWith(p)) return true;
        return false;
    }

    // ---- parsing ------------------------------------------------------------------------

    static SmaliEdits parse(byte[] json) throws PatchException {
        Map<String, Object> root;
        try {
            root = Json.object(new String(json, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw bad("smali.json: " + e.getMessage());
        }
        List<String> move = new ArrayList<>();
        Object m = root.get("moveToNewDex");
        if (m != null) {
            if (!(m instanceof List)) throw bad("smali.json: moveToNewDex is not a list");
            for (Object o : (List<?>) m) {
                // a whole package ("Lkotlinx/serialization/"), never a partial name
                if (!(o instanceof String) || !((String) o).startsWith("L") || !((String) o).endsWith("/"))
                    throw bad("smali.json: bad moveToNewDex prefix " + o);
                move.add((String) o);
            }
        }
        Object list = root.get("edits");
        if (!(list instanceof List) || ((List<?>) list).isEmpty()) throw bad("smali.json: no edits");
        List<Edit> edits = new ArrayList<>();
        int i = 0;
        for (Object o : (List<?>) list) {
            if (!(o instanceof Map)) throw bad("smali.json: edit " + i + " is not an object");
            Map<?, ?> e = (Map<?, ?>) o;
            String where = "smali.json: edit " + i;
            String cls = str(e, "class", where);
            if (!cls.startsWith("L") || !cls.endsWith(";") || cls.length() < 3) throw bad(where + ": bad class " + cls);
            String kind = str(e, "kind", where);
            switch (kind) {
                case INSERT_AFTER:
                case REPLACE:
                    edits.add(new Edit(cls, kind, str(e, "anchor", where), str(e, "text", where), null, null, null));
                    break;
                case METHOD_GUARD: {
                    String method = str(e, "method", where), call = str(e, "call", where), ret = str(e, "ret", where);
                    if (!method.startsWith(".method ") || method.indexOf('\n') >= 0)
                        throw bad(where + ": method must be one \".method ...\" line");
                    if (call.indexOf('\n') >= 0 || ret.indexOf('\n') >= 0) throw bad(where + ": call/ret must be one line");
                    edits.add(new Edit(cls, kind, null, null, method, call, ret));
                    break;
                }
                default:
                    throw bad(where + ": unknown kind " + kind);
            }
            i++;
        }
        return new SmaliEdits(Collections.unmodifiableList(move), Collections.unmodifiableList(edits));
    }

    private static String str(Map<?, ?> m, String key, String where) throws PatchException {
        Object v = m.get(key);
        if (!(v instanceof String) || ((String) v).isEmpty()) throw bad(where + ": missing " + key);
        return (String) v;
    }

    private static PatchException bad(String msg) { return new PatchException(Reason.BAD_BUNDLE, msg); }

    // ---- applying -----------------------------------------------------------------------

    /** Applies one edit to the baksmali text of its class. Throws SOURCE_CHANGED if an anchor isn't there exactly once. */
    static String apply(String smali, Edit e) throws PatchException {
        switch (e.kind) {
            case INSERT_AFTER: {
                int at = once(smali, e.anchor, false, e);
                int end = at + e.anchor.length();
                return smali.substring(0, end) + e.text + smali.substring(end);
            }
            case REPLACE: {
                int at = once(smali, e.anchor, false, e);
                return smali.substring(0, at) + e.text + smali.substring(at + e.anchor.length());
            }
            case METHOD_GUARD:
                return guard(smali, e);
            default:
                throw new IllegalStateException(e.kind);
        }
    }

    /**
     * methodGuard: find the method, its ".locals N" line and the directives before the first
     * instruction (parameter and annotation blocks), set ".locals max(1,N)" and put
     * "if (call()) ret;" in front of the first instruction. v0 holds the call's result; it's a local, and
     * nothing has been stored in it yet at that point.
     */
    private static String guard(String smali, Edit e) throws PatchException {
        int at = once(smali, e.method + "\n", true, e);
        int p = at + e.method.length() + 1;
        String localsLine = line(smali, p);
        if (!localsLine.startsWith("    .locals "))
            throw changed(e, "expected \".locals\" after the method line, found [" + localsLine + "]");
        int n;
        try {
            n = Integer.parseInt(localsLine.substring("    .locals ".length()));
        } catch (NumberFormatException x) {
            throw changed(e, "bad .locals line [" + localsLine + "]");
        }
        int headerStart = p + localsLine.length() + 1;
        int q = headerStart;
        // directives baksmali writes between .locals and the code: .param lines (with their
        // annotations and ".end param"), then the method's annotation blocks
        while (q < smali.length()) {
            String l = line(smali, q);
            if (l.startsWith("    .param ")) {
                q += l.length() + 1;
                if (line(smali, q).startsWith("        .annotation ")) q = skipTo(smali, q, "    .end param", e);
            } else if (l.startsWith("    .annotation ")) {
                q = skipTo(smali, q, "    .end annotation", e);
            } else {
                break;
            }
        }
        String guard = "\n    " + e.call + "\n\n    move-result v0\n\n    if-eqz v0, :mm_go\n\n    " + e.ret + "\n\n    :mm_go\n";
        return smali.substring(0, p) + "    .locals " + Math.max(1, n) + "\n"
                + smali.substring(headerStart, q) + guard + smali.substring(q);
    }

    /** Returns the position after the line {@code end}, searching from the line at {@code from}. */
    private static int skipTo(String s, int from, String end, Edit e) throws PatchException {
        int q = from;
        while (q < s.length()) {
            String l = line(s, q);
            q += l.length() + 1;
            if (l.equals(end)) return q;
            if (l.startsWith(".end method")) break;
        }
        throw changed(e, "unterminated block, expected [" + end.trim() + "]");
    }

    /** The line starting at {@code p}, without its newline. */
    private static String line(String s, int p) {
        int nl = s.indexOf('\n', p);
        return nl < 0 ? s.substring(p) : s.substring(p, nl);
    }

    /** Position of the only occurrence of {@code needle} (overlaps counted; {@code lineStart}: only at the start of a line). */
    private static int once(String s, String needle, boolean lineStart, Edit e) throws PatchException {
        int found = -1, count = 0;
        for (int i = s.indexOf(needle); i >= 0; i = s.indexOf(needle, i + 1)) {
            if (lineStart && i > 0 && s.charAt(i - 1) != '\n') continue;
            if (count++ == 0) found = i;
        }
        if (count != 1) throw changed(e, count == 0 ? "anchor not found" : "anchor found " + count + " times");
        return found;
    }

    private static PatchException changed(Edit e, String what) {
        return new PatchException(Reason.SOURCE_CHANGED, "dex hook " + e.describe() + ": " + what);
    }

    static String firstLine(String s) {
        String t = s.trim();
        int nl = t.indexOf('\n');
        t = nl < 0 ? t : t.substring(0, nl);
        return t.length() > 120 ? t.substring(0, 117) + "..." : t;
    }

    /** "Lcrc64.../HybridWebViewClient;" -> "HybridWebViewClient" */
    static String simpleName(String type) {
        String t = type.endsWith(";") ? type.substring(0, type.length() - 1) : type;
        return t.substring(t.lastIndexOf('/') + 1);
    }
}
