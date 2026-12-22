package io.github.rector_app.cli;

import io.github.rector_app.engine.Bundle;
import io.github.rector_app.engine.PatchException;
import io.github.rector_app.engine.Patcher;
import io.github.rector_app.engine.Progress;
import io.github.rector_app.engine.SigningKey;
import io.github.rector_app.engine.Source;
import io.github.rector_app.engine.sign.Keys;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs the patch engine on a PC, for testing:
 *   Main --base base.apk [--split s.apk]... --bundle bundle.zip --key key.p12 [--keypass pw] --out out.apk [--version-code 654]
 * A missing key file is created.
 */
public final class Main {
    public static void main(String[] args) throws Exception {
        File base = null, bundle = null, key = null, out = null;
        List<File> splits = new ArrayList<>();
        String pass = "rector";
        long vc = -1;
        for (int i = 0; i < args.length; i++) {
            String a = args[i], v = i + 1 < args.length ? args[i + 1] : null;
            switch (a) {
                case "--base": base = new File(v); i++; break;
                case "--split": splits.add(new File(v)); i++; break;
                case "--bundle": bundle = new File(v); i++; break;
                case "--key": key = new File(v); i++; break;
                case "--keypass": pass = v; i++; break;
                case "--out": out = new File(v); i++; break;
                case "--version-code": vc = Long.parseLong(v); i++; break;
                default: System.err.println("unknown argument " + a); System.exit(2);
            }
        }
        if (base == null || bundle == null || key == null || out == null) {
            System.err.println("usage: --base base.apk [--split s.apk]... --bundle bundle.zip --key key.p12 [--keypass pw] --out out.apk [--version-code n]");
            System.exit(2);
        }
        SigningKey sk;
        if (key.exists()) {
            try (InputStream in = new FileInputStream(key)) { sk = Keys.load(in, pass.toCharArray()); }
        } else {
            sk = Keys.generate();
            try (OutputStream o = new FileOutputStream(key)) { Keys.save(sk, pass.toCharArray(), o); }
            System.out.println("new key: " + key);
        }
        Bundle b = Bundle.open(bundle);
        AwtArt art = new AwtArt(b.require("art/mark.png"));
        File work = new File(out.getAbsoluteFile().getParentFile(), "rector-work");
        delete(work);
        work.mkdirs();
        long t0 = System.nanoTime();
        Progress p = new Progress() {
            @Override public void step(int index, Patcher.Step step) { System.out.printf("%6.1fs [%d/%d] %s%n", s(t0), index + 1, Patcher.STEPS.length, step); }
            @Override public void detail(String m) { System.out.printf("%6.1fs       %s%n", s(t0), m); }
            @Override public boolean cancelled() { return false; }
        };
        try {
            Patcher.patch(new Source(base, splits, vc), b, art, sk, work, out, p);
            System.out.printf("%6.1fs done: %s (%d KB), peak heap ~%d MB%n", s(t0), out, out.length() / 1024,
                    (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) >> 20);
        } catch (PatchException e) {
            System.err.println("FAILED (" + e.reason + "): " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        } finally {
            delete(work);
        }
    }

    private static double s(long t0) { return (System.nanoTime() - t0) / 1e9; }

    private static void delete(File f) {
        File[] c = f.listFiles();
        if (c != null) for (File x : c) delete(x);
        f.delete();
    }
}
