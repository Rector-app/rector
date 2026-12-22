package io.github.rector_app.engine.dex;

import com.android.tools.smali.baksmali.Adaptors.ClassDefinition;
import com.android.tools.smali.baksmali.BaksmaliOptions;
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedClassDef;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.writer.builder.DexBuilder;
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore;
import com.android.tools.smali.smali.smaliFlexLexer;
import com.android.tools.smali.smali.smaliParser;
import com.android.tools.smali.smali.smaliTreeWalker;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.TokenStream;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.runtime.tree.TreeNodeStream;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Class -> smali text (baksmali) and back (smali), in memory, plus helpers to compare the texts. */
final class SmaliCodec {
    private SmaliCodec() { }

    /** A smali text didn't assemble. The message holds the assembler's errors. */
    static final class AssemblyError extends Exception {
        AssemblyError(String msg) { super(msg); }
        AssemblyError(String msg, Throwable cause) { super(msg, cause); }
    }

    /**
     * The options apktool uses for baksmali, so the text matches the anchors in smali.json (taken from
     * apktool's output): .locals, p-registers, sequential labels, debug info, no extra comments.
     */
    static BaksmaliOptions options(int api) {
        BaksmaliOptions o = new BaksmaliOptions();
        o.apiLevel = api;
        o.parameterRegisters = true;
        o.localsDirective = true;
        o.sequentialLabels = true;
        o.debugInfo = true;
        o.codeOffsets = false;
        o.accessorComments = false;
        o.implicitReferences = false;
        o.normalizeVirtualMethods = false;
        o.allowOdex = false;
        o.deodex = false;
        o.registerInfo = 0;
        return o;
    }

    static String disassemble(ClassDef cls, int api) throws IOException {
        StringWriter out = new StringWriter();
        BaksmaliWriter w = new BaksmaliWriter(out, null);
        new ClassDefinition(options(api), cls).writeTo(w);
        w.flush();
        return out.toString();
    }

    /**
     * Assembles smali texts (one class each) into a small dex in memory and returns its classes by
     * type. Reading them back from real dex bytes means they went through the same writer and
     * reader as everything else.
     */
    static Map<String, DexBackedClassDef> assemble(List<String> texts, int api) throws AssemblyError {
        DexBuilder builder = new DexBuilder(Opcodes.forApi(api));
        for (String text : texts) assembleOne(text, api, builder);
        MemoryDataStore store = new MemoryDataStore();
        try {
            builder.writeTo(store);
        } catch (IOException | RuntimeException e) {
            throw new AssemblyError("smali: writing the classes failed: " + e, e);
        }
        DexBackedDexFile dex = new DexBackedDexFile(Opcodes.forApi(api), store.getData());
        Map<String, DexBackedClassDef> out = new LinkedHashMap<>();
        for (DexBackedClassDef c : dex.getClasses()) out.put(c.getType(), c);
        if (out.size() != texts.size()) throw new AssemblyError("smali: " + texts.size() + " classes in, " + out.size() + " out");
        return out;
    }

    private static void assembleOne(String text, int api, DexBuilder builder) throws AssemblyError {
        String name = className(text);
        List<String> errors = new ArrayList<>();
        try {
            smaliFlexLexer lexer = new smaliFlexLexer(new StringReader(text), api);
            lexer.setSuppressErrors(true); // the parser reports the bad token
            CommonTokenStream tokens = new CommonTokenStream(lexer);
            Parser parser = new Parser(tokens, name, errors);
            parser.setVerboseErrors(false);
            parser.setAllowOdex(false);
            parser.setApiLevel(api);
            smaliParser.smali_file_return result = parser.smali_file();
            if (parser.getNumberOfSyntaxErrors() > 0 || lexer.getNumberOfSyntaxErrors() > 0) {
                if (errors.isEmpty()) errors.add("lexer error");
                throw new AssemblyError("smali: " + name + ": " + String.join("; ", errors));
            }
            CommonTreeNodeStream nodes = new CommonTreeNodeStream(result.getTree());
            nodes.setTokenStream(tokens);
            Walker walker = new Walker(nodes, name, errors);
            walker.setApiLevel(api);
            walker.setVerboseErrors(false);
            walker.setDexBuilder(builder);
            walker.smali_file();
            if (walker.getNumberOfSyntaxErrors() > 0 || !errors.isEmpty()) {
                if (errors.isEmpty()) errors.add("tree walker error");
                throw new AssemblyError("smali: " + name + ": " + String.join("; ", errors));
            }
        } catch (RecognitionException | RuntimeException e) {
            throw new AssemblyError("smali: " + name + ": " + e, e);
        }
    }

