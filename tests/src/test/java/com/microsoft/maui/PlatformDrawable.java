package com.microsoft.maui;

/** Stand-in for MAUI's drawable: only the names Theme.mauiShape looks for. */
public class PlatformDrawable extends android.graphics.drawable.PaintDrawable {
    public static class Style { int paintType, solidColor; }
    private final Style backgroundStyle = new Style(), borderStyle = new Style();

    public void setSolidBackground(int c) { backgroundStyle.paintType = 1; backgroundStyle.solidColor = c; }
    public void setSolidBorder(int c) { borderStyle.paintType = 1; borderStyle.solidColor = c; }
    public int fill() { return backgroundStyle.solidColor; }
    public int line() { return borderStyle.solidColor; }
}
