package com.example.samplestickerapp;

import androidx.annotation.NonNull;

/**
 * Enlarges ARGB pixels with a bicubic (Catmull-Rom) filter. Emotes are enlarged about 4 times, and
 * the bilinear filter Android offers leaves jagged, blurry edges at that scale.
 */
final class ImageScaler {
    private static final int TAPS = 4;
    /** Fewer transparency levels: not visible, but Android stores them losslessly and they take space. */
    private static final int ALPHA_STEP = 17;

    private ImageScaler() {
    }

    @NonNull
    static int[] scale(@NonNull int[] source, int width, int height, int newWidth, int newHeight) {
        // Colors are multiplied by alpha while filtering, so transparent pixels don't bleed into the edges.
        final float[] input = new float[source.length * 4];
        for (int i = 0, o = 0; i < source.length; i++) {
            final int pixel = source[i];
            final int alpha = pixel >>> 24;
            final float factor = alpha / 255f;
            input[o++] = alpha;
            input[o++] = (pixel >> 16 & 0xff) * factor;
            input[o++] = (pixel >> 8 & 0xff) * factor;
            input[o++] = (pixel & 0xff) * factor;
        }
        final int[] columns = new int[newWidth * TAPS];
        final float[] columnWeights = weights(width, newWidth, columns);
        final float[] wide = new float[newWidth * height * 4];
        for (int y = 0, o = 0; y < height; y++) {
            for (int x = 0; x < newWidth; x++) {
                for (int channel = 0; channel < 4; channel++) {
                    float sum = 0;
                    for (int t = x * TAPS; t < x * TAPS + TAPS; t++) {
                        sum += columnWeights[t] * input[(y * width + columns[t]) * 4 + channel];
                    }
                    wide[o++] = sum;
                }
            }
        }
        final int[] rows = new int[newHeight * TAPS];
        final float[] rowWeights = weights(height, newHeight, rows);
        final int[] result = new int[newWidth * newHeight];
        final float[] argb = new float[4];
        for (int y = 0, o = 0; y < newHeight; y++) {
            for (int x = 0; x < newWidth; x++) {
                for (int channel = 0; channel < 4; channel++) {
                    float sum = 0;
                    for (int t = y * TAPS; t < y * TAPS + TAPS; t++) {
                        sum += rowWeights[t] * wide[(rows[t] * newWidth + x) * 4 + channel];
                    }
                    argb[channel] = sum;
                }
                result[o++] = toPixel(argb);
            }
        }
        return result;
    }

    private static int toPixel(float[] argb) {
        final int alpha = Math.round(clamp(argb[0]) / (float) ALPHA_STEP) * ALPHA_STEP;
        if (alpha == 0) {
            return 0;
        }
        final float factor = 255f / argb[0];
        return alpha << 24 | clamp(argb[1] * factor) << 16 | clamp(argb[2] * factor) << 8 | clamp(argb[3] * factor);
    }

    private static int clamp(float value) {
        return Math.max(0, Math.min(255, Math.round(value)));
    }

    /** For every new pixel: the 4 old ones it is made of (written to indices) and how much of each. */
    private static float[] weights(int oldSize, int newSize, int[] indices) {
        final float[] weights = new float[newSize * TAPS];
        for (int i = 0; i < newSize; i++) {
            final float center = (i + 0.5f) * oldSize / newSize - 0.5f;
            final int first = (int) Math.floor(center) - 1;
            for (int t = 0; t < TAPS; t++) {
                indices[i * TAPS + t] = Math.max(0, Math.min(oldSize - 1, first + t));
                weights[i * TAPS + t] = catmullRom(Math.abs(center - first - t));
            }
        }
        return weights;
    }

    private static float catmullRom(float x) {
        if (x < 1) {
            return (1.5f * x - 2.5f) * x * x + 1;
        }
        return x < 2 ? ((-0.5f * x + 2.5f) * x - 4) * x + 2 : 0;
    }
}
