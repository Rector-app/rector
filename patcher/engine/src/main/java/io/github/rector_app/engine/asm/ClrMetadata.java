package io.github.rector_app.engine.asm;

import io.github.rector_app.engine.PatchException;
import io.github.rector_app.engine.PatchException.Reason;

import java.nio.charset.StandardCharsets;

/**
 * Just enough of an ECMA-335 reader (PE sections, metadata root, the #~ tables, #Strings and
 * #Blob) to find a method body and name the targets of call instructions, without Cecil.
 * Read-only: patches are same-size byte edits in the original file. Every read is
 * bounds-checked; anything unexpected throws SOURCE_CHANGED.
 */
final class ClrMetadata {
    static final int TYPEREF = 0x01, TYPEDEF = 0x02, METHODPTR = 0x05, METHODDEF = 0x06, MEMBERREF = 0x0A,
            MODULEREF = 0x1A, TYPESPEC = 0x1B, NESTEDCLASS = 0x29, METHODSPEC = 0x2B;

    // Column kinds: 0..63 is a row index into that table; negative is a fixed size or heap index;
    // 64 and up is a coded index (CODED[kind - 64]).
    private static final int U16 = -1, U32 = -2, STR = -3, GUID = -4, BLOB = -5;
    private static final int TYPEDEF_OR_REF = 64, HAS_CONSTANT = 65, HAS_CUSTOM_ATTRIBUTE = 66,
            HAS_FIELD_MARSHAL = 67, HAS_DECL_SECURITY = 68, MEMBER_REF_PARENT = 69, HAS_SEMANTICS = 70,
            METHOD_DEF_OR_REF = 71, MEMBER_FORWARDED = 72, IMPLEMENTATION = 73, CUSTOM_ATTRIBUTE_TYPE = 74,
            RESOLUTION_SCOPE = 75, TYPE_OR_METHOD_DEF = 76;

    /** Tables of each coded index in tag order; -1 is an unused tag (ECMA-335 II.24.2.6). */
    private static final int[][] CODED = {
            {0x02, 0x01, 0x1B},                                     // TypeDefOrRef
            {0x04, 0x08, 0x17},                                     // HasConstant
            {0x06, 0x04, 0x01, 0x02, 0x08, 0x09, 0x0A, 0x00, 0x0E, 0x17, 0x14, 0x11, 0x1A, 0x1B,
                    0x20, 0x23, 0x26, 0x27, 0x28, 0x2A, 0x2C, 0x2B},  // HasCustomAttribute
            {0x04, 0x08},                                           // HasFieldMarshal
            {0x02, 0x06, 0x20},                                     // HasDeclSecurity
            {0x02, 0x01, 0x1A, 0x06, 0x1B},                         // MemberRefParent
            {0x14, 0x17},                                           // HasSemantics
            {0x06, 0x0A},                                           // MethodDefOrRef
            {0x04, 0x06},                                           // MemberForwarded
            {0x26, 0x23, 0x27},                                     // Implementation
            {-1, -1, 0x06, 0x0A, -1},                               // CustomAttributeType
            {0x00, 0x1A, 0x23, 0x01},                               // ResolutionScope
            {0x02, 0x06},                                           // TypeOrMethodDef
    };

