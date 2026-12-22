package io.github.rector_app.engine.asm;

import io.github.rector_app.engine.PatchContext;
import io.github.rector_app.engine.PatchException;
import io.github.rector_app.engine.PatchException.Reason;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DataFormatException;

/**
 * The .NET patch (tools/ilpatch/Program.cs, in Java and without Cecil): App.SwitchUser no longer waits
 * for UpdateUserAccount (2-3 network round trips on the main thread at every start). Two same-size
 * byte edits in Magister.UI.dll inside every lib/<abi>/libassembly-store.so.
 */
public final class AssemblyPatcher {
    private static final String DLL = "Magister.UI";

    private AssemblyPatcher() { }

    public static void apply(PatchContext ctx) throws PatchException, IOException {
        int n = 0;
        for (String path : ctx.paths()) {
            if (!path.startsWith("lib/") || !path.endsWith("/libassembly-store.so")) continue;
            byte[] file = ctx.read(path);
            AssemblyStore store = AssemblyStore.parse(path, file);
            int i = store.find(DLL);
            if (i < 0) throw new PatchException(Reason.SOURCE_CHANGED, DLL + ".dll not in " + path);
            byte[] blob = java.util.Arrays.copyOfRange(file, store.dataStart(i), store.dataStart(i) + store.dataSize(i));
            byte[] patched;
            if (blob.length >= 12 && blob[0] == 'X' && blob[1] == 'A' && blob[2] == 'L' && blob[3] == 'Z') {
                int len = (int) AssemblyStore.u32(blob, 8);
                byte[] dll;
                try {
                    dll = Lz4.decompress(blob, 12, blob.length - 12, len);
                } catch (DataFormatException e) {
                    throw new PatchException(Reason.BAD_SOURCE, DLL + ": damaged LZ4 data", e);
                }
                patchDll(dll);
                byte[] c = Lz4.compress(dll);
                patched = new byte[12 + c.length];
                System.arraycopy(blob, 0, patched, 0, 12);       // same magic, descriptor index, length
                System.arraycopy(c, 0, patched, 12, c.length);
            } else {
                patched = blob.clone();
                patchDll(patched);
            }
            file = null;
            File out = new File(ctx.workDir, "store-" + (n++) + ".so");
            store.write(out, i, patched);
            ctx.put(path, out, true);
            ctx.log(path + ": " + DLL + " patched (SwitchUser no longer waits for the account update)");
            ctx.checkCancelled();
        }
        if (n == 0) throw new PatchException(Reason.SOURCE_CHANGED, "no libassembly-store.so in the app");
    }

    /** The two edits, after checking every assumption Program.cs checks. */
    static void patchDll(byte[] dll) throws PatchException {
        ClrMetadata md = ClrMetadata.read(dll, DLL);
        int app = md.topLevelType("Magister.UI", "App");
        int sm = md.nestedTypeStartingWith(app, "<SwitchUser>");
        ClrMetadata.Body body = md.body(md.method(sm, "MoveNext"));
        List<int[]> ins = decode(dll, body);   // {offset, opcode (0xFExx for two-byte), operand offset}

        int update = -1;
        for (int k = 0; k < ins.size(); k++) {
            if (!isCall(ins.get(k))) continue;
            ClrMetadata.Callee c = md.callee(token(dll, ins.get(k)));
            if (c.name.equals("UpdateUserAccount") && "IUserAccountsProvider".equals(c.owner)) {
                if (update >= 0) throw changed("UpdateUserAccount called twice in SwitchUser");
                update = k;
            }
        }
        if (update < 0) throw changed("no UpdateUserAccount call in SwitchUser");
        int isc = -1;
        for (int k = update + 1; k < ins.size() && isc < 0; k++)
            if (isCall(ins.get(k)) && md.callee(token(dll, ins.get(k))).name.equals("get_IsCompleted")) isc = k;
        // the awaiter check belongs to this call only if it follows within a few instructions
        // (14 in 2.11.1: HandleException, GetAwaiter, stloc, ldloca…); further on it is another await
        if (isc < 0 || isc - update > 20 || isc + 1 >= ins.size())
            throw changed("no get_IsCompleted right after UpdateUserAccount (already patched?)");
        int[] br = ins.get(isc + 1);
        int target;
        if (br[1] == 0x2D) target = br[0] + 2 + dll[br[2]];                                   // brtrue.s
        else if (br[1] == 0x3A) target = br[0] + 5 + (int) AssemblyStore.u32(dll, br[2]);   // brtrue
        else throw changed("expected brtrue after get_IsCompleted");
        if (!isLdloca(ins.get(isc - 1))) throw changed("expected ldloca before get_IsCompleted");
        int cont = -1;                                       // target is a file offset, like ins[k][0]
        for (int k = 0; k < ins.size(); k++) if (ins.get(k)[0] == target) { cont = k; break; }
        if (cont < 0 || cont + 1 >= ins.size() || !isLdloca(ins.get(cont))) throw changed("branch target is not ldloca");
        int[] gr = ins.get(cont + 1);
        ClrMetadata.Callee g = isCall(gr) ? md.callee(token(dll, gr)) : null;
        if (g == null || !g.name.equals("GetResult") || !g.returnsVoid) throw changed("expected void GetResult after the branch");

        write(dll, ins.get(isc)[0], new byte[] { 0x26, 0x17, 0, 0, 0 });   // pop; ldc.i4.1; nop x3
        write(dll, gr[0], new byte[] { 0x26, 0, 0, 0, 0 });                // pop; nop x4
    }

