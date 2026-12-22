package io.github.rector_app.engine.asm;

import io.github.rector_app.engine.PatchException;
import io.github.rector_app.engine.PatchException.Reason;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;

/**
 * A .NET for Android assembly store, lib/&lt;abi&gt;/libassembly-store.so: a stub ELF library whose
 * section "payload" holds the XABA store (v2/v3). Read and rebuilt as tools/xaba.py and
 * tools/xaba_pack.py do.
 *
 * XABA: header {"XABA", u32 version, u32 entryCount, u32 indexEntryCount, u32 indexSize}, the hash
 * index (kept as it is), entryCount descriptors of 7 u32 {mappingIndex, dataOffset, dataSize,
 * debugOffset, debugSize, configOffset, configSize}, entryCount names {u32 length, UTF-8}, then the
 * data. Offsets are relative to the payload.
 *
 * The runtime finds the payload through the section headers; no loaded segment covers it. So a
 * rebuild only rewrites data offsets/sizes, the payload's section size and the section header
 * table's offset. Every layout assumption that rebuild relies on is checked here.
 */
final class AssemblyStore {
    private static final int SHT_NOBITS = 8;
    private static final int DESC_SIZE = 28;

    /** For messages: the APK path of the store. */
    final String path;
    private final byte[] file;
    private final boolean elf64;
    private final int shoff, shentsize, shnum, payloadSh;
    /** File offset and size of the payload section. */
    private final int poff, psize;
    final int version;
    private final int count, descOff, metaEnd;
    private final String[] names;
    private final int[] dataOff, dataSize;
    /** Descriptor indices in data order (checked to be back to back, from metaEnd to the payload's end). */
    private final Integer[] order;

