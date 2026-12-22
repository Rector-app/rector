package io.github.rector_app.engine;

import java.io.File;
import java.util.List;

/** The installed original app: base.apk and its split APKs (ApplicationInfo.sourceDir / splitSourceDirs). */
public final class Source {
    public final File base;
    public final List<File> splits;
    /** versionCode of the installed original (PackageInfo.getLongVersionCode), or -1 if unknown (cli). */
    public final long versionCode;

    public Source(File base, List<File> splits, long versionCode) {
        this.base = base;
        this.splits = List.copyOf(splits);
        this.versionCode = versionCode;
    }
}