    private static void write(byte[] dll, int at, byte[] repl) { System.arraycopy(repl, 0, dll, at, 5); }

    private static boolean isCall(int[] i) { return i[1] == 0x28 || i[1] == 0x6F; }
    private static boolean isLdloca(int[] i) { return i[1] == 0x12 || i[1] == 0xFE0D; }
    private static int token(byte[] b, int[] i) { return (int) AssemblyStore.u32(b, i[2]); }

    private static PatchException changed(String m) { return new PatchException(Reason.SOURCE_CHANGED, DLL + ": " + m); }

    /** Decodes the IL stream: {file offset, opcode (0xFExx for two-byte ones), operand file offset}. */
    private static List<int[]> decode(byte[] b, ClrMetadata.Body body) throws PatchException {
        List<int[]> out = new ArrayList<>();
        int p = body.code, end = body.code + body.codeSize;
        while (p < end) {
            int start = p, op = b[p++] & 0xFF, size;
            if (op == 0xFE) {
                int op2 = b[p++] & 0xFF;
                op = 0xFE00 | op2;
                switch (op2) {
                    case 0x06: case 0x07: case 0x15: case 0x16: case 0x1C: size = 4; break;
                    case 0x09: case 0x0A: case 0x0B: case 0x0C: case 0x0D: case 0x0E: size = 2; break;
                    case 0x12: case 0x19: size = 1; break;
                    default: size = 0;
                }
            } else if (op == 0x45) {
                size = 4 + 4 * (int) AssemblyStore.u32(b, p);
            } else {
                size = oneByteOperand(op);
            }
            out.add(new int[] { start, op, p });
            p += size;
        }
        if (p != end) throw changed("IL decoding ran past the method");
        return out;
    }

    private static int oneByteOperand(int op) {
        if (op >= 0x0E && op <= 0x13) return 1;          // ldarg.s … stloc.s
        if (op == 0x1F || op == 0xDE) return 1;          // ldc.i4.s, leave.s
        if (op >= 0x2B && op <= 0x37) return 1;          // short branches
        if (op >= 0x38 && op <= 0x44) return 4;          // long branches
        switch (op) {
            case 0x21: case 0x23: return 8;              // ldc.i8, ldc.r8
            case 0x20: case 0x22: case 0x27: case 0x28: case 0x29: case 0x6F: case 0x70: case 0x71:
            case 0x72: case 0x73: case 0x74: case 0x75: case 0x79: case 0x7B: case 0x7C: case 0x7D:
            case 0x7E: case 0x7F: case 0x80: case 0x81: case 0x8C: case 0x8D: case 0x8F: case 0xA3:
            case 0xA4: case 0xA5: case 0xC2: case 0xC6: case 0xD0: case 0xDD:
                return 4;
            default: return 0;
        }
    }
}