    private AssemblyStore(String path, byte[] f) throws PatchException {
        this.path = path;
        this.file = f;
        // ---- ELF ----
        if (f.length < 52 || f[0] != 0x7F || f[1] != 'E' || f[2] != 'L' || f[3] != 'F')
            throw changed("not an ELF file");
        if (f[4] != 1 && f[4] != 2) throw changed("unknown ELF class " + f[4]);
        elf64 = f[4] == 2;
        if (f[5] != 1) throw changed("not a little-endian ELF file");
        if (elf64 && f.length < 64) throw damaged("ELF header cut off");
        long sho = elf64 ? u64(f, 0x28) : u32(f, 0x20);
        long pho = elf64 ? u64(f, 0x20) : u32(f, 0x1C);
        int phentsize = u16(f, elf64 ? 0x36 : 0x2A), phnum = u16(f, elf64 ? 0x38 : 0x2C);
        shentsize = u16(f, elf64 ? 0x3A : 0x2E);
        shnum = u16(f, elf64 ? 0x3C : 0x30);
        int shstrndx = u16(f, elf64 ? 0x3E : 0x32);
        if (shentsize != (elf64 ? 64 : 40)) throw changed("unexpected section header size " + shentsize);
        if (shnum == 0 || shstrndx >= shnum) throw changed("no usable section table (count " + shnum + ", names " + shstrndx + ")");
        if (sho == 0) throw changed("no section table");
        if (sho + (long) shnum * shentsize > f.length)
            throw damaged("section table at " + sho + " is past the end of the file (" + f.length + " bytes)");
        shoff = (int) sho;
        if (shoff + shnum * shentsize != f.length)
            throw changed("data after the section table (" + (f.length - shoff - shnum * shentsize) + " bytes)");
        long strOff = shOffset(shstrndx), strSize = shSize(shstrndx);
        if (strOff + strSize > f.length) throw damaged("section name table past the end of the file");
        int found = -1;
        for (int i = 1; i < shnum; i++) {
            if (secNameIs(i, (int) strOff, (int) strSize, "payload")) {
                if (found >= 0) throw changed("two payload sections");
                found = i;
            }
        }
        if (found < 0) throw changed("no payload section");
        payloadSh = found;
        long po = shOffset(found), ps = shSize(found);
        if (ps < 20 || po + ps > shoff)
            throw (po + ps > f.length ? damaged("payload past the end of the file") : changed("payload not before the section table"));
        if (po < (elf64 ? 64 : 52)) throw changed("payload overlaps the ELF header");
        poff = (int) po;
        psize = (int) ps;
        // the rebuild keeps [0, poff) and writes the section table right after the payload:
        // nothing else may live from poff on
        for (int i = poff + psize; i < shoff; i++)
            if (f[i] != 0) throw changed("unknown data between the payload and the section table");
        for (int i = 1; i < shnum; i++) {
            if (i == payloadSh || u32(f, shoff + i * shentsize + 4) == SHT_NOBITS) continue;
            if (shSize(i) > 0 && shOffset(i) + shSize(i) > poff)
                throw changed("section " + i + " lies after the payload start");
        }
        if (phnum > 0) {
            if (phentsize != (elf64 ? 56 : 32)) throw changed("unexpected program header size " + phentsize);
            if (pho <= 0 || pho + (long) phnum * phentsize > poff) throw changed("program headers not before the payload");
            for (int i = 0; i < phnum; i++) {
                int h = (int) pho + i * phentsize;
                long o = elf64 ? u64(f, h + 8) : u32(f, h + 4);
                long sz = elf64 ? u64(f, h + 32) : u32(f, h + 16);
                if (sz > 0 && o + sz > poff) throw changed("a segment covers the payload (it would move)");
            }
        }

        // ---- XABA ----
        int p = poff;
        if (f[p] != 'X' || f[p + 1] != 'A' || f[p + 2] != 'B' || f[p + 3] != 'A') throw changed("payload is not an XABA store");
        version = (int) u32(f, p + 4);
        int format = version & 0xFFFF;
        boolean is64 = (version & 0x80000000) != 0;
        if (format != 2 && format != 3)
            throw changed("XABA format " + format + " (version 0x" + Integer.toHexString(version) + "); this patcher knows 2 and 3");
        if (is64 != elf64) throw changed("XABA " + (is64 ? "64" : "32") + "-bit store in an ELF" + (elf64 ? "64" : "32") + " file");
        long n = u32(f, p + 8), nidx = u32(f, p + 12), idxSize = u32(f, p + 16);
        // index entry: hash (u64 or u32), u32 descriptor index, and in v3 a u8 "ignore" flag
        long entry = (is64 ? 8 : 4) + 4 + (format == 3 ? 1 : 0);
        if (idxSize != nidx * entry)
            throw changed("XABA index size " + idxSize + " is not " + nidx + " x " + entry);
        if (n == 0 || 20 + idxSize + n * DESC_SIZE > psize) throw damaged("XABA descriptors past the end of the payload (" + n + " entries)");
        count = (int) n;
        descOff = 20 + (int) idxSize;
        int o = descOff + count * DESC_SIZE;
        names = new String[count];
        for (int i = 0; i < count; i++) {
            if (o + 4 > psize) throw damaged("XABA names cut off");
            long ln = u32(f, p + o);
            if (ln > psize - o - 4) throw damaged("XABA name " + i + " past the end of the payload");
            names[i] = new String(f, p + o + 4, (int) ln, StandardCharsets.UTF_8);
            o += 4 + (int) ln;
        }
        metaEnd = o;
        dataOff = new int[count];
        dataSize = new int[count];
        for (int i = 0; i < count; i++) {
            int d = p + descOff + i * DESC_SIZE;
            long off = u32(f, d + 4), size = u32(f, d + 8);
            if (u32(f, d + 16) != 0 || u32(f, d + 24) != 0)
                throw changed(names[i] + " has debug or config data (not supported)");
            if (off < metaEnd || off + size > psize) throw damaged(names[i] + ": data outside the payload");
            dataOff[i] = (int) off;
            dataSize[i] = (int) size;
        }
        order = new Integer[count];
        for (int i = 0; i < count; i++) order[i] = i;
        Arrays.sort(order, Comparator.comparingInt(i -> dataOff[i]));
        int at = metaEnd;
        for (Integer i : order) {
            if (dataOff[i] != at)
                throw changed("unexpected layout: " + names[i] + " starts at " + dataOff[i] + ", expected " + at);
            at += dataSize[i];
        }
        if (at != psize) throw changed("unexpected layout: " + (psize - at) + " bytes after the last assembly");
    }

    static AssemblyStore parse(String path, byte[] file) throws PatchException {
        return new AssemblyStore(path, file);
    }

    int count() { return count; }
    String name(int i) { return names[i]; }
    int dataSize(int i) { return dataSize[i]; }
    /** Absolute offset of entry i's data in {@link #bytes()}. */
    int dataStart(int i) { return poff + dataOff[i]; }
    byte[] bytes() { return file; }
    boolean elf64() { return elf64; }
    int payloadSize() { return psize; }

    /** The descriptor's 7 u32 as stored (for comparing two stores). */
    long descriptorField(int i, int field) { return u32(file, poff + descOff + i * DESC_SIZE + 4 * field); }

