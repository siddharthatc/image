package com.oirviewer.core;

import java.awt.image.*;

/**
 * Converts raw 16-bit OIR plane data to displayable BufferedImage.
 * Uses additive compositing for multi-channel overlay.
 */
public class ImageRenderer {

    // ── Per-channel false-color LUTs (16-bit → ARGB) ─────────────
    // Each LUT maps a 16-bit pixel value to an ARGB int.
    private static final int[][] CH_LUTS;
    private static final int[]   GRAY_LUT;

    // Channel colors: Magenta, Green, Cyan, Orange, Yellow, Red, White ...
    private static final int[][] CH_RGB = {
        {255,   0, 255}, // CH0 Magenta
        {  0, 255,   0}, // CH1 Green
        {  0, 191, 255}, // CH2 Deep-Sky Blue
        {255, 140,   0}, // CH3 Orange
        {255, 255,   0}, // CH4 Yellow
        {255,   0,   0}, // CH5 Red
        {  0, 255, 200}, // CH6 Cyan-Green
        {200, 100, 255}, // CH7 Lavender
    };

    static {
        // Build 65536-entry LUTs
        GRAY_LUT = new int[65536];
        for (int i = 0; i < 65536; i++) {
            int v = i >> 8;  // map 0-65535 → 0-255
            GRAY_LUT[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
        }

        CH_LUTS = new int[CH_RGB.length][];
        for (int c = 0; c < CH_RGB.length; c++) {
            int r = CH_RGB[c][0], g = CH_RGB[c][1], b = CH_RGB[c][2];
            int[] lut = new int[65536];
            for (int i = 0; i < 65536; i++) {
                int v = i >> 8;
                lut[i] = 0xFF000000 | ((r * v / 255) << 16) | ((g * v / 255) << 8) | (b * v / 255);
            }
            CH_LUTS[c] = lut;
        }
    }

    /**
     * Render a plane as grayscale with window/level.
     * @param pixels  raw pixel values (0-65535 range)
     * @param w,h     image dimensions
     * @param minVal  window minimum (maps to black)
     * @param maxVal  window maximum (maps to white)
     */
    public static BufferedImage renderGray(short[] pixels, int w, int h,
                                           int minVal, int maxVal) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int[] data = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
        float scale = 65535.0f / Math.max(1, maxVal - minVal);
        int n = Math.min(pixels.length, w * h);
        for (int i = 0; i < n; i++) {
            int v = (int)(((pixels[i] & 0xFFFF) - minVal) * scale);
            v = clamp(v, 0, 65535);
            data[i] = GRAY_LUT[v];
        }
        return img;
    }

    /**
     * Render a plane with a false-color LUT for the given channel index.
     */
    public static BufferedImage renderChannel(short[] pixels, int w, int h,
                                              int minVal, int maxVal, int channelIdx) {
        int[] lut = (channelIdx >= 0 && channelIdx < CH_LUTS.length) ? CH_LUTS[channelIdx] : GRAY_LUT;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int[] data = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
        float scale = 65535.0f / Math.max(1, maxVal - minVal);
        int n = Math.min(pixels.length, w * h);
        for (int i = 0; i < n; i++) {
            int v = (int)(((pixels[i] & 0xFFFF) - minVal) * scale);
            v = clamp(v, 0, 65535);
            data[i] = lut[v];
        }
        return img;
    }

    /**
     * Additive (screen) composite of multiple channel images into one.
     */
    public static BufferedImage composite(BufferedImage[] channels) {
        if (channels == null || channels.length == 0) return null;
        int w = channels[0].getWidth(), h = channels[0].getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int[] dst = ((DataBufferInt) out.getRaster().getDataBuffer()).getData();
        // Start fully black
        for (int[] ch_img : new int[][]{}) {} // no-op, dst is already 0

        for (BufferedImage ch : channels) {
            if (ch == null) continue;
            int[] src = ((DataBufferInt) ch.getRaster().getDataBuffer()).getData();
            for (int i = 0; i < dst.length; i++) {
                int sr = (src[i] >> 16) & 0xFF, sg = (src[i] >> 8) & 0xFF, sb = src[i] & 0xFF;
                int dr = (dst[i] >> 16) & 0xFF, dg = (dst[i] >> 8) & 0xFF, db = dst[i] & 0xFF;
                dst[i] = 0xFF000000
                    | (Math.min(255, dr + sr) << 16)
                    | (Math.min(255, dg + sg) << 8)
                    |  Math.min(255, db + sb);
            }
        }
        return out;
    }

    /** Auto min/max: clip 0.1% low, 0.1% high */
    public static int[] autoMinMax(short[] pixels) {
        if (pixels == null || pixels.length == 0) return new int[]{0, 65535};

        // histogram
        int[] hist = new int[65536];
        for (short p : pixels) hist[p & 0xFFFF]++;

        int total = pixels.length;
        int clipLow  = (int)(total * 0.001);
        int clipHigh = (int)(total * 0.001);

        int min = 0, max = 65535;
        int cum = 0;
        for (int i = 0; i < 65536; i++) {
            cum += hist[i];
            if (cum > clipLow) { min = i; break; }
        }
        cum = 0;
        for (int i = 65535; i >= 0; i--) {
            cum += hist[i];
            if (cum > clipHigh) { max = i; break; }
        }
        if (max <= min) max = min + 1;
        return new int[]{min, max};
    }

    /** Get channel color as AWT Color */
    public static java.awt.Color getChannelColor(int idx) {
        int[] rgb = (idx >= 0 && idx < CH_RGB.length) ? CH_RGB[idx] : new int[]{200, 200, 200};
        return new java.awt.Color(rgb[0], rgb[1], rgb[2]);
    }

    private static int clamp(int v, int lo, int hi) { return v < lo ? lo : v > hi ? hi : v; }
}