    /** The parser and tree walker print errors to stderr by default; collect them instead. */
    private static final class Parser extends smaliParser {
        private final String name;
        private final List<String> errors;
        Parser(TokenStream in, String name, List<String> errors) { super(in); this.name = name; this.errors = errors; }
        @Override public String getErrorHeader(RecognitionException e) { return name + "[" + e.line + "," + e.charPositionInLine + "]"; }
        @Override public void emitErrorMessage(String msg) { errors.add(msg); }
    }

    private static final class Walker extends smaliTreeWalker {
        private final String name;
        private final List<String> errors;
        Walker(TreeNodeStream in, String name, List<String> errors) { super(in); this.name = name; this.errors = errors; }
        @Override public String getErrorHeader(RecognitionException e) { return name + "[" + e.line + "," + e.charPositionInLine + "]"; }
        @Override public void emitErrorMessage(String msg) { errors.add(msg); }
    }

    /** The type from the ".class" line, for messages. */
    private static String className(String text) {
        int nl = text.indexOf('\n');
        String first = nl < 0 ? text : text.substring(0, nl);
        return first.substring(first.lastIndexOf(' ') + 1);
    }

    // ---- comparing texts ----------------------------------------------------------------

    /** Key of the class-level text (everything outside methods) in {@link #blocks}. */
    static final String CLASS_PART = "";

    /** Splits baksmali text into the class-level part and one block per method, keyed by its ".method" line. */
    static Map<String, String> blocks(String smali) {
        Map<String, String> out = new LinkedHashMap<>();
        StringBuilder cls = new StringBuilder();
        StringBuilder method = null;
        String key = null;
        for (String l : smali.split("\n", -1)) {
            if (method == null && l.startsWith(".method ")) {
                method = new StringBuilder();
                key = l;
            }
            if (method != null) {
                method.append(l).append('\n');
                if (l.equals(".end method")) {
                    if (out.put(key, method.toString()) != null) out.put(key, "duplicate method " + key);
                    method = null;
                }
            } else {
                cls.append(l).append('\n');
            }
        }
        if (method != null) out.put(key, "unterminated " + method);
        out.put(CLASS_PART, cls.toString());
        return out;
    }

    private static final Pattern LABEL = Pattern.compile(":[A-Za-z_][A-Za-z0-9_]*");

    /**
     * The instruction lines of a method block, trimmed, with label names replaced by ":L" (baksmali
     * renames our ":mm_go" to ":cond_0" and shifts its own numbers). Directives (.line, .catch, ...),
     * labels and comments are left out. Applied to both sides alike, so mangled string literals don't matter.
     */
    static List<String> instructions(String block) {
        List<String> out = new ArrayList<>();
        for (String l : block.split("\n")) {
            String t = l.trim();
            if (t.isEmpty() || t.charAt(0) == '.' || t.charAt(0) == ':' || t.charAt(0) == '#') continue;
            Matcher m = LABEL.matcher(t);
            out.add(m.replaceAll(":L"));
        }
        return out;
    }

    /**
     * Lines that baksmali writes as comments where it couldn't represent something (an invalid reference,
     * an odex instruction, a bad payload). smali drops them, so a round trip would silently lose code.
     * Returns null if there are none. Section headers ("# virtual methods"), the static-field note and
     * trailing comments (".param p1    # Ljava/lang/String;") are fine.
     */
    static String lossyComment(String smali) {
        for (String l : smali.split("\n")) {
            String t = l.trim();
            if (!t.startsWith("#")) continue;
            if (SECTION_COMMENTS.contains(t)) continue;
            return t;
        }
        return null;
    }

    private static final Set<String> SECTION_COMMENTS = new HashSet<>();
    static {
        for (String s : new String[] {"# interfaces", "# annotations", "# static fields", "# instance fields",
                "# direct methods", "# virtual methods",
                // FieldDefinition: a static final field with an initial value that <clinit> also sets
                "# The value of this static final field might be set in the static constructor"})
            SECTION_COMMENTS.add(s);
    }
}
