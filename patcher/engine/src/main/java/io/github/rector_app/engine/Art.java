package io.github.rector_app.engine;

import java.io.IOException;

/**
 * Draws Rector's launcher icon and splash images. Platform-specific (Android Bitmap on the phone,
 * java.awt in the cli), so the engine stays free of graphics APIs.
 *
 * Every image is built from the bundle's master mark ({@code art/mark.png}: 1024x1024, transparent,
 * a white "R" with an orange dot whose cap height is {@link #MARK_CAP} of the canvas), scaled with
 * good filtering, plus Rector blue {@link #BLUE}. This reproduces tools/rector_icon.py.
 */
public interface Art {
    int BLUE = 0xFF1F97F9;
    /** Cap height of the R in the master mark, as a fraction of the 1024 canvas. */
    double MARK_CAP = 0.42;

    enum Kind {
        /** Adaptive icon background: plain blue, w x h. */
        BACKGROUND,
        /** Adaptive icon foreground: transparent, the mark centred with cap height 0.31 of min(w,h). */
        FOREGROUND,
        /** Splash image: blue, the mark centred with cap height 0.42 of min(w,h). */
        SPLASH,
        /** Legacy (pre-API 26) icon: the original's alpha shape filled blue, the mark with cap height 0.40 of min(w,h). */
        LEGACY
    }

    /**
     * @param original the PNG being replaced (needed for LEGACY's alpha shape; its size is w x h)
     * @return PNG bytes of exactly w x h pixels
     */
    byte[] render(Kind kind, int w, int h, byte[] original) throws IOException;
}
