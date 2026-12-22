package io.github.rector_app.engine;

import java.io.File;

/**
 * Runs a whole patch: original app (base + splits) + bundle -> signed APK of the patched app.
 * The output file only appears when everything succeeded.
 */
public final class Patcher {
    /** Version of this engine/patcher; a bundle's minPatcher must not exceed it. */
    public static final int VERSION = 2;       // 2: activity-alias launcher entries (icon colours)

    /** The steps, in order, as the UI shows them. */
    public enum Step {
        CHECK,      // check the original app (package, signer, version) and the bundle
        MERGE,      // read base + splits into one APK
        CODE,       // .NET assembly store patch + dex hooks + our dex
        RESOURCES,  // our resources, icons, JS files
        MANIFEST,   // package name, components, settings
        SIGN,       // write, align, sign, verify
    }

    public static final Step[] STEPS = Step.values();

    private Patcher() { }

    /**
     * @param workDir empty scratch directory (deleted by the caller afterwards)
     * @param out     where the signed APK goes; written atomically at the end
     */
    public static void patch(Source source, Bundle bundle, Art art, SigningKey key,
                             File workDir, File out, Progress progress) throws PatchException {
        if (bundle.minPatcher > VERSION)
            throw new PatchException(PatchException.Reason.BAD_BUNDLE, "bundle needs patcher " + bundle.minPatcher);
        PatchContext ctx = new PatchContext(source, bundle, art, progress, workDir);
        try {
            step(ctx, Step.CHECK);
            io.github.rector_app.engine.res.SourceCheck.check(ctx);

            step(ctx, Step.MERGE);
            ctx.apk = io.github.rector_app.engine.res.SplitMerger.merge(ctx);

            step(ctx, Step.CODE);
            io.github.rector_app.engine.asm.AssemblyPatcher.apply(ctx);
            ctx.checkCancelled();
            io.github.rector_app.engine.dex.DexPatcher.apply(ctx);

            step(ctx, Step.RESOURCES);
            io.github.rector_app.engine.res.ResourcePatcher.apply(ctx);
            for (String p : bundle.list("assets/mod/")) ctx.put(p, bundle.require(p), false);

            step(ctx, Step.MANIFEST);
            io.github.rector_app.engine.manifest.ManifestPatcher.apply(ctx);

            step(ctx, Step.SIGN);
            io.github.rector_app.engine.sign.ApkOutput.write(ctx, key, out);
        } catch (PatchException e) {
            throw e;
        } catch (OutOfMemoryError e) {
            throw new PatchException(PatchException.Reason.NO_SPACE, "out of memory", e);
        } catch (java.io.IOException e) {
            String m = String.valueOf(e.getMessage());
            boolean space = m.contains("ENOSPC") || m.toLowerCase().contains("no space");
            throw new PatchException(space ? PatchException.Reason.NO_SPACE : PatchException.Reason.INTERNAL, e.toString(), e);
        } catch (RuntimeException e) {
            throw new PatchException(PatchException.Reason.INTERNAL, e.toString(), e);
        } finally {
            if (ctx.apk != null) try { ctx.apk.close(); } catch (Exception ignored) { }
        }
    }

    private static void step(PatchContext ctx, Step s) throws PatchException.Cancelled {
        ctx.checkCancelled();
        ctx.progress.step(s.ordinal(), s);
    }
}