    /** Columns of tables 0x00..0x2C (ECMA-335 II.22). Later tables never come before ones we read. */
    private static final int[][] SCHEMA = {
            {U16, STR, GUID, GUID, GUID},                           // 0x00 Module
            {RESOLUTION_SCOPE, STR, STR},                           // 0x01 TypeRef
            {U32, STR, STR, TYPEDEF_OR_REF, 0x04, 0x06},            // 0x02 TypeDef
            {0x04},                                                 // 0x03 FieldPtr
            {U16, STR, BLOB},                                       // 0x04 Field
            {0x06},                                                 // 0x05 MethodPtr
            {U32, U16, U16, STR, BLOB, 0x08},                       // 0x06 MethodDef
            {0x08},                                                 // 0x07 ParamPtr
            {U16, U16, STR},                                        // 0x08 Param
            {0x02, TYPEDEF_OR_REF},                                 // 0x09 InterfaceImpl
            {MEMBER_REF_PARENT, STR, BLOB},                         // 0x0A MemberRef
            {U16, HAS_CONSTANT, BLOB},                              // 0x0B Constant (u8 type + u8 padding)
            {HAS_CUSTOM_ATTRIBUTE, CUSTOM_ATTRIBUTE_TYPE, BLOB},    // 0x0C CustomAttribute
            {HAS_FIELD_MARSHAL, BLOB},                              // 0x0D FieldMarshal
            {U16, HAS_DECL_SECURITY, BLOB},                         // 0x0E DeclSecurity
            {U16, U32, 0x02},                                       // 0x0F ClassLayout
            {U32, 0x04},                                            // 0x10 FieldLayout
            {BLOB},                                                 // 0x11 StandAloneSig
            {0x02, 0x14},                                           // 0x12 EventMap
            {0x14},                                                 // 0x13 EventPtr
            {U16, STR, TYPEDEF_OR_REF},                             // 0x14 Event
            {0x02, 0x17},                                           // 0x15 PropertyMap
            {0x17},                                                 // 0x16 PropertyPtr
            {U16, STR, BLOB},                                       // 0x17 Property
            {U16, 0x06, HAS_SEMANTICS},                             // 0x18 MethodSemantics
            {0x02, METHOD_DEF_OR_REF, METHOD_DEF_OR_REF},           // 0x19 MethodImpl
            {STR},                                                  // 0x1A ModuleRef
            {BLOB},                                                 // 0x1B TypeSpec
            {U16, MEMBER_FORWARDED, STR, 0x1A},                     // 0x1C ImplMap
            {U32, 0x04},                                            // 0x1D FieldRVA
            {U32, U32},                                             // 0x1E EncLog
            {U32},                                                  // 0x1F EncMap
            {U32, U16, U16, U16, U16, U32, BLOB, STR, STR},         // 0x20 Assembly
            {U32},                                                  // 0x21 AssemblyProcessor
            {U32, U32, U32},                                        // 0x22 AssemblyOS
            {U16, U16, U16, U16, U32, BLOB, STR, STR, BLOB},        // 0x23 AssemblyRef
            {U32, 0x23},                                            // 0x24 AssemblyRefProcessor
            {U32, U32, U32, 0x23},                                  // 0x25 AssemblyRefOS
            {U32, STR, BLOB},                                       // 0x26 File
            {U32, U32, STR, STR, IMPLEMENTATION},                   // 0x27 ExportedType
            {U32, U32, STR, IMPLEMENTATION},                        // 0x28 ManifestResource
            {0x02, 0x02},                                           // 0x29 NestedClass
            {U16, U16, TYPE_OR_METHOD_DEF, STR},                    // 0x2A GenericParam
            {METHOD_DEF_OR_REF, BLOB},                              // 0x2B MethodSpec
            {0x2A, TYPEDEF_OR_REF},                                 // 0x2C GenericParamConstraint
    };

    /** For messages ("Magister.UI.dll"). */
    final String what;
    private final byte[] b;
    private int nsec, secTable;
    private int stringsOff, stringsSize, blobOff, blobSize;
    private int strIdx, guidIdx, blobIdx;
    private final int[] rows = new int[64];
    private final int[] tableOff = new int[SCHEMA.length];
    private final int[] rowSize = new int[SCHEMA.length];
    private final int[][] colOff = new int[SCHEMA.length][];
    private final int[][] colSize = new int[SCHEMA.length][];

    /** A method body: file offsets of its header and IL code, and the code size. */
    static final class Body {
        final int header, code, codeSize;
        Body(int header, int code, int codeSize) { this.header = header; this.code = code; this.codeSize = codeSize; }
    }

    /** What a call instruction's token refers to, as far as the patch needs it. */
    static final class Callee {
        final String name;
        /** Simple name of the declaring type (generic instances: of the generic type), or null. */
        final String owner;
        final boolean returnsVoid;
        Callee(String name, String owner, boolean returnsVoid) { this.name = name; this.owner = owner; this.returnsVoid = returnsVoid; }
    }

