package me.print.print;

import android.graphics.Bitmap;

/**
 * Calibrated 9-step print density control matching Epson's LCD Density screen:
 *   Manual steps: -4, -3, -2, -1, 0 (±0), +1, +2, +3, +4
 *   Quick presets: Low (-2), Standard (0), High (+2)
 *
 * Applies a pure-white/pure-black-preserving gamma curve during raster encoding so
 * lighter settings save ink without graying highlights and darker settings thicken
 * text/graphics without turning paper background gray.
 */
public final class PrintDensityHelper {
    public static final int MIN_LEVEL = -4;
    public static final int MAX_LEVEL = 4;

    public static final int PRESET_LOW = -2;
    public static final int PRESET_STANDARD = 0;
    public static final int PRESET_HIGH = 2;

    private PrintDensityHelper() {}

    public static int clamp(int level) {
        if (level < MIN_LEVEL) return MIN_LEVEL;
        if (level > MAX_LEVEL) return MAX_LEVEL;
        return level;
    }

    public static String formatValue(int level) {
        int v = clamp(level);
        if (v == 0) return "±0";
        return v > 0 ? ("+" + v) : String.valueOf(v);
    }

    public static String formatRowSummary(int level) {
        int v = clamp(level);
        if (v == PRESET_LOW) return "Low (-2)";
        if (v == PRESET_STANDARD) return "Standard (±0)";
        if (v == PRESET_HIGH) return "High (+2)";
        return "Manual (" + formatValue(v) + ")";
    }

    /**
     * Returns the gamma exponent for the given density step:
     *   - level = 0  -> 1.00 (no change)
     *   - level > 0  -> >1.0 (darker, heavier ink; +4 -> 1.88)
     *   - level < 0  -> <1.0 (lighter, ink-saving; -4 -> ~0.53)
     */
    public static double gammaForLevel(int level) {
        int v = clamp(level);
        if (v == 0) return 1.0;
        if (v > 0) return 1.0 + v * 0.22;
        return 1.0 / (1.0 + (-v) * 0.22);
    }

    /**
     * Pure-Java 256-entry lookup table mapping input channel [0..255] -> output [0..255].
     * Always preserves 0 -> 0 and 255 -> 255.
     */
    public static int[] buildLut(int level) {
        int[] lut = new int[256];
        int v = clamp(level);
        if (v == 0) {
            for (int i = 0; i < 256; i++) lut[i] = i;
            return lut;
        }
        double gamma = gammaForLevel(v);
        lut[0] = 0;
        lut[255] = 255;
        for (int i = 1; i < 255; i++) {
            double norm = i / 255.0;
            int out = (int) Math.round(Math.pow(norm, gamma) * 255.0);
            if (out < 0) out = 0;
            else if (out > 255) out = 255;
            lut[i] = out;
        }
        return lut;
    }

    /**
     * Applies the density LUT to a mutable ARGB_8888 bitmap row-by-row so memory overhead
     * is only one scanline (no full-bitmap copy, OOM-safe even on large pages).
     */
    public static void applyToBitmapInPlace(Bitmap bmp, int level) {
        int v = clamp(level);
        if (bmp == null || v == 0 || !bmp.isMutable()) return;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 0 || h <= 0) return;
        int[] lut = buildLut(v);
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            bmp.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int px = row[x];
                int r = (px >> 16) & 0xFF;
                int g = (px >> 8) & 0xFF;
                int b = px & 0xFF;
                // Skip pure white background pixels fast
                if (r == 255 && g == 255 && b == 255) continue;
                row[x] = (px & 0xFF000000) | (lut[r] << 16) | (lut[g] << 8) | lut[b];
            }
            bmp.setPixels(row, 0, w, 0, y, w, 1);
        }
    }
}