    /** Index of the assembly named {@code name} or {@code name + ".dll"}; -1 if absent. */
    int find(String name) throws PatchException {
        int hit = -1;
        for (int i = 0; i < count; i++) {
            String s = names[i].endsWith(".dll") ? names[i].substring(0, names[i].length() - 4) : names[i];
            if (s.equals(name)) {
                if (hit >= 0) throw changed(name + " is in the store twice");
                hit = i;
            }
        }
        return hit;
    }

    /**
     * Writes the store with entry {@code index}'s data replaced, in one pass: [0, payload) with the
     * new section table offset, the payload with rewritten descriptors and the data in the original
     * order, zero padding to 8, then the section table with the new payload size.
     */
    void write(File out, int index, byte[] data) throws IOException {
        long delta = (long) data.length - dataSize[index];
        long newPsize = psize + delta;
        if (newPsize > Integer.MAX_VALUE - 1024) throw new IOException("assembly store too large");
        int pad = (int) (-(poff + newPsize) & 7);
        long newShoff = poff + newPsize + pad;
        if (!elf64 && newShoff > 0xFFFFFFFFL) throw new IOException("assembly store too large for ELF32");

        try (OutputStream o = new BufferedOutputStream(new FileOutputStream(out), 1 << 16)) {
            byte[] head = Arrays.copyOf(file, poff);
            if (elf64) put64(head, 0x28, newShoff); else put32(head, 0x20, newShoff);
            o.write(head);

            // XABA header + index unchanged, then the descriptors with new offsets/sizes
            o.write(file, poff, descOff);
            int[] off = new int[count], size = new int[count];
            int at = metaEnd;
            for (Integer i : order) {
                off[i] = at;
                size[i] = i == index ? data.length : dataSize[i];
                at += size[i];
            }
            byte[] desc = Arrays.copyOfRange(file, poff + descOff, poff + descOff + count * DESC_SIZE);
            for (int i = 0; i < count; i++) {
                put32(desc, i * DESC_SIZE + 4, off[i]);
                put32(desc, i * DESC_SIZE + 8, size[i]);
            }
            o.write(desc);
            int namesStart = descOff + count * DESC_SIZE;
            o.write(file, poff + namesStart, metaEnd - namesStart);
            for (Integer i : order) {
                if (i == index) o.write(data);
                else o.write(file, poff + dataOff[i], dataSize[i]);
            }
            o.write(new byte[pad]);

            byte[] sh = Arrays.copyOfRange(file, shoff, shoff + shnum * shentsize);
            int s = payloadSh * shentsize;
            if (elf64) put64(sh, s + 32, newPsize); else put32(sh, s + 20, newPsize);
            o.write(sh);
        }
    }

    // ---- helpers ----

    private long shOffset(int i) { int h = shoff + i * shentsize; return elf64 ? u64(file, h + 24) : u32(file, h + 16); }
    private long shSize(int i) { int h = shoff + i * shentsize; return elf64 ? u64(file, h + 32) : u32(file, h + 20); }

    private boolean secNameIs(int i, int strOff, int strSize, String want) {
        long nameOff = u32(file, shoff + i * shentsize);
        if (nameOff + want.length() >= strSize) return false;
        int at = strOff + (int) nameOff;
        for (int k = 0; k < want.length(); k++) if (file[at + k] != want.charAt(k)) return false;
        return file[at + want.length()] == 0;
    }

    private PatchException changed(String what) {
        return new PatchException(Reason.SOURCE_CHANGED, path + ": " + what);
    }

    private PatchException damaged(String what) {
        return new PatchException(Reason.BAD_SOURCE, path + " is damaged: " + what);
    }

    static int u16(byte[] b, int i) { return (b[i] & 0xFF) | (b[i + 1] & 0xFF) << 8; }

    static long u32(byte[] b, int i) {
        return ((b[i] & 0xFF) | (b[i + 1] & 0xFF) << 8 | (b[i + 2] & 0xFF) << 16 | (long) (b[i + 3] & 0xFF) << 24);
    }

    /** u64 that must fit in an int-sized file; larger values become Long.MAX_VALUE so range checks fail. */
    private static long u64(byte[] b, int i) {
        long hi = u32(b, i + 4);
        return hi != 0 ? Long.MAX_VALUE / 4 : u32(b, i);
    }

    static void put32(byte[] b, int i, long v) {
        b[i] = (byte) v; b[i + 1] = (byte) (v >>> 8); b[i + 2] = (byte) (v >>> 16); b[i + 3] = (byte) (v >>> 24);
    }

    private static void put64(byte[] b, int i, long v) { put32(b, i, v); put32(b, i + 4, v >>> 32); }
}