    private ClrMetadata(byte[] dll, String what) throws PatchException {
        this.b = dll;
        this.what = what;
        // ---- PE ----
        if (b.length < 0x40 || b[0] != 'M' || b[1] != 'Z') throw changed("not a PE file");
        int pe = s32(0x3C);
        if (pe < 0 || pe > b.length - 24 || b[pe] != 'P' || b[pe + 1] != 'E' || b[pe + 2] != 0 || b[pe + 3] != 0)
            throw changed("no PE header");
        nsec = u16(pe + 6);
        int optSize = u16(pe + 20);
        int opt = pe + 24;
        int magic = u16(opt);
        int dirs, ndirs;
        if (magic == 0x10B) { ndirs = s32(opt + 92); dirs = opt + 96; }
        else if (magic == 0x20B) { ndirs = s32(opt + 108); dirs = opt + 112; }
        else throw changed("unknown PE optional header 0x" + Integer.toHexString(magic));
        if (ndirs <= 14 || dirs + 15 * 8 > opt + optSize) throw changed("no CLI header (not a .NET assembly)");
        secTable = opt + optSize;
        if (nsec == 0 || (long) secTable + 40L * nsec > b.length) throw changed("PE section table cut off");
        int cli = offset(s32(dirs + 14 * 8), 72);
        int md = offset(s32(cli + 8), 16);
        int mdSize = s32(cli + 12);
        offset(s32(cli + 8), mdSize); // the whole metadata block must be in the file

        // ---- metadata root ----
        if (s32(md) != 0x424A5342) throw changed("no metadata signature");
        int vlen = s32(md + 12);
        if (vlen < 0 || vlen > mdSize - 20) throw changed("bad metadata version string");
        int p = md + 16 + vlen + 2;
        int nstreams = u16(p);
        p += 2;
        int tables = -1, tablesSize = 0;
        for (int i = 0; i < nstreams; i++) {
            int off = s32(p), size = s32(p + 4);
            p += 8;
            int end = p;
            while (end < md + mdSize && b[end] != 0) end++;
            if (end >= md + mdSize) throw changed("stream header cut off");
            String name = new String(b, p, end - p, StandardCharsets.US_ASCII);
            p += ((end - p) + 4) & ~3;
            if (off < 0 || size < 0 || off > mdSize - size) throw changed("stream " + name + " outside the metadata");
            switch (name) {
                case "#~": tables = md + off; tablesSize = size; break;
                case "#-": throw changed("uncompressed (#-) metadata is not supported");
                case "#Strings": stringsOff = md + off; stringsSize = size; break;
                case "#Blob": blobOff = md + off; blobSize = size; break;
                default: break;
            }
        }
        if (tables < 0 || stringsSize == 0 || blobSize == 0) throw changed("missing #~, #Strings or #Blob stream");

        // ---- #~ ----
        if (tablesSize < 24) throw changed("#~ stream too small");
        if (b[tables + 4] != 2) throw changed("metadata tables version " + b[tables + 4] + "." + b[tables + 5]);
        int heaps = b[tables + 6] & 0xFF;
        strIdx = (heaps & 1) != 0 ? 4 : 2;
        guidIdx = (heaps & 2) != 0 ? 4 : 2;
        blobIdx = (heaps & 4) != 0 ? 4 : 2;
        long valid = s64(tables + 8);
        int q = tables + 24;
        for (int t = 0; t < 64; t++) {
            if ((valid & (1L << t)) == 0) continue;
            if (q + 4 > tables + tablesSize) throw changed("#~ row counts cut off");
            rows[t] = s32(q);
            if (rows[t] < 0 || rows[t] > 0xFFFFFF) throw changed("table 0x" + Integer.toHexString(t) + " has " + rows[t] + " rows");
            q += 4;
        }
        if ((heaps & 0x40) != 0) q += 4; // "extra data" (honoured by the runtime's reader)
        if (rows[METHODPTR] != 0) throw changed("indirect method table (MethodPtr) is not supported");
        for (int t = 0; t < SCHEMA.length; t++) {
            int[] cols = SCHEMA[t];
            colOff[t] = new int[cols.length];
            colSize[t] = new int[cols.length];
            int o = 0;
            for (int c = 0; c < cols.length; c++) {
                colOff[t][c] = o;
                colSize[t][c] = columnSize(cols[c]);
                o += colSize[t][c];
            }
            rowSize[t] = o;
            tableOff[t] = q;
            q += rows[t] * o; // at most 2^24 rows x ~30 bytes: no overflow
            if (q > tables + tablesSize) throw changed("metadata table 0x" + Integer.toHexString(t) + " past the end of #~");
        }
        // TypeDef.MethodList must not decrease, so that methods and owners can be looked up
        int prev = 1;
        for (int t = 1; t <= rows[TYPEDEF]; t++) {
            int ml = col(TYPEDEF, t, 5);
            if (ml < prev || ml > rows[METHODDEF] + 1) throw changed("TypeDef " + t + " has a bad method list");
            prev = ml;
        }
    }

