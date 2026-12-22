package io.github.rector_app.engine.asm;

import java.util.Arrays;
import java.util.zip.DataFormatException;

/**
 * LZ4 block format (no frame), as .NET for Android stores compressed assemblies (XALZ entries).
 * The runtime inflates them with LZ4_decompress_safe, so {@link #compress} keeps to the format's
 * end rules: the last 5 bytes are literals and no match starts in the last 12 bytes.
 */
public final class Lz4 {
    private static final int MIN_MATCH = 4;
    private static final int LAST_LITERALS = 5;
    private static final int MF_LIMIT = 12;
    private static final int MAX_OFFSET = 65535;
    private static final int HASH_LOG = 16;
    /** Misses before the search step grows (as in the reference compressor). */
    private static final int SKIP_TRIGGER = 6;

    private Lz4() { }

    /**
     * Inflates one block that must yield exactly {@code outLen} bytes and use all {@code len} input
     * bytes. Every length and offset is checked, so damaged input gives an exception, not garbage.
     */
    public static byte[] decompress(byte[] src, int off, int len, int outLen) throws DataFormatException {
        if (off < 0 || len < 0 || off > src.length - len || outLen < 0)
            throw new DataFormatException("LZ4: bad arguments");
        byte[] dst = new byte[outLen];
        int ip = off, end = off + len, op = 0;
        while (true) {
            if (ip >= end) throw new DataFormatException("LZ4: input ends inside a sequence at " + (ip - off));
            int token = src[ip++] & 0xFF;
            int lit = token >>> 4;
            if (lit == 15) {
                int b;
                do {
                    if (ip >= end) throw new DataFormatException("LZ4: input ends in a literal length");
                    b = src[ip++] & 0xFF;
                    lit += b;
                    if (lit > outLen) throw new DataFormatException("LZ4: literal run longer than the output");
                } while (b == 255);
            }
            if (lit > end - ip) throw new DataFormatException("LZ4: literal run past the end of the input");
            if (lit > outLen - op) throw new DataFormatException("LZ4: literal run past the end of the output");
            System.arraycopy(src, ip, dst, op, lit);
            ip += lit;
            op += lit;
            if (ip == end) break; // the last sequence has literals only
            if (end - ip < 2) throw new DataFormatException("LZ4: input ends in a match offset");
            int offset = (src[ip] & 0xFF) | (src[ip + 1] & 0xFF) << 8;
            ip += 2;
            if (offset == 0 || offset > op) throw new DataFormatException("LZ4: bad match offset " + offset + " at output " + op);
            int ml = token & 15;
            if (ml == 15) {
                int b;
                do {
                    if (ip >= end) throw new DataFormatException("LZ4: input ends in a match length");
                    b = src[ip++] & 0xFF;
                    ml += b;
                    if (ml > outLen) throw new DataFormatException("LZ4: match longer than the output");
                } while (b == 255);
            }
            ml += MIN_MATCH;
            if (ml > outLen - op) throw new DataFormatException("LZ4: match past the end of the output");
            int from = op - offset;
            if (offset >= ml) {
                System.arraycopy(dst, from, dst, op, ml);
                op += ml;
            } else {
                // overlapping copy (a repeated pattern): must go byte by byte
                for (int k = 0; k < ml; k++) dst[op++] = dst[from + k];
            }
        }
        if (op != outLen) throw new DataFormatException("LZ4: got " + op + " bytes, expected " + outLen);
        return dst;
    }

    /** Greedy single-hash compressor, like LZ4's default ("fast") mode. Deterministic. */
    public static byte[] compress(byte[] src) {
        int n = src.length;
        byte[] dst = new byte[n + n / 255 + 16]; // LZ4_COMPRESSBOUND
        int op = 0, anchor = 0;
        if (n >= MF_LIMIT + 1) {
            int[] table = new int[1 << HASH_LOG];
            Arrays.fill(table, -1);
            int mfLimit = n - MF_LIMIT;         // last position where a match may start
            int matchEnd = n - LAST_LITERALS;   // a match must end at or before this
            int ip = 0, misses = 0;
            while (ip <= mfLimit) {
                int seq = read32(src, ip);
                int h = (seq * -1640531535) >>> (32 - HASH_LOG); // 2654435761, Knuth's multiplier
                int ref = table[h];
                table[h] = ip;
                if (ref < 0 || ip - ref > MAX_OFFSET || read32(src, ref) != seq) {
                    ip += 1 + (misses++ >>> SKIP_TRIGGER);
                    continue;
                }
                misses = 0;
                // grow the match backwards over pending literals, then forwards
                while (ip > anchor && ref > 0 && src[ip - 1] == src[ref - 1]) { ip--; ref--; }
                int len = MIN_MATCH;
                while (ip + len < matchEnd && src[ip + len] == src[ref + len]) len++;
                op = sequence(src, anchor, ip - anchor, dst, op, ip - ref, len);
                ip += len;
                anchor = ip;
                if (ip - 2 >= 0 && ip - 2 <= mfLimit) {
                    // remember a position inside the match: cheap and helps the next search
                    table[(read32(src, ip - 2) * -1640531535) >>> (32 - HASH_LOG)] = ip - 2;
                }
            }
        }
        // last literals
        int lit = n - anchor;
        int tokenPos = op++;
        dst[tokenPos] = (byte) (Math.min(lit, 15) << 4);
        op = length(dst, op, lit);
        System.arraycopy(src, anchor, dst, op, lit);
        op += lit;
        return Arrays.copyOf(dst, op);
    }

    private static int sequence(byte[] src, int litFrom, int lit, byte[] dst, int op, int offset, int len) {
        int tokenPos = op++;
        int ml = len - MIN_MATCH;
        dst[tokenPos] = (byte) (Math.min(lit, 15) << 4 | Math.min(ml, 15));
        op = length(dst, op, lit);
        System.arraycopy(src, litFrom, dst, op, lit);
        op += lit;
        dst[op++] = (byte) offset;
        dst[op++] = (byte) (offset >>> 8);
        return length(dst, op, ml);
    }

    /** Extra length bytes for a token field that holds 15. */
    private static int length(byte[] dst, int op, int v) {
        if (v < 15) return op;
        v -= 15;
        while (v >= 255) { dst[op++] = (byte) 255; v -= 255; }
        dst[op++] = (byte) v;
        return op;
    }

    private static int read32(byte[] b, int i) {
        return (b[i] & 0xFF) | (b[i + 1] & 0xFF) << 8 | (b[i + 2] & 0xFF) << 16 | (b[i + 3] & 0xFF) << 24;
    }
}