    static ClrMetadata read(byte[] dll, String what) throws PatchException {
        return new ClrMetadata(dll, what);
    }

    int rows(int table) { return rows[table]; }

    private int columnSize(int kind) {
        switch (kind) {
            case U16: return 2;
            case U32: return 4;
            case STR: return strIdx;
            case GUID: return guidIdx;
            case BLOB: return blobIdx;
            default: break;
        }
        if (kind < 64) return rows[kind] < 0x10000 ? 2 : 4;
        int[] tables = CODED[kind - 64];
        int bits = 32 - Integer.numberOfLeadingZeros(tables.length - 1);
        int max = 0;
        for (int t : tables) if (t >= 0) max = Math.max(max, rows[t]);
        return max < (1 << (16 - bits)) ? 2 : 4;
    }

    /** Column c of row (1-based) of a table, unsigned (4-byte values above 2^31 come out negative). */
    int col(int table, int row, int c) throws PatchException {
        if (row < 1 || row > rows[table]) throw changed("row " + row + " of table 0x" + Integer.toHexString(table) + " does not exist");
        int at = tableOff[table] + (row - 1) * rowSize[table] + colOff[table][c];
        return colSize[table][c] == 2 ? u16(at) : s32(at);
    }

    /** Decodes a coded index into a token (table << 24 | row). */
    private int coded(int kind, int value) throws PatchException {
        int[] tables = CODED[kind - 64];
        int bits = 32 - Integer.numberOfLeadingZeros(tables.length - 1);
        int tag = value & ((1 << bits) - 1);
        if (tag >= tables.length || tables[tag] < 0) throw changed("bad coded index " + value);
        return tables[tag] << 24 | (value >>> bits);
    }

    // ---- heaps ----

    /** A #Strings entry. */
    String str(int idx) throws PatchException {
        int end = strEnd(idx);
        return new String(b, stringsOff + idx, end - stringsOff - idx, StandardCharsets.UTF_8);
    }

    private int strEnd(int idx) throws PatchException {
        if (idx < 0 || idx >= stringsSize) throw changed("string index " + idx + " outside #Strings");
        int i = stringsOff + idx, end = stringsOff + stringsSize;
        while (i < end && b[i] != 0) i++;
        if (i == end) throw changed("unterminated string at " + idx);
        return i;
    }

    /** Offset (in the file) of a blob's bytes; its length goes to len[0]. */
    private int blob(int idx, int[] len) throws PatchException {
        if (idx < 0 || idx >= blobSize) throw changed("blob index " + idx + " outside #Blob");
        int p = blobOff + idx, end = blobOff + blobSize;
        int first = b[p] & 0xFF, n;
        if ((first & 0x80) == 0) { n = first; p += 1; }
        else if ((first & 0xC0) == 0x80 && p + 2 <= end) { n = (first & 0x3F) << 8 | (b[p + 1] & 0xFF); p += 2; }
        else if ((first & 0xE0) == 0xC0 && p + 4 <= end) { n = (first & 0x1F) << 24 | (b[p + 1] & 0xFF) << 16 | (b[p + 2] & 0xFF) << 8 | (b[p + 3] & 0xFF); p += 4; }
        else throw changed("bad blob length at " + idx);
        if (n > end - p) throw changed("blob at " + idx + " runs past #Blob");
        len[0] = n;
        return p;
    }

    // ---- types and methods ----

    /** The top-level type namespace.name; exactly one must exist. */
    int topLevelType(String ns, String name) throws PatchException {
        boolean[] nested = new boolean[rows[TYPEDEF] + 1];
        for (int r = 1; r <= rows[NESTEDCLASS]; r++) {
            int n = col(NESTEDCLASS, r, 0);
            if (n < 1 || n > rows[TYPEDEF]) throw changed("NestedClass row " + r + " is broken");
            nested[n] = true;
        }
        int hit = 0;
        for (int t = 1; t <= rows[TYPEDEF]; t++) {
            if (nested[t] || !str(col(TYPEDEF, t, 1)).equals(name) || !str(col(TYPEDEF, t, 2)).equals(ns)) continue;
            if (hit != 0) throw changed("type " + ns + "." + name + " exists twice");
            hit = t;
        }
        if (hit == 0) throw changed("type " + ns + "." + name + " not found");
        return hit;
    }

    /** The one type nested in {@code outer} whose name starts with {@code prefix}. */
    int nestedTypeStartingWith(int outer, String prefix) throws PatchException {
        int hit = 0;
        for (int r = 1; r <= rows[NESTEDCLASS]; r++) {
            if (col(NESTEDCLASS, r, 1) != outer) continue;
            int t = col(NESTEDCLASS, r, 0);
            if (!str(col(TYPEDEF, t, 1)).startsWith(prefix)) continue;
            if (hit != 0) throw changed(typeName(outer) + " has two nested types named " + prefix + "...");
            hit = t;
        }
        if (hit == 0) throw changed("no nested type " + prefix + "... in " + typeName(outer));
        return hit;
    }

    /** The one method of a type with this name. */
    int method(int type, String name) throws PatchException {
        int start = col(TYPEDEF, type, 5);
        int end = type < rows[TYPEDEF] ? col(TYPEDEF, type + 1, 5) : rows[METHODDEF] + 1;
        int hit = 0;
        for (int m = start; m < end; m++) {
            if (!str(col(METHODDEF, m, 3)).equals(name)) continue;
            if (hit != 0) throw changed(typeName(type) + " has two methods named " + name);
            hit = m;
        }
        if (hit == 0) throw changed("no method " + name + " in " + typeName(type));
        return hit;
    }

    String typeName(int type) throws PatchException { return str(col(TYPEDEF, type, 1)); }

    /** The TypeDef that owns a MethodDef row: the last type whose method list starts at or before it. */
    private int ownerOf(int method) throws PatchException {
        int lo = 1, hi = rows[TYPEDEF], hit = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (col(TYPEDEF, mid, 5) <= method) { hit = mid; lo = mid + 1; } else hi = mid - 1;
        }
        if (hit == 0) throw changed("method " + method + " has no owner type");
        return hit;
    }

    /** Locates a method's IL: tiny or fat header (ECMA-335 II.25.4). */
    Body body(int method) throws PatchException {
        int rva = col(METHODDEF, method, 0);
        if (rva == 0) throw changed("method " + str(col(METHODDEF, method, 3)) + " has no body");
        int h = offset(rva, 1);
        int first = b[h] & 0xFF;
        int hdrSize, codeSize;
        if ((first & 3) == 2) {
            hdrSize = 1;
            codeSize = first >>> 2;
        } else if ((first & 3) == 3) {
            offset(rva, 12);
            hdrSize = 4 * ((b[h + 1] & 0xFF) >>> 4);
            if (hdrSize != 12) throw changed("fat method header of size " + hdrSize);
            codeSize = s32(h + 4);
        } else {
            throw changed("bad method header 0x" + Integer.toHexString(first));
        }
        if (codeSize <= 0 || codeSize > b.length) throw changed("bad method code size " + codeSize);
        offset(rva, hdrSize + codeSize); // all of the code must be in the file
        return new Body(h, h + hdrSize, codeSize);
    }

    /** Resolves the token of a call/callvirt operand (MethodDef, MemberRef or MethodSpec). */
    Callee callee(int token) throws PatchException {
        int table = token >>> 24, row = token & 0xFFFFFF;
        if (table == METHODSPEC) {
            int m = coded(METHOD_DEF_OR_REF, col(METHODSPEC, row, 0));
            table = m >>> 24;
            row = m & 0xFFFFFF;
        }
        if (table == METHODDEF) {
            return new Callee(str(col(METHODDEF, row, 3)), typeName(ownerOf(row)), returnsVoid(col(METHODDEF, row, 4)));
        }
        if (table != MEMBERREF) throw changed("call operand 0x" + Integer.toHexString(token) + " is not a method");
        int parent = coded(MEMBER_REF_PARENT, col(MEMBERREF, row, 0));
        return new Callee(str(col(MEMBERREF, row, 1)), parentName(parent), returnsVoid(col(MEMBERREF, row, 2)));
    }

    /** Simple name of a MemberRef's parent, as Cecil's DeclaringType.Name gives it. */
    private String parentName(int token) throws PatchException {
        int table = token >>> 24, row = token & 0xFFFFFF;
        switch (table) {
            case TYPEDEF: return typeName(row);
            case TYPEREF: return str(col(TYPEREF, row, 1));
            case METHODDEF: return typeName(ownerOf(row)); // vararg call site
            case TYPESPEC: {
                // GENERICINST (CLASS | VALUETYPE) TypeDefOrRefEncoded ...: name of the generic type
                int[] len = new int[1];
                int p = blob(col(TYPESPEC, row, 0), len);
                if (len[0] < 3 || b[p] != 0x15 || (b[p + 1] != 0x12 && b[p + 1] != 0x11)) return null;
                int[] v = new int[1];
                compressed(p + 2, p + len[0], v);
                int t = coded(TYPEDEF_OR_REF, v[0]);
                if (t >>> 24 == TYPEDEF) return typeName(t & 0xFFFFFF);
                if (t >>> 24 == TYPEREF) return str(col(TYPEREF, t & 0xFFFFFF, 1));
                return null;
            }
            default: return null; // ModuleRef: a global function
        }
    }

    /** True if a method signature's return type is exactly void (Cecil: ReturnType.FullName == "System.Void"). */
    private boolean returnsVoid(int sigIdx) throws PatchException {
        int[] len = new int[1];
        int p = blob(sigIdx, len), end = p + len[0];
        if (len[0] < 3) return false;
        int cc = b[p++] & 0xFF;
        if ((cc & 0x0F) == 0x06) return false; // a field, not a method
        int[] v = new int[1];
        if ((cc & 0x10) != 0) p = compressed(p, end, v); // generic parameter count
        p = compressed(p, end, v);                       // parameter count
        if (p >= end) throw changed("method signature cut off");
        return b[p] == 0x01; // ELEMENT_TYPE_VOID, no custom modifiers
    }

    /** Reads an ECMA compressed unsigned integer at p into v[0]; returns the position after it. */
    private int compressed(int p, int end, int[] v) throws PatchException {
        if (p >= end) throw changed("signature cut off");
        int first = b[p] & 0xFF;
        if ((first & 0x80) == 0) { v[0] = first; return p + 1; }
        if ((first & 0xC0) == 0x80 && p + 2 <= end) { v[0] = (first & 0x3F) << 8 | (b[p + 1] & 0xFF); return p + 2; }
        if ((first & 0xE0) == 0xC0 && p + 4 <= end) {
            v[0] = (first & 0x1F) << 24 | (b[p + 1] & 0xFF) << 16 | (b[p + 2] & 0xFF) << 8 | (b[p + 3] & 0xFF);
            return p + 4;
        }
        throw changed("bad compressed integer in a signature");
    }

    // ---- PE ----

    /** File offset of an RVA, checking that {@code size} bytes from there are in the file (as in Program.cs). */
    int offset(int rva, int size) throws PatchException {
        for (int s = 0; s < nsec; s++) {
            int h = secTable + 40 * s;
            long vsize = s32(h + 8) & 0xFFFFFFFFL, va = s32(h + 12) & 0xFFFFFFFFL;
            long rawSize = s32(h + 16) & 0xFFFFFFFFL, raw = s32(h + 20) & 0xFFFFFFFFL;
            long r = rva & 0xFFFFFFFFL;
            if (r < va || r >= va + Math.max(vsize, rawSize)) continue;
            long off = raw + (r - va);
            if (size < 0 || (r - va) + size > rawSize || off + size > b.length)
                throw changed("RVA 0x" + Integer.toHexString(rva) + " (+" + size + ") is not in the file");
            return (int) off;
        }
        throw changed("RVA 0x" + Integer.toHexString(rva) + " is in no section");
    }

    // ---- bytes ----

    private int u16(int i) throws PatchException {
        if (i < 0 || i > b.length - 2) throw changed("read past the end at " + i);
        return (b[i] & 0xFF) | (b[i + 1] & 0xFF) << 8;
    }

    private int s32(int i) throws PatchException {
        if (i < 0 || i > b.length - 4) throw changed("read past the end at " + i);
        return (b[i] & 0xFF) | (b[i + 1] & 0xFF) << 8 | (b[i + 2] & 0xFF) << 16 | (b[i + 3] & 0xFF) << 24;
    }

    private long s64(int i) throws PatchException {
        return (s32(i) & 0xFFFFFFFFL) | (long) s32(i + 4) << 32;
    }

    private PatchException changed(String msg) {
        return new PatchException(Reason.SOURCE_CHANGED, what + ": " + msg);
    }
}
